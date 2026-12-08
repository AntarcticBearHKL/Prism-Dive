package com.cream.launcher;

import android.content.Context;
import android.util.AtomicFile;

import androidx.annotation.Nullable;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Persistent agent conversations, written atomically to internal storage. */
public final class AgentThreadStore {

    private final AtomicFile file;

    public AgentThreadStore(Context context) {
        file = new AtomicFile(new File(context.getFilesDir(), "agent_threads.json"));
    }

    @Nullable
    public synchronized JSONArray load() {
        if (!file.getBaseFile().exists()) return null;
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
            return null;
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public synchronized void save(JSONArray threads) {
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
