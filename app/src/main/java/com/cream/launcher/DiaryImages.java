package com.cream.launcher;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Picks diary photos through the system document picker and copies them locally. */
final class DiaryImages {
    static final int REQUEST = 6203;
    private static final int MAX_IMAGES = 8;
    private static final long MAX_BYTES = 25L * 1024L * 1024L;

    interface Callback {
        void onImages(List<String> paths);
    }

    private static Callback pending;
    private static volatile boolean picking;

    private DiaryImages() {
    }

    static boolean isPicking() {
        return picking;
    }

    static void pick(Activity activity, Callback callback) {
        if (activity == null || callback == null) return;
        pending = callback;
        picking = true;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivityForResult(intent, REQUEST);
        } catch (Exception error) {
            pending = null;
            picking = false;
        }
    }

    static void handleResult(Activity activity, int resultCode, Intent data) {
        Callback callback = pending;
        pending = null;
        picking = false;
        if (activity == null || callback == null
                || resultCode != Activity.RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount() && uris.size() < MAX_IMAGES; i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        final List<Uri> selected = uris;
        new Thread(() -> {
            List<String> paths = new ArrayList<>();
            for (Uri uri : selected) {
                String path = copy(activity, uri);
                if (path != null) paths.add(path);
            }
            activity.runOnUiThread(() -> callback.onImages(paths));
        }, "diary-images").start();
    }

    private static String copy(Activity activity, Uri uri) {
        InputStream input = null;
        OutputStream output = null;
        try {
            input = activity.getContentResolver().openInputStream(uri);
            if (input == null) return null;
            String type = activity.getContentResolver().getType(uri);
            String extension = extension(type);
            File dir = new File(activity.getFilesDir(), "diary-images");
            if (!dir.exists() && !dir.mkdirs()) return null;
            File file = new File(dir, "diary-" + System.currentTimeMillis()
                    + "-" + UUID.randomUUID().toString().substring(0, 8) + extension);
            output = new FileOutputStream(file);
            byte[] buffer = new byte[16 * 1024];
            long total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BYTES) {
                    output.close();
                    output = null;
                    file.delete();
                    return null;
                }
                output.write(buffer, 0, read);
            }
            output.flush();
            return file.getAbsolutePath();
        } catch (Exception error) {
            return null;
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
            if (output != null) {
                try {
                    output.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String extension(String mime) {
        if (mime == null) return ".jpg";
        String value = mime.toLowerCase(Locale.ROOT);
        if (value.contains("png")) return ".png";
        if (value.contains("webp")) return ".webp";
        if (value.contains("gif")) return ".gif";
        if (value.contains("heic") || value.contains("heif")) return ".heic";
        return ".jpg";
    }
}
