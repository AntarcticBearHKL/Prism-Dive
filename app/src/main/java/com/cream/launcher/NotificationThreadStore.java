package com.cream.launcher;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Atomic persistence for the per-app notification conversations. */
final class NotificationThreadStore {

    private final AtomicFile file;

    NotificationThreadStore(Context context) {
        file = new AtomicFile(new File(context.getFilesDir(),
                "notification_threads.json"));
    }

    synchronized JSONArray load() {
        if (!file.getBaseFile().exists()) return new JSONArray();
        FileInputStream input = null;
        try {
            input = file.openRead();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return new JSONArray(output.toString(StandardCharsets.UTF_8.name()));
        } catch (Exception ignored) {
            return new JSONArray();
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    synchronized void save(JSONArray threads) {
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(threads.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (Exception ignored) {
            if (output != null) file.failWrite(output);
        }
    }
}
