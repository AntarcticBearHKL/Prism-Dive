package com.cream.launcher;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps a private copy of screenshots the user takes with the system UI.
 *
 * <p>Android has no screenshot broadcast, so this observes MediaStore's image
 * table. The observer lives with the app process, which the accessibility
 * service keeps around; a restart catches up on anything taken while the
 * process was gone.</p>
 */
final class SystemScreenshotWatcher {
    private static final String TAG = "CreamShots";
    private static final String PREFS = "system_screenshots";
    private static final String KEY_LAST_ID = "last_id";
    private static final int MAX_KEPT = 20;

    private static SystemScreenshotWatcher instance;

    static final class Shot {
        final long id;
        final String name;
        final long time;
        final String path;
        final int width;
        final int height;
        final long bytes;
        final String mime;

        Shot(long id, String name, long time, String path,
             int width, int height, long bytes, String mime) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.time = time;
            this.path = path;
            this.width = width;
            this.height = height;
            this.bytes = bytes;
            this.mime = mime == null ? "image/png" : mime;
        }

        JSONObject json() throws Exception {
            return new JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("time", time)
                    .put("path", path)
                    .put("width", width)
                    .put("height", height)
                    .put("bytes", bytes)
                    .put("mime", mime);
        }
    }

    private final Context context;
    private final ContentResolver resolver;
    private final File dir;
    private final File indexFile;
    private final SharedPreferences preferences;
    private final Handler handler;
    private final HandlerThread thread;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<Shot> shots = new ArrayList<>();
    private final ContentObserver observer;
    private long lastId;

    private SystemScreenshotWatcher(Context context) {
        this.context = context;
        resolver = context.getContentResolver();
        dir = new File(context.getFilesDir(), "system-screenshots");
        indexFile = new File(context.getFilesDir(), "system_screenshots.json");
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        lastId = preferences.getLong(KEY_LAST_ID, -1L);
        thread = new HandlerThread("cream-screenshots");
        thread.start();
        handler = new Handler(thread.getLooper());
        observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                handler.removeCallbacks(scanRunnable);
                handler.postDelayed(scanRunnable, 700L);
            }
        };
        loadIndex();
    }

    static synchronized void start(Context context) {
        if (instance != null) return;
        instance = new SystemScreenshotWatcher(context.getApplicationContext());
        instance.register();
    }

    private void register() {
        try {
            resolver.registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to observe screenshots", error);
        }
        handler.post(scanRunnable);
    }

    private final Runnable scanRunnable = this::scan;

    static synchronized Shot latest(Context context) {
        start(context);
        synchronized (instance.shots) {
            return instance.shots.isEmpty() ? null : instance.shots.get(0);
        }
    }

    static synchronized JSONArray list(Context context) {
        start(context);
        JSONArray out = new JSONArray();
        synchronized (instance.shots) {
            for (Shot shot : instance.shots) {
                try {
                    out.put(shot.json());
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    private void scan() {
        worker.execute(() -> {
            try {
                if (lastId < 0L) {
                    importLatest();
                } else {
                    importNew();
                }
            } catch (Throwable error) {
                Log.w(TAG, "Screenshot scan failed", error);
            }
        });
    }

    private void importLatest() {
        Cursor cursor = queryScreenshots(MediaStore.Images.Media._ID + " DESC");
        if (cursor == null) return;
        try {
            if (cursor.moveToFirst()) {
                importRow(cursor, false);
            }
        } finally {
            cursor.close();
        }
    }

    private void importNew() {
        Cursor cursor = queryScreenshots(MediaStore.Images.Media._ID + " ASC");
        if (cursor == null) return;
        try {
            List<Long> ids = new ArrayList<>();
            while (cursor.moveToNext() && ids.size() < 60) {
                long id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID));
                if (id > lastId) ids.add(id);
                importRow(cursor, true);
            }
            if (!ids.isEmpty()) {
                long max = Collections.max(ids);
                lastId = max;
                preferences.edit().putLong(KEY_LAST_ID, lastId).apply();
            }
        } finally {
            cursor.close();
        }
    }

    private Cursor queryScreenshots(String order) {
        String selection = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ? OR "
                + MediaStore.Images.Media.RELATIVE_PATH + " LIKE ? OR "
                + MediaStore.Images.Media.DISPLAY_NAME + " LIKE ?";
        String[] args = {"Pictures/Screenshots/%", "DCIM/Screenshots/%", "Screenshot%"};
        try {
            return resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{
                            MediaStore.Images.Media._ID,
                            MediaStore.Images.Media.DISPLAY_NAME,
                            MediaStore.Images.Media.DATE_ADDED,
                            MediaStore.Images.Media.WIDTH,
                            MediaStore.Images.Media.HEIGHT,
                            MediaStore.Images.Media.SIZE,
                            MediaStore.Images.Media.MIME_TYPE
                    }, selection, args, order);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to query screenshots", error);
            return null;
        }
    }

    private void importRow(Cursor cursor, boolean notifyNew) {
        long id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID));
        if (id <= lastId && lastId >= 0L) return;
        if (!dir.exists() && !dir.mkdirs()) return;
        String name = cursor.getString(
                cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME));
        long added = cursor.getLong(
                cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED));
        int width = cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH));
        int height = cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT));
        long size = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE));
        String mime = cursor.getString(
                cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE));
        if (mime == null || mime.isEmpty()) mime = "image/png";
        String ext = mime.contains("jpeg") ? "jpg"
                : mime.contains("webp") ? "webp" : "png";
        File target = new File(dir, "screenshot-" + id + "." + ext);
        Uri uri = ContentUris.withAppendedId(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        try (InputStream input = resolver.openInputStream(uri);
             FileOutputStream output = new FileOutputStream(target)) {
            if (input == null) return;
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                output.write(buffer, 0, read);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Unable to copy screenshot " + id, error);
            target.delete();
            return;
        }
        if (width <= 0 || height <= 0) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(target.getAbsolutePath(), bounds);
            width = bounds.outWidth;
            height = bounds.outHeight;
        }
        long bytes = target.length() > 0 ? target.length() : size;
        addShot(new Shot(id, name, added * 1000L, target.getAbsolutePath(),
                width, height, bytes, mime), notifyNew);
        lastId = Math.max(lastId, id);
        preferences.edit().putLong(KEY_LAST_ID, lastId).apply();
    }

    private void addShot(Shot shot, boolean notifyNew) {
        synchronized (shots) {
            for (int i = shots.size() - 1; i >= 0; i--) {
                if (shots.get(i).id == shot.id) shots.remove(i);
            }
            shots.add(0, shot);
            while (shots.size() > MAX_KEPT) {
                Shot old = shots.remove(shots.size() - 1);
                if (old != null) new File(old.path).delete();
            }
            writeIndexLocked();
        }
        if (notifyNew) {
            boolean autoStarted = MainActivity.startScreenshotTaskInBackground(shot.path);
            ScreenshotNotifier.notify(context, shot, autoStarted);
        }
    }

    private void loadIndex() {
        synchronized (shots) {
            shots.clear();
            if (!indexFile.isFile()) return;
            try {
                JSONArray array = new JSONArray(readFile(indexFile));
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) continue;
                    File file = new File(item.optString("path", ""));
                    if (!file.isFile()) continue;
                    shots.add(new Shot(
                            item.optLong("id", 0L),
                            item.optString("name", ""),
                            item.optLong("time", 0L),
                            file.getAbsolutePath(),
                            item.optInt("width", 0),
                            item.optInt("height", 0),
                            file.length(),
                            item.optString("mime", "image/png")));
                }
                shots.sort(Comparator.comparingLong((Shot s) -> s.id).reversed());
            } catch (Exception ignored) {
            }
        }
    }

    private void writeIndexLocked() {
        try {
            JSONArray array = new JSONArray();
            for (Shot shot : shots) array.put(shot.json());
            try (FileOutputStream output = new FileOutputStream(indexFile)) {
                output.write(array.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static String readFile(File file) throws Exception {
        try (InputStream input = new java.io.FileInputStream(file)) {
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
            return output.toString(java.nio.charset.StandardCharsets.UTF_8.name());
        }
    }
}
