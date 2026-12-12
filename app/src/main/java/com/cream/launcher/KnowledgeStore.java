package com.cream.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Long-lived facts the notification analyzer decides to remember. */
final class KnowledgeStore {

    interface Listener {
        void onKnowledgeChanged();
    }

    static final class Entry {
        String topic = "";
        String content = "";
        String source = "";
        long updated;

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("topic", topic);
                json.put("content", content);
                json.put("source", source);
                json.put("updated", updated);
            } catch (Exception ignored) {
            }
            return json;
        }

        static Entry fromJson(JSONObject json) {
            if (json == null) return null;
            Entry entry = new Entry();
            entry.topic = json.optString("topic", "").trim();
            entry.content = json.optString("content", "").trim();
            entry.source = json.optString("source", "");
            entry.updated = json.optLong("updated", 0L);
            return entry.topic.isEmpty() ? null : entry;
        }
    }

    private static final String TAG = "CreamKnowledge";
    private static final String FILE_NAME = "knowledge.json";
    private static volatile KnowledgeStore instance;

    private final Context context;
    private final AtomicFile file;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    static KnowledgeStore getInstance(Context context) {
        if (instance == null) {
            synchronized (KnowledgeStore.class) {
                if (instance == null) {
                    instance = new KnowledgeStore(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private KnowledgeStore(Context context) {
        this.context = context;
        file = new AtomicFile(new File(context.getFilesDir(), FILE_NAME));
        load();
    }

    void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    synchronized List<Entry> list() {
        List<Entry> copy = new ArrayList<>(entries.values());
        copy.sort((a, b) -> Long.compare(b.updated, a.updated));
        return copy;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized void apply(String op, String topic, String content, String source) {
        String cleanTopic = topic == null ? "" : topic.trim();
        String cleanContent = content == null ? "" : content.trim();
        String action = op == null ? "add" : op.trim().toLowerCase(Locale.ROOT);
        if (cleanTopic.isEmpty()) {
            if (cleanContent.isEmpty()) return;
            cleanTopic = cleanContent.length() > 28
                    ? cleanContent.substring(0, 28) : cleanContent;
        }
        boolean changed = false;
        if ("delete".equals(action)) {
            String match = findTopic(cleanTopic);
            if (match != null) {
                entries.remove(match);
                changed = true;
            }
        } else {
            String existing = findTopic(cleanTopic);
            Entry entry = existing == null ? new Entry() : entries.get(existing);
            if (entry == null) entry = new Entry();
            if (existing == null) entry.topic = cleanTopic;
            if (!cleanContent.isEmpty()) entry.content = cleanContent;
            entry.source = source == null ? "" : source;
            entry.updated = System.currentTimeMillis();
            entries.put(entry.topic, entry);
            changed = true;
        }
        if (!changed) return;
        save();
        final List<Listener> copy = new ArrayList<>(listeners);
        main.post(() -> {
            for (Listener listener : copy) listener.onKnowledgeChanged();
        });
    }

    private String findTopic(String topic) {
        if (entries.containsKey(topic)) return topic;
        for (String key : entries.keySet()) {
            if (key.equalsIgnoreCase(topic)) return key;
        }
        return null;
    }

    private void load() {
        try (FileInputStream input = file.openRead()) {
            byte[] data = new byte[input.available()];
            int read = input.read(data);
            if (read <= 0) return;
            JSONArray array = new JSONArray(new String(data, 0, read, StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                Entry entry = Entry.fromJson(array.optJSONObject(i));
                if (entry != null) entries.put(entry.topic, entry);
            }
        } catch (Exception ignored) {
            // First run or unreadable file: start empty.
        }
    }

    private void save() {
        final JSONArray array = new JSONArray();
        synchronized (this) {
            for (Entry entry : entries.values()) array.put(entry.toJson());
        }
        writer.execute(() -> {
            FileOutputStream output = null;
            try {
                output = file.startWrite();
                output.write(array.toString().getBytes(StandardCharsets.UTF_8));
                file.finishWrite(output);
            } catch (Exception error) {
                if (output != null) file.failWrite(output);
                Log.w(TAG, "Unable to save knowledge", error);
            }
        });
    }
}
