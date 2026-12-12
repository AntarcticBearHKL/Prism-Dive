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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The latest LLM reading of each app's notification stream. New analysis
 * replaces the previous one for the app; raw notifications are not touched.
 */
final class NotificationInsights {

    interface Listener {
        void onInsightsChanged();
    }

    static final class Action {
        String label = "";
        String kind = "open";
        String value = "";

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("label", label);
                json.put("kind", kind);
                json.put("value", value);
            } catch (Exception ignored) {
            }
            return json;
        }

        static Action fromJson(JSONObject json) {
            if (json == null) return null;
            Action action = new Action();
            action.label = json.optString("label", "").trim();
            action.kind = json.optString("kind", "open").trim();
            action.value = json.optString("value", "");
            return action.label.isEmpty() ? null : action;
        }
    }

    static final class Insight {
        String packageName = "";
        String appLabel = "";
        String appType = "";
        String summary = "";
        String reply = "";
        String itemId = "";
        long updated;
        final List<Action> actions = new ArrayList<>();

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("package", packageName);
                json.put("app", appLabel);
                json.put("type", appType);
                json.put("summary", summary);
                json.put("reply", reply);
                json.put("item", itemId);
                json.put("updated", updated);
                JSONArray list = new JSONArray();
                for (Action action : actions) list.put(action.toJson());
                json.put("actions", list);
            } catch (Exception ignored) {
            }
            return json;
        }

        static Insight fromJson(JSONObject json) {
            if (json == null) return null;
            Insight insight = new Insight();
            insight.packageName = json.optString("package", "");
            insight.appLabel = json.optString("app", "");
            insight.appType = json.optString("type", "");
            insight.summary = json.optString("summary", "");
            insight.reply = json.optString("reply", "");
            insight.itemId = json.optString("item", "");
            insight.updated = json.optLong("updated", 0L);
            JSONArray list = json.optJSONArray("actions");
            if (list != null) {
                for (int i = 0; i < list.length() && insight.actions.size() < 3; i++) {
                    Action action = Action.fromJson(list.optJSONObject(i));
                    if (action != null) insight.actions.add(action);
                }
            }
            return insight.packageName.isEmpty() ? null : insight;
        }
    }

    private static final String TAG = "CreamInsights";
    private static final String FILE_NAME = "notification_insights.json";
    private static volatile NotificationInsights instance;

    private final AtomicFile file;
    private final LinkedHashMap<String, Insight> insights = new LinkedHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    static NotificationInsights getInstance(Context context) {
        if (instance == null) {
            synchronized (NotificationInsights.class) {
                if (instance == null) {
                    instance = new NotificationInsights(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private NotificationInsights(Context context) {
        file = new AtomicFile(new File(context.getFilesDir(), FILE_NAME));
        load();
    }

    void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    synchronized Insight get(String packageName) {
        return packageName == null ? null : insights.get(packageName);
    }

    synchronized List<Insight> list() {
        return new ArrayList<>(insights.values());
    }

    void put(Insight insight) {
        if (insight == null || insight.packageName.isEmpty()) return;
        synchronized (this) {
            insights.put(insight.packageName, insight);
        }
        save();
        for (Listener listener : listeners) {
            main.post(listener::onInsightsChanged);
        }
    }

    private void load() {
        try (FileInputStream input = file.openRead()) {
            byte[] data = new byte[input.available()];
            int read = input.read(data);
            if (read <= 0) return;
            JSONArray array = new JSONArray(new String(data, 0, read, StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                Insight insight = Insight.fromJson(array.optJSONObject(i));
                if (insight != null) insights.put(insight.packageName, insight);
            }
        } catch (Exception ignored) {
            // First run.
        }
    }

    private void save() {
        final JSONArray array = new JSONArray();
        synchronized (this) {
            for (Insight insight : insights.values()) array.put(insight.toJson());
        }
        writer.execute(() -> {
            FileOutputStream output = null;
            try {
                output = file.startWrite();
                output.write(array.toString().getBytes(StandardCharsets.UTF_8));
                file.finishWrite(output);
            } catch (Exception error) {
                if (output != null) file.failWrite(output);
                Log.w(TAG, "Unable to save insights", error);
            }
        });
    }
}
