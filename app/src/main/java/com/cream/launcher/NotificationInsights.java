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
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The latest LLM reading of each app's notification stream. New analysis
 * replaces the previous one for the app; raw notifications are not touched.
 */
final class NotificationInsights {

    static final String USELESS_REPORT_ID = "notice:useless";
    static final String AGGREGATE_USELESS = "useless";

    static boolean isUselessReport(AgentSurface surface) {
        return surface != null
                && AgentSurface.TYPE_NOTIFICATION_DIGEST.equals(surface.type)
                && USELESS_REPORT_ID.equals(surface.id)
                && surface.payload != null
                && AGGREGATE_USELESS.equals(surface.payload.optString("aggregate", ""));
    }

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
        String memory = "";
        String itemId = "";
        String groupKey = "";
        String title = "";
        String priority = "";
        String headline = "";
        String actionHint = "";
        boolean needsAction;
        final List<String> keyPoints = new ArrayList<>();
        final List<String> handled = new ArrayList<>();
        long updated;
        final List<Action> actions = new ArrayList<>();

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("package", packageName);
                json.put("app", appLabel);
                json.put("group", groupKey);
                json.put("title", title);
                json.put("priority", priority);
                json.put("headline", headline);
                json.put("needs_action", needsAction);
                json.put("action_hint", actionHint);
                JSONArray points = new JSONArray();
                for (String point : keyPoints) points.put(point);
                json.put("key_points", points);
                json.put("type", appType);
                json.put("summary", summary);
                json.put("reply", reply);
                json.put("memory", memory);
                JSONArray handledList = new JSONArray();
                for (String item : handled) handledList.put(item);
                json.put("handled", handledList);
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
            insight.groupKey = json.optString("group", "");
            insight.title = json.optString("title", "");
            insight.priority = json.optString("priority", "");
            insight.headline = json.optString("headline", "");
            insight.needsAction = json.optBoolean("needs_action", false);
            insight.actionHint = json.optString("action_hint", "");
            JSONArray points = json.optJSONArray("key_points");
            if (points != null) {
                for (int i = 0; i < points.length() && insight.keyPoints.size() < 5; i++) {
                    String point = points.optString(i, "").trim();
                    if (!point.isEmpty()) insight.keyPoints.add(point);
                }
            }
            if (insight.groupKey.isEmpty()) {
                insight.groupKey = insight.packageName;
            }
            insight.appType = json.optString("type", "");
            insight.summary = json.optString("summary", "");
            insight.reply = json.optString("reply", "");
            insight.memory = json.optString("memory", "");
            JSONArray handledList = json.optJSONArray("handled");
            if (handledList != null) {
                for (int i = 0; i < handledList.length() && insight.handled.size() < 8; i++) {
                    String item = handledList.optString(i, "").trim();
                    if (!item.isEmpty()) insight.handled.add(item);
                }
            }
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

    static String normalizeTitle(String title) {
        if (title == null) return "";
        return title.trim().replaceAll("\\s+", " ");
    }

    static String groupKey(String packageName, String title) {
        String pkg = packageName == null ? "" : packageName;
        return pkg + "\n" + normalizeTitle(title);
    }

    static String displayTitle(String title) {
        String clean = normalizeTitle(title);
        return clean.isEmpty() ? "无标题" : clean;
    }

    static String reportId(String packageName, String title) {
        String key = groupKey(packageName, title);
        return "notice:app:" + (packageName == null ? "" : packageName)
                + ":" + UUID.nameUUIDFromBytes(key.getBytes(
                java.nio.charset.StandardCharsets.UTF_8));
    }

    static String priorityOf(Insight insight) {
        if (insight == null) return "fyi";
        String value = insight.priority == null ? "" : insight.priority.trim();
        if ("urgent".equals(value) || "action".equals(value)
                || "fyi".equals(value) || "noise".equals(value)) {
            return value;
        }
        String summary = insight.summary == null ? "" : insight.summary;
        if (summary.contains("忽略") || summary.contains("无需")
                || summary.contains("测试") || summary.contains("推广")
                || summary.contains("营销") || summary.contains("优惠")
                || summary.contains("折扣") || summary.contains("广告")
                || summary.contains("处理中") || summary.contains("无结果")
                || summary.contains("状态通知") || summary.contains("灵感")) {
            return "noise";
        }
        if (hasReply(insight) || summary.contains("需要") || summary.contains("需确认")
                || summary.contains("回复") || summary.contains("确认")
                || summary.contains("截止") || summary.contains("今天")
                || summary.contains("明天") || summary.contains("见面")) {
            return "action";
        }
        return "fyi";
    }

    private static boolean hasReply(Insight insight) {
        for (Action action : insight.actions) {
            if ("reply".equals(action.kind)) return true;
        }
        return false;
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

    synchronized Insight get(String groupKey) {
        return groupKey == null ? null : insights.get(groupKey);
    }

    synchronized List<Insight> list() {
        return new ArrayList<>(insights.values());
    }

    void put(Insight insight) {
        if (insight == null || insight.packageName.isEmpty()) return;
        String key = insight.groupKey == null || insight.groupKey.isEmpty()
                ? insight.packageName : insight.groupKey;
        synchronized (this) {
            insights.put(key, insight);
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
                if (insight != null) {
                    String key = insight.groupKey == null || insight.groupKey.isEmpty()
                            ? insight.packageName : insight.groupKey;
                    insights.put(key, insight);
                }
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
