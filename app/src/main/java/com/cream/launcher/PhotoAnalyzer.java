package com.cream.launcher;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One vision pass per newly discovered photo. The summary and the structured
 * JSON both stay in photos.db; the original file is never copied or modified.
 */
final class PhotoAnalyzer {

    private static final String TAG = "CreamPhotosAI";
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String ENDPOINT =
            "https://opencode.ai/zen/go/v1/chat/completions";
    private static final String MODEL = "deepseek-v4.1-flash";
    private static final int MAX_DIM = 1280;
    private static final int JPEG_QUALITY = 84;
    private static final int MAX_TOKENS = 2400;
    private static final int AUTO_BATCH = 50;

    private static volatile PhotoAnalyzer instance;

    private final Context context;
    private final ContentResolver resolver;
    private final PhotoStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean draining = new AtomicBoolean(false);
    private final Object analyzeLock = new Object();

    static synchronized PhotoAnalyzer get(Context context) {
        if (instance == null) {
            instance = new PhotoAnalyzer(context.getApplicationContext());
        }
        return instance;
    }

    private PhotoAnalyzer(Context context) {
        this.context = context;
        this.resolver = context.getContentResolver();
        this.store = PhotoStore.get(context);
        store.resetAnalyzing();
    }

    /** Background drain for photos added by the MediaStore observer. */
    void analyzePending() {
        ProviderStore.Config provider = ProviderStore.active(context);
        if (provider == null || !provider.usable()) return;
        if (!draining.compareAndSet(false, true)) return;
        worker.execute(this::drain);
    }

    private void drain() {
        try {
            int done = 0;
            while (done < AUTO_BATCH) {
                List<PhotoStore.Photo> pending = store.pending(false, false, 1);
                if (pending.isEmpty()) break;
                analyzeOne(pending.get(0), false);
                done++;
            }
            List<PhotoStore.Photo> rest = store.pending(false, false, 1);
            if (!rest.isEmpty()) {
                main.postDelayed(this::analyzePending, 1_500L);
            }
        } finally {
            draining.set(false);
        }
    }

    static boolean hasKey(Context context) {
        String key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREF_API_KEY, "");
        return key != null && !key.trim().isEmpty();
    }

    /** Synchronous batch used by the photos tool. */
    int analyzeNow(int limit, boolean includeSkipped, boolean retryErrors) {
        List<PhotoStore.Photo> pending = store.pending(includeSkipped,
                retryErrors, Math.max(1, Math.min(20, limit)));
        int done = 0;
        for (PhotoStore.Photo photo : pending) {
            if (analyzeOne(photo, true)) done++;
        }
        return done;
    }

    PhotoStore.Photo analyzeNow(long mediaId, boolean force) {
        PhotoStore.Photo photo = store.find(mediaId);
        if (photo == null) return null;
        if (!force && "done".equals(photo.analysisState)) return photo;
        analyzeOne(photo, true);
        return store.find(mediaId);
    }

    private boolean analyzeOne(PhotoStore.Photo photo, boolean force) {
        synchronized (analyzeLock) {
            if (photo == null) return false;
            PhotoStore.Photo current = store.find(photo.mediaId);
            if (current == null) return false;
            if (!force && "done".equals(current.analysisState)) return true;
            ProviderStore.Config provider = ProviderStore.active(context);
            if (provider == null || !provider.usable()) return false;

            store.setState(current.mediaId, "analyzing", "");
            try {
                byte[] jpeg = loadJpeg(current);
                if (jpeg == null) {
                    store.setState(current.mediaId, "error", "无法读取图片");
                    return false;
                }
                JSONObject request = requestBody(current, jpeg);
                ProviderClient.CallConfig cfg = ProviderClient.fromStore(provider);
                cfg.retries = 0;
                ProviderClient.Result reply = ProviderClient.generate(cfg,
                        request.optJSONArray("messages"), null, MAX_TOKENS,
                        false, null, null, null, 0.25d);
                if (reply == null || (!reply.ok && reply.error != null)) {
                    ProviderClient.Error err = reply == null ? null : reply.error;
                    int status = err == null ? 0 : err.status;
                    String detail = err == null || err.message == null ? "" : err.message;
                    store.setState(current.mediaId, "error",
                            (status > 0 ? "HTTP " + status + " " : "") + clip(detail, 300));
                    Log.w(TAG, "Analysis failed: " + clip(detail, 400));
                    return false;
                }
                String content = reply.text == null ? "" : reply.text;
                if (content.trim().isEmpty()) {
                    content = reply.reasoning == null ? "" : reply.reasoning;
                }
                String json = extractJson(content);
                if (json.isEmpty()) {
                    store.setState(current.mediaId, "error",
                            "模型没有返回 JSON");
                    Log.w(TAG, "No JSON in reply: " + clip(content, 400));
                    return false;
                }
                JSONObject root = new JSONObject(json);
                String summary = root.optString("summary", "").trim();
                if (summary.isEmpty()) summary = root.optString("scene", "").trim();
                if (summary.isEmpty()) summary = "照片分析完成";
                StringBuilder tags = new StringBuilder();
                JSONArray tagArray = root.optJSONArray("tags");
                if (tagArray != null) {
                    for (int i = 0; i < tagArray.length() && i < 20; i++) {
                        String tag = tagArray.optString(i, "").trim();
                        if (tag.isEmpty()) continue;
                        if (tags.length() > 0) tags.append(", ");
                        tags.append(tag);
                    }
                }
                store.saveAnalysis(current.mediaId, clip(summary, 2000),
                        root.toString(), tags.toString(), provider.modelId);
                Log.i(TAG, "analyzed " + current.name + " -> " + clip(summary, 120));
                return true;
            } catch (Throwable error) {
                store.setState(current.mediaId, "error",
                        error.getClass().getSimpleName() + ": "
                                + clip(String.valueOf(error.getMessage()), 300));
                Log.w(TAG, "Photo analysis failed: " + current.name, error);
                return false;
            }
        }
    }

    private JSONObject requestBody(PhotoStore.Photo photo, byte[] jpeg) throws Exception {
        String dataUrl = "data:image/jpeg;base64,"
                + Base64.encodeToString(jpeg, Base64.NO_WRAP);
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "text")
                        .put("text", userPrompt(photo)))
                .put(new JSONObject().put("type", "image_url")
                        .put("image_url", new JSONObject().put("url", dataUrl)));
        return new JSONObject()
                .put("model", MODEL)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system")
                                .put("content", SYSTEM_PROMPT))
                        .put(new JSONObject().put("role", "user")
                                .put("content", content)))
                .put("temperature", 0.25)
                .put("max_tokens", MAX_TOKENS)
                .put("stream", false);
    }

    private String userPrompt(PhotoStore.Photo photo) {
        StringBuilder text = new StringBuilder("请分析这张照片。\n");
        text.append("文件名：").append(photo.name).append('\n');
        text.append("时间：").append(time(photo.dateTaken))
                .append("（").append(sourceLabel(photo.dateSource)).append("）\n");
        text.append("相册：").append(photo.bucket).append('\n');
        if (photo.width > 0 && photo.height > 0) {
            text.append("尺寸：").append(photo.width).append('x')
                    .append(photo.height).append('\n');
        }
        if (photo.latitude != 0 || photo.longitude != 0) {
            text.append("位置：").append(String.format(Locale.US, "%.5f, %.5f",
                    photo.latitude, photo.longitude)).append('\n');
        }
        text.append("只输出 JSON，不要 Markdown，不要解释。");
        return text.toString();
    }

    private byte[] loadJpeg(PhotoStore.Photo photo) {
        try {
            Uri uri = Uri.parse(photo.uri);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream input = resolver.openInputStream(uri)) {
                BitmapFactory.decodeStream(input, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while (bounds.outWidth / sample > MAX_DIM * 2
                    || bounds.outHeight / sample > MAX_DIM * 2) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            Bitmap bitmap;
            try (InputStream input = resolver.openInputStream(uri)) {
                bitmap = BitmapFactory.decodeStream(input, null, options);
            }
            if (bitmap == null) return null;

            int orientation = ExifInterface.ORIENTATION_NORMAL;
            try (InputStream input = resolver.openInputStream(uri)) {
                ExifInterface exif = new ExifInterface(input);
                orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL);
            } catch (Throwable ignored) {
            }
            bitmap = orient(bitmap, orientation);

            int max = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (max > MAX_DIM) {
                float scale = MAX_DIM / (float) max;
                Bitmap scaled = Bitmap.createScaledBitmap(bitmap,
                        Math.max(1, Math.round(bitmap.getWidth() * scale)),
                        Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
                if (scaled != bitmap) bitmap.recycle();
                bitmap = scaled;
            }

            Bitmap output = bitmap;
            if (bitmap.hasAlpha()) {
                output = Bitmap.createBitmap(bitmap.getWidth(), bitmap.getHeight(),
                        Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(output);
                canvas.drawColor(Color.WHITE);
                canvas.drawBitmap(bitmap, 0, 0, null);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            output.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bytes);
            if (output != bitmap) output.recycle();
            bitmap.recycle();
            return bytes.toByteArray();
        } catch (Throwable error) {
            Log.w(TAG, "Unable to decode photo", error);
            return null;
        }
    }

    private static Bitmap orient(Bitmap bitmap, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                matrix.postRotate(90);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                matrix.postRotate(180);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                matrix.postRotate(270);
                break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                matrix.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                matrix.postScale(1, -1);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                matrix.postRotate(90);
                matrix.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                matrix.postRotate(270);
                matrix.postScale(-1, 1);
                break;
            default:
                return bitmap;
        }
        Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0,
                bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        if (rotated != bitmap) bitmap.recycle();
        return rotated;
    }

    private String apiKey() {
        String key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREF_API_KEY, "");
        return key == null ? "" : key.trim();
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) != -1) out.write(buffer, 0, read);
        stream.close();
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static String extractJson(String text) {
        if (text == null) return "";
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return start < 0 || end <= start ? "" : text.substring(start, end + 1);
    }

    private static String time(long millis) {
        if (millis <= 0) return "未知";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH)
                .format(new Date(millis));
    }

    private static String sourceLabel(String source) {
        if ("taken".equals(source)) return "EXIF 拍摄时间";
        if ("added".equals(source)) return "加入相册时间";
        if ("modified".equals(source)) return "文件修改时间";
        return "首次索引时间";
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static final String SYSTEM_PROMPT =
            "你是棱跃的本地照片分析器。看照片和元数据，用中文输出一个 JSON 对象。\n"
                    + "字段：\n"
                    + "{\n"
                    + "  \"summary\": \"一句话描述这张照片\",\n"
                    + "  \"scene\": \"场景、环境、构图\",\n"
                    + "  \"people\": \"人数和人物在做什么；不猜身份\",\n"
                    + "  \"objects\": [\"主要物体\"],\n"
                    + "  \"activity\": \"正在发生的事情\",\n"
                    + "  \"place\": \"能看出的地点类型\",\n"
                    + "  \"time_hint\": \"白天/夜晚/季节等\",\n"
                    + "  \"mood\": \"氛围\",\n"
                    + "  \"tags\": [\"便于以后搜索的标签\"],\n"
                    + "  \"text\": \"照片里可读的文字，没有就空字符串\",\n"
                    + "  \"notable\": \"值得记住的细节\"\n"
                    + "}\n"
                    + "规则：不要猜人物姓名或身份；看不清的字段留空字符串或空数组；"
                    + "不要编造照片里没有的东西；只输出 JSON，不要 Markdown，不要解释。";
}
