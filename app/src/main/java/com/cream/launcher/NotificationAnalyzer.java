package com.cream.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One continuous conversation per application. Every new notification is a
 * new user turn in that conversation; the model updates the same report
 * through the update_notification_report tool instead of creating one report
 * per notification.
 */
final class NotificationAnalyzer {

    private static final String TAG = "CreamNotifyAI";
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String ENDPOINT =
            "https://opencode.ai/zen/go/v1/chat/completions";
    private static final String MODEL = "deepseek-v4.1-flash";
    private static final String UPDATE_TOOL = "update_notification_report";
    private static final int MAX_ROUNDS = 4;
    private static final int MAX_CONTEXT_MESSAGES = 40;
    private static final int MAX_BATCH = 8;

    private static volatile NotificationAnalyzer instance;

    static final class ConversationEntry {
        final String groupKey;
        final String packageName;
        final String title;
        final String subtitle;
        final long updatedAt;

        ConversationEntry(String groupKey, String packageName, String title,
                          String subtitle, long updatedAt) {
            this.groupKey = groupKey;
            this.packageName = packageName;
            this.title = title;
            this.subtitle = subtitle;
            this.updatedAt = updatedAt;
        }
    }

    private static final class ThreadState {
        final String packageName;
        final String title;
        final String groupKey;
        String appLabel;
        final String conversationId;
        final String reportId;
        final JSONArray messages = new JSONArray();
        final List<NotificationCenter.Item> queue = new ArrayList<>();
        boolean running;
        int notifications;
        String summary = "";
        long updatedAt;
        long lastDbSavedAt = -1L;

        ThreadState(String packageName, String appLabel, String title) {
            this.packageName = packageName;
            this.title = NotificationInsights.normalizeTitle(title);
            this.groupKey = NotificationInsights.groupKey(packageName, this.title);
            this.appLabel = appLabel == null || appLabel.isEmpty()
                    ? packageName : appLabel;
            this.conversationId = "notify-" + UUID.randomUUID().toString();
            this.reportId = NotificationInsights.reportId(packageName, this.title);
            this.updatedAt = System.currentTimeMillis();
        }
    }

    private final Context context;
    private final NotificationInsights insights;
    private final MemoryService memory;
    private final NotificationThreadStore threadStore;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, ThreadState> threads = new LinkedHashMap<>();
    private boolean preferenceMigrationStarted;

    static NotificationAnalyzer get(Context context) {
        if (instance == null) {
            synchronized (NotificationAnalyzer.class) {
                if (instance == null) {
                    instance = new NotificationAnalyzer(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private NotificationAnalyzer(Context context) {
        this.context = context;
        this.insights = NotificationInsights.getInstance(context);
        this.memory = MemoryService.get(context);
        this.threadStore = new NotificationThreadStore(context);
        loadThreads();
    }

    void onCaptured(NotificationCenter.Item item) {
        if (item == null || item.packageName == null || item.packageName.isEmpty()) {
            return;
        }
        // Verification codes are recognized locally and collected into the
        // shared report immediately; they never wait for or consume the LLM.
        if (NotificationCodes.isVerificationCode(item)) return;
        String title = NotificationInsights.normalizeTitle(item.title);
        String groupKey = NotificationInsights.groupKey(item.packageName, title);
        ThreadState selected;
        synchronized (threads) {
            selected = threads.get(groupKey);
            if (selected == null) {
                selected = new ThreadState(item.packageName, item.appLabel, title);
                threads.put(groupKey, selected);
            }
        }
        final ThreadState thread = selected;
        synchronized (thread) {
            thread.queue.add(item);
            thread.updatedAt = System.currentTimeMillis();
        }
        worker.execute(() -> runIfIdle(thread));
    }

    /**
     * Groups notifications that were already on the home before title-based
     * reports existed, so opening a report does not wait for a new arrival.
     */
    void backfillExisting() {
        List<NotificationCenter.Item> notices =
                NotificationCenter.getInstance(context).list();
        if (notices.isEmpty()) return;
        Map<String, List<NotificationCenter.Item>> groups = new LinkedHashMap<>();
        for (NotificationCenter.Item item : notices) {
            if (NotificationCodes.isVerificationCode(item)) continue;
            if (item.id != null && item.id.startsWith("sim-")) continue;
            String key = NotificationInsights.groupKey(item.packageName, item.title);
            List<NotificationCenter.Item> group = groups.get(key);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(key, group);
            }
            group.add(item);
        }
        for (Map.Entry<String, List<NotificationCenter.Item>> entry : groups.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            ThreadState target;
            synchronized (threads) {
                ThreadState selected = threads.get(entry.getKey());
                if (selected == null) {
                    NotificationCenter.Item latest = entry.getValue().get(0);
                    selected = new ThreadState(latest.packageName, latest.appLabel,
                            latest.title);
                    threads.put(entry.getKey(), selected);
                }
                target = selected;
            }
            synchronized (target) {
                if (target.messages.length() > 0 || !target.queue.isEmpty()) continue;
                target.queue.addAll(entry.getValue());
                target.updatedAt = System.currentTimeMillis();
            }
            worker.execute(() -> runIfIdle(target));
        }
    }

    /** Snapshot used by HISTORY; newest conversations first. */
    List<ConversationEntry> conversations() {
        List<ThreadState> copy;
        synchronized (threads) {
            copy = new ArrayList<>(threads.values());
        }
        List<ConversationEntry> out = new ArrayList<>();
        for (ThreadState thread : copy) {
            synchronized (thread) {
                if (thread.messages.length() == 0) continue;
                String time = time(thread.updatedAt);
                NotificationInsights.Insight insight = insights.get(thread.groupKey);
                StringBuilder subtitle = new StringBuilder("NOTIFICATIONS · ")
                        .append(thread.notifications).append(" 条");
                if (insight != null) {
                    String priority = NotificationInsights.priorityOf(insight)
                            .toUpperCase(Locale.ROOT);
                    String preview = insight.headline == null ? "" : insight.headline.trim();
                    if (preview.isEmpty() && insight.summary != null) {
                        preview = insight.summary.trim();
                    }
                    subtitle.append(" · ").append(priority);
                    if (!preview.isEmpty()) {
                        subtitle.append(" · ").append(clip(preview, 26));
                    }
                }
                if (!time.isEmpty()) subtitle.append(" · ").append(time);
                String conversationName = thread.appLabel
                        + (thread.title.isEmpty() ? "" : " · "
                        + NotificationInsights.displayTitle(thread.title));
                out.add(new ConversationEntry(thread.groupKey, thread.packageName,
                        HistoryLabels.notification(conversationName),
                        subtitle.toString(), thread.updatedAt));
            }
        }
        out.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return out;
    }

    JSONObject conversation(String groupKey) {
        if (groupKey == null || groupKey.isEmpty()) return null;
        ThreadState thread;
        synchronized (threads) {
            thread = threads.get(groupKey);
        }
        if (thread == null) return null;
        synchronized (thread) {
            JSONObject json = threadJson(thread);
            NotificationInsights.Insight insight = insights.get(thread.groupKey);
            if (insight != null) {
                try {
                    json.put("insight", insight.toJson());
                } catch (Exception ignored) {
                }
            }
            return json;
        }
    }

    /**
     * One-time migration: older notification-derived preference candidates
     * used to wait for a YES/NO question. They now go straight into RagMem and
     * are marked confirmed so no question card appears.
     */
    synchronized void migratePendingPreferences() {
        if (preferenceMigrationStarted) return;
        preferenceMigrationStarted = true;
        Thread migration = new Thread(() -> {
            try {
                List<MemoryStore.Preference> pending =
                        memory.store().pendingPreferences();
                int migrated = 0;
                for (MemoryStore.Preference preference : pending) {
                    if (preference == null) continue;
                    if ("CREAM".equalsIgnoreCase(preference.source)) {
                        memory.store().setPreferenceStatus(preference.id, "muted");
                        continue;
                    }
                    String attribute = clip(preference.attribute, 60).trim();
                    String value = clip(preference.value, 240).trim();
                    if (!attribute.isEmpty() && !value.isEmpty()) {
                        String content = attribute + "：" + value;
                        MemoryService.AddResult added = memory.addIfNew(content,
                                "preference", "user",
                                "notification:" + (preference.source == null
                                        ? "" : preference.source), "notify");
                        if (added != null && added.memory != null) migrated++;
                    }
                    memory.store().setPreferenceStatus(preference.id, "confirmed");
                }
                if (migrated > 0) {
                    Log.i(TAG, "migrated " + migrated
                            + " pending preferences into long-term memory");
                }
            } catch (Exception error) {
                Log.w(TAG, "preference migration failed", error);
            }
        }, "preference-migrate");
        migration.setDaemon(true);
        migration.start();
    }

    private void runIfIdle(ThreadState thread) {
        ProviderStore.Config provider = ProviderStore.active(context);
        if (provider == null || !provider.usable()) return;
        synchronized (thread) {
            if (thread.running || thread.queue.isEmpty()) return;
            thread.running = true;
        }
        boolean more = false;
        try {
            runNextBatch(thread);
        } catch (Throwable error) {
            Log.w(TAG, "notification conversation failed", error);
            appendAssistant(thread, "分析失败：" + clip(message(error), 300), null, true);
            persistThreads();
        } finally {
            synchronized (thread) {
                thread.running = false;
                more = !thread.queue.isEmpty();
            }
        }
        if (more) worker.execute(() -> runIfIdle(thread));
    }

    private void runNextBatch(ThreadState thread) {
        List<NotificationCenter.Item> batch;
        synchronized (thread) {
            if (thread.queue.isEmpty()) return;
            int count = Math.min(MAX_BATCH, thread.queue.size());
            batch = new ArrayList<>(thread.queue.subList(0, count));
            thread.queue.subList(0, count).clear();
        }
        appendUserMessages(thread, batch);
        persistThreads();
        NotificationCenter.Item latest = batch.get(batch.size() - 1);
        runConversation(thread, latest);
    }

    private void appendUserMessages(ThreadState thread,
                                    List<NotificationCenter.Item> batch) {
        for (NotificationCenter.Item item : batch) {
            try {
                JSONObject message = new JSONObject()
                        .put("role", "user")
                        .put("content", formatNotification(item))
                        .put("ui_time", item.postTime > 0
                                ? item.postTime : System.currentTimeMillis());
                synchronized (thread) {
                    thread.messages.put(message);
                    thread.notifications++;
                    thread.updatedAt = System.currentTimeMillis();
                }
            } catch (Exception error) {
                Log.w(TAG, "Unable to append notification prompt", error);
            }
        }
    }

    private void runConversation(ThreadState thread, NotificationCenter.Item latest) {
        boolean hadText = false;
        for (int round = 0; round < MAX_ROUNDS; round++) {
            JSONObject message;
            try {
                message = request(thread, latest);
            } catch (Exception error) {
                Log.w(TAG, "notification LLM request failed", error);
                appendAssistant(thread, "分析失败：" + clip(message(error), 300),
                        null, true);
                persistThreads();
                return;
            }
            if (message == null) {
                appendAssistant(thread, "分析失败：模型没有返回结果", null, true);
                persistThreads();
                return;
            }
            String content = cleanContent(message.optString("content", ""));
            JSONArray toolCalls = message.optJSONArray("tool_calls");
            boolean hasToolCalls = toolCalls != null && toolCalls.length() > 0;
            appendAssistant(thread, content, toolCalls, false);
            if (!hasToolCalls && !content.trim().isEmpty()) hadText = true;
            if (hasToolCalls) {
                for (int i = 0; i < toolCalls.length(); i++) {
                    JSONObject call = toolCalls.optJSONObject(i);
                    if (call == null) continue;
                    executeToolCall(thread, latest, call);
                }
                persistThreads();
                continue;
            }
            if (!content.trim().isEmpty()) {
                JSONObject root = extractObject(content);
                if (root != null && (root.has("summary") || root.has("actions")
                        || root.has("knowledge"))) {
                    executeReport(thread, latest, root);
                }
            }
            break;
        }
        if (!hadText) {
            appendAssistant(thread,
                    thread.summary.isEmpty() ? "通知报告已更新。" : thread.summary,
                    null, true);
        }
        persistThreads();
    }

    private void executeToolCall(ThreadState thread, NotificationCenter.Item latest,
                                 JSONObject call) {
        String id = call.optString("id", "");
        JSONObject function = call.optJSONObject("function");
        String name = function == null ? "" : function.optString("name", "");
        JSONObject args = parseObject(function == null
                ? "" : function.optString("arguments", "{}"));
        JSONObject result;
        if (UPDATE_TOOL.equals(name)) {
            result = executeReport(thread, latest, args);
        } else {
            result = error("未知工具：" + name);
        }
        try {
            JSONObject tool = new JSONObject()
                    .put("role", "tool")
                    .put("tool_call_id", id)
                    .put("content", result.toString())
                    .put("ui_time", System.currentTimeMillis());
            synchronized (thread) {
                thread.messages.put(tool);
                thread.updatedAt = System.currentTimeMillis();
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to append tool result", error);
        }
    }

    /**
     * The persistent report is NotificationInsights; the report id already
     * matches MainActivity's notice:app:* digest. A tool call only replaces
     * the analysis, never the raw notification rows.
     */
    private JSONObject executeReport(ThreadState thread, NotificationCenter.Item latest,
                                     JSONObject root) {
        if (root == null) root = new JSONObject();
        NotificationInsights.Insight previous = insights.get(thread.groupKey);
        NotificationInsights.Insight insight = new NotificationInsights.Insight();
        insight.packageName = thread.packageName;
        insight.appLabel = thread.appLabel;
        insight.groupKey = thread.groupKey;
        insight.title = thread.title;
        insight.itemId = latest == null ? "" : latest.id;
        insight.updated = System.currentTimeMillis();

        String summary = cleanContent(root.optString("summary", "")).trim();
        if (summary.isEmpty() && previous != null) summary = previous.summary;
        if (summary.isEmpty()) summary = "通知报告已更新";
        insight.summary = clip(summary, 240);

        String appType = root.optString("app_type", "").trim();
        if (appType.isEmpty() && previous != null) appType = previous.appType;
        insight.appType = clip(appType, 24);

        String reply = root.optString("reply", "").trim();
        if (reply.isEmpty() && previous != null) reply = previous.reply;
        insight.reply = clip(reply, 300);

        JSONArray actions = root.optJSONArray("actions");
        if (actions != null) {
            parseActions(insight, actions);
        } else if (previous != null) {
            for (NotificationInsights.Action action : previous.actions) {
                NotificationInsights.Action copy = new NotificationInsights.Action();
                copy.label = action.label;
                copy.kind = action.kind;
                copy.value = action.value;
                insight.actions.add(copy);
            }
        }
        if (insight.actions.isEmpty()) {
            NotificationInsights.Action open = new NotificationInsights.Action();
            open.label = "打开 " + insight.appLabel;
            open.kind = "open";
            insight.actions.add(open);
            NotificationInsights.Action archive = new NotificationInsights.Action();
            archive.label = "归档";
            archive.kind = "archive";
            insight.actions.add(archive);
        }
        if (!insight.reply.isEmpty() && !hasReplyAction(insight)) {
            NotificationInsights.Action replyAction = new NotificationInsights.Action();
            replyAction.label = "回复：" + clip(insight.reply, 16);
            replyAction.kind = "reply";
            replyAction.value = insight.reply;
            insight.actions.add(0, replyAction);
            while (insight.actions.size() > 3) {
                insight.actions.remove(insight.actions.size() - 1);
            }
        }

        String priority = normalizedPriority(root.optString("priority", ""));
        if (priority.isEmpty() && previous != null) priority = previous.priority;
        if (priority.isEmpty()) {
            priority = derivePriority(insight.summary, insight.appType, insight);
        }
        insight.priority = priority;
        String headline = cleanContent(root.optString("headline", "")).trim();
        if (headline.isEmpty() && previous != null) headline = previous.headline;
        if (headline.isEmpty()) headline = insight.summary;
        insight.headline = clip(headline, 160);
        boolean needsAction = root.has("needs_action")
                ? root.optBoolean("needs_action", false)
                : previous != null ? previous.needsAction
                : ("action".equals(priority) || "urgent".equals(priority));
        if ("noise".equals(priority) || "fyi".equals(priority)) needsAction = false;
        insight.needsAction = needsAction;
        String actionHint = cleanContent(root.optString("action_hint", "")).trim();
        if (actionHint.isEmpty() && previous != null) actionHint = previous.actionHint;
        if (actionHint.isEmpty() && needsAction) {
            for (NotificationInsights.Action action : insight.actions) {
                if ("archive".equals(action.kind)) continue;
                actionHint = action.label;
                break;
            }
        }
        insight.actionHint = clip(actionHint, 120);
        JSONArray points = root.optJSONArray("key_points");
        if (points != null) {
            for (int i = 0; i < points.length() && insight.keyPoints.size() < 4; i++) {
                String point = cleanContent(points.optString(i, "")).trim();
                if (!point.isEmpty()) insight.keyPoints.add(clip(point, 160));
            }
        } else if (previous != null) {
            insight.keyPoints.addAll(previous.keyPoints);
        }
        if ("noise".equals(priority)) insight.keyPoints.clear();

        // Notification analysis is strictly read-only: it only refreshes this
        // report/insight. It never creates todos or reminders and never writes
        // memories on its own; acting on a notification stays a manual choice.
        insights.put(insight);
        NotificationRelay.get(context).onInsight(insight);
        synchronized (thread) {
            thread.summary = insight.summary;
            thread.updatedAt = System.currentTimeMillis();
        }
        Log.i(TAG, "report " + thread.reportId + " updated: "
                + clip(insight.summary, 100));
        try {
            return ok(thread, insight);
        } catch (Exception error) {
            return error("报告已更新，但结果编码失败");
        }
    }

    private void parseActions(NotificationInsights.Insight insight, JSONArray actions) {
        for (int i = 0; i < actions.length() && insight.actions.size() < 3; i++) {
            JSONObject source = actions.optJSONObject(i);
            if (source == null) continue;
            NotificationInsights.Action action = new NotificationInsights.Action();
            action.label = clip(source.optString("label", ""), 24);
            action.kind = oneOf(source.optString("kind", "open"),
                    "open", "reply", "archive");
            action.value = source.optString("value", "");
            if (!action.label.isEmpty()) insight.actions.add(action);
        }
    }

    private void applyKnowledge(ThreadState thread, NotificationCenter.Item latest,
                                NotificationInsights.Insight insight, JSONArray ops,
                                StringBuilder notes, List<String> handled) {
        for (int i = 0; i < ops.length() && i < 5; i++) {
            JSONObject op = ops.optJSONObject(i);
            if (op == null) continue;
            String action = op.optString("op", "add");
            String topic = op.optString("topic", "");
            String content = op.optString("content", "");
            if (content.isEmpty()) continue;
            if ("delete".equals(action)) {
                List<MemoryService.Hit> hits = memory.search(
                        topic + " " + content, 1, "notify", false);
                if (!hits.isEmpty()) {
                    memory.softDelete(hits.get(0).memory.id, "notify");
                }
                if (notes.length() > 0) notes.append("；");
                notes.append("忘记：").append(clip(content, 80));
                handled.add("忘记：" + clip(content, 40));
            } else {
                String value = topic.isEmpty() ? content : topic + "：" + content;
                String source = thread.appLabel + " · "
                        + (latest == null ? "" : latest.title);
                MemoryService.AddResult added = memory.addIfNew(value, "fact",
                        "notification:" + thread.packageName, source, "notify");
                if (added != null && added.memory != null) {
                    if (notes.length() > 0) notes.append("；");
                    notes.append(clip(value, 120));
                    handled.add("记住：" + clip(value, 44));
                }
            }
        }
    }

    private void applyPreferences(ThreadState thread, NotificationInsights.Insight insight,
                                  JSONArray prefs, StringBuilder notes,
                                  List<String> handled) {
        if (prefs == null) return;
        for (int i = 0; i < prefs.length() && i < 3; i++) {
            JSONObject source = prefs.optJSONObject(i);
            if (source == null) continue;
            String attribute = clip(source.optString("attribute", ""), 60).trim();
            String value = clip(source.optString("value", ""), 240).trim();
            if (attribute.isEmpty() || value.isEmpty()) continue;
            if (source.optDouble("confidence", 0.6) < 0.55) continue;
            String content = attribute + "：" + value;
            MemoryService.AddResult added = memory.addIfNew(content,
                    "preference", "user",
                    "notification:" + thread.packageName, "notify");
            if (added == null || added.memory == null) continue;
            if (notes.length() > 0) notes.append("；");
            notes.append("偏好：").append(clip(content, 120));
            handled.add("偏好：" + clip(content, 40));
        }
    }

    private void applyTodos(JSONArray items, List<String> handled) {
        if (items == null || items.length() == 0) return;
        MiniAppStore store = new MiniAppStore(context);
        Set<String> existing = new HashSet<>();
        for (MiniAppStore.Todo todo : store.todos()) {
            if (todo == null || todo.done) continue;
            String norm = normalizeHandledText(todo.text);
            if (!norm.isEmpty()) existing.add(norm);
        }
        int added = 0;
        for (int i = 0; i < items.length() && added < 2; i++) {
            Object raw = items.opt(i);
            String text = raw instanceof JSONObject
                    ? ((JSONObject) raw).optString("text", "")
                    : raw == null ? "" : String.valueOf(raw);
            text = clip(text, 120).trim();
            String norm = normalizeHandledText(text);
            if (text.isEmpty() || norm.isEmpty() || !existing.add(norm)) continue;
            store.addTodo(text);
            handled.add("待办：" + clip(text, 40));
            added++;
        }
    }

    private void applyReminders(JSONArray items, List<String> handled) {
        if (items == null || items.length() == 0) return;
        ProactiveEngine engine = ProactiveEngine.get(context);
        Set<String> existing = new HashSet<>();
        for (ProactiveStore.Reminder reminder : engine.upcomingReminders()) {
            if (reminder == null) continue;
            String norm = normalizeHandledText(reminder.title);
            if (!norm.isEmpty()) existing.add(norm);
        }
        long now = System.currentTimeMillis();
        int added = 0;
        for (int i = 0; i < items.length() && added < 2; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String title = clip(item.optString("title", ""), 80).trim();
            String body = clip(item.optString("body", ""), 240).trim();
            long when = parseReminderAt(item.optString("at", ""));
            String norm = normalizeHandledText(title);
            if (title.isEmpty() || norm.isEmpty()
                    || when <= now + 60_000L
                    || when > now + 366L * 24L * 60L * 60L * 1000L) {
                continue;
            }
            if (!existing.add(norm)) continue;
            ProactiveStore.Reminder reminder = engine.addReminder(title, body, when);
            if (reminder == null) continue;
            handled.add("提醒：" + clip(title, 34) + " · " + time(when));
            added++;
        }
    }

    private static String normalizeHandledText(String value) {
        if (value == null) return "";
        return value.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{Punct}，。；：、？！“”‘’（）【】《》·—…]+", "");
    }

    private static long parseReminderAt(String value) {
        if (value == null || value.trim().isEmpty()) return 0L;
        String text = value.trim();
        try {
            if (text.matches("\\d+")) {
                long millis = Long.parseLong(text);
                return millis < 1_000_000_000_000L ? millis * 1000L : millis;
            }
            if (text.matches("\\d{1,2}:\\d{2}")) {
                String[] parts = text.split(":");
                Calendar at = Calendar.getInstance();
                at.set(Calendar.HOUR_OF_DAY, Integer.parseInt(parts[0]));
                at.set(Calendar.MINUTE, Integer.parseInt(parts[1]));
                at.set(Calendar.SECOND, 0);
                at.set(Calendar.MILLISECOND, 0);
                if (at.getTimeInMillis() <= System.currentTimeMillis()) {
                    at.add(Calendar.DAY_OF_YEAR, 1);
                }
                return at.getTimeInMillis();
            }
            try {
                return java.time.OffsetDateTime.parse(text)
                        .toInstant().toEpochMilli();
            } catch (Exception ignored) {
            }
            try {
                return java.time.LocalDateTime.parse(text.replace(' ', 'T'))
                        .atZone(java.time.ZoneId.systemDefault())
                        .toInstant().toEpochMilli();
            } catch (Exception ignored) {
            }
            String[] formats = {
                    "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm",
                    "yyyy-MM-dd HH:mm:ss", "yyyy/MM/dd HH:mm:ss"
            };
            for (String format : formats) {
                try {
                    SimpleDateFormat parser = new SimpleDateFormat(format,
                            Locale.ENGLISH);
                    parser.setLenient(false);
                    Date date = parser.parse(text);
                    if (date != null) return date.getTime();
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return 0L;
    }

    private JSONObject request(ThreadState thread, NotificationCenter.Item latest)
            throws Exception {
        ProviderStore.Config provider = ProviderStore.active(context);
        if (provider == null || !provider.usable()) {
            throw new IllegalStateException("未配置可用的模型提供商");
        }
        ProviderClient.CallConfig cfg = ProviderClient.fromStore(provider);
        cfg.retries = 0;
        ProviderClient.Result reply = ProviderClient.generate(
                cfg,
                requestMessages(thread, latest),
                new JSONArray().put(reportTool()),
                2400, false, null, null, null, 0.2d);
        if (reply == null) throw new IllegalStateException("模型没有返回结果");
        if (reply.aborted) throw new IllegalStateException("请求已取消");
        if (!reply.ok || reply.error != null) {
            ProviderClient.Error err = reply.error;
            String text = err == null || err.message == null ? "模型请求失败" : err.message;
            String prefix = err != null && err.status > 0 ? "HTTP " + err.status + " " : "";
            throw new IllegalStateException(prefix + clip(text, 300));
        }
        JSONObject message = new JSONObject();
        message.put("role", "assistant");
        message.put("content", reply.text == null ? "" : reply.text);
        if (reply.reasoning != null && !reply.reasoning.isEmpty()) {
            message.put("reasoning_content", reply.reasoning);
        }
        JSONArray calls = new JSONArray();
        for (ProviderClient.ToolCall call : reply.toolCalls) {
            JSONObject fn = new JSONObject();
            fn.put("name", call.name == null ? "" : call.name);
            fn.put("arguments", call.arguments == null ? "" : call.arguments);
            JSONObject row = new JSONObject();
            row.put("id", call.id == null || call.id.isEmpty()
                    ? "call_" + calls.length() : call.id);
            row.put("type", "function");
            row.put("function", fn);
            calls.put(row);
        }
        if (calls.length() > 0) message.put("tool_calls", calls);
        return message;
    }

    private JSONArray requestMessages(ThreadState thread, NotificationCenter.Item latest)
            throws Exception {
        JSONArray out = new JSONArray();
        out.put(new JSONObject().put("role", "system")
                .put("content", systemPrompt(thread)));
        String memoryContext = memoryContext(latest);
        if (!memoryContext.isEmpty()) {
            out.put(new JSONObject().put("role", "system")
                    .put("content", "相关长期记忆（参考）：\n" + memoryContext));
        }
        String state = stateContext();
        if (!state.isEmpty()) {
            out.put(new JSONObject().put("role", "system")
                    .put("content", "当前已有待办和提醒（不要重复添加）：\n" + state));
        }
        int start = Math.max(0, thread.messages.length() - MAX_CONTEXT_MESSAGES);
        while (start < thread.messages.length()) {
            JSONObject source = thread.messages.optJSONObject(start);
            if (source != null && "tool".equals(source.optString("role"))) {
                start++;
            } else {
                break;
            }
        }
        for (int i = start; i < thread.messages.length(); i++) {
            JSONObject source = thread.messages.optJSONObject(i);
            if (source == null) continue;
            if (source.optBoolean("ui_hidden", false)) continue;
            JSONObject copy = new JSONObject();
            String role = source.optString("role", "");
            if (role.isEmpty()) continue;
            copy.put("role", role);
            if (source.has("content")) copy.put("content", source.optString("content"));
            if (source.has("tool_calls")) copy.put("tool_calls", source.optJSONArray("tool_calls"));
            if (source.has("tool_call_id")) copy.put("tool_call_id", source.optString("tool_call_id"));
            if (source.has("name")) copy.put("name", source.optString("name"));
            out.put(copy);
        }
        return out;
    }

    private String memoryContext(NotificationCenter.Item latest) {
        if (latest == null) return "";
        List<MemoryService.Hit> hits = memory.search(
                (latest.title == null ? "" : latest.title) + " "
                        + (latest.body == null ? "" : latest.body),
                5, "notify", false);
        StringBuilder text = new StringBuilder();
        for (MemoryService.Hit hit : hits) {
            if (text.length() > 0) text.append('\n');
            text.append("- ").append(clip(hit.memory.content, 200));
        }
        return text.toString();
    }

    private String stateContext() {
        StringBuilder text = new StringBuilder();
        try {
            MiniAppStore local = new MiniAppStore(context);
            int shown = 0;
            for (MiniAppStore.Todo todo : local.todos()) {
                if (todo == null || todo.done || todo.text == null) continue;
                if (shown > 0) text.append('\n');
                text.append("- [待办] ").append(clip(todo.text, 80));
                if (++shown >= 8) break;
            }
            int reminders = 0;
            for (ProactiveStore.Reminder reminder
                    : ProactiveEngine.get(context).upcomingReminders()) {
                if (reminder == null) continue;
                if (text.length() > 0) text.append('\n');
                text.append("- [提醒] ").append(clip(reminder.title, 60))
                        .append(" @ ").append(time(reminder.at));
                if (++reminders >= 6) break;
            }
        } catch (Exception ignored) {
        }
        return text.toString();
    }

    private JSONObject reportTool() throws Exception {
        JSONObject properties = new JSONObject()
                .put("report_id", new JSONObject().put("type", "string")
                        .put("description", "固定报告 id"))
                .put("summary", new JSONObject().put("type", "string")
                        .put("description", "一句话总结当前所有通知"))
                .put("priority", new JSONObject().put("type", "string")
                        .put("enum", new JSONArray().put("urgent")
                                .put("action").put("fyi").put("noise"))
                        .put("description", "urgent / action / fyi / noise"))
                .put("headline", new JSONObject().put("type", "string")
                        .put("description", "用户先看到的一句话；noise 写清楚为何可忽略"))
                .put("needs_action", new JSONObject().put("type", "boolean")
                        .put("description", "用户是否需要回复、确认或决定"))
                .put("action_hint", new JSONObject().put("type", "string")
                        .put("description", "需要处理时，一句话说明下一步"))
                .put("key_points", stringArraySchema(
                        "0-4 个具体事实；谁、什么、时间、数字；不要空话"))
                .put("app_type", new JSONObject().put("type", "string")
                        .put("description", "聊天 / 社交 / 购物 / 支付 / 新闻 / 邮件 / 系统 / 其他"))
                .put("reply", new JSONObject().put("type", "string")
                        .put("description", "如果需要直接回复，填写回复内容，否则空字符串"))
                .put("actions", arraySchema(new JSONObject()
                        .put("label", new JSONObject().put("type", "string"))
                        .put("kind", new JSONObject().put("type", "string"))
                        .put("value", new JSONObject().put("type", "string"))));
        JSONObject parameters = new JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", new JSONArray().put("summary")
                        .put("priority").put("headline"));
        JSONObject function = new JSONObject()
                .put("name", UPDATE_TOOL)
                .put("description", "更新这个应用的唯一通知报告；"
                        + "必须在每次处理新通知后调用。")
                .put("parameters", parameters);
        return new JSONObject().put("type", "function")
                .put("function", function);
    }

    private static JSONObject arraySchema(JSONObject itemProperties) throws Exception {
        return new JSONObject().put("type", "array")
                .put("items", new JSONObject().put("type", "object")
                        .put("properties", itemProperties));
    }

    private static JSONObject stringArraySchema(String description) throws Exception {
        return new JSONObject().put("type", "array")
                .put("description", description)
                .put("items", new JSONObject().put("type", "string"));
    }

    private String systemPrompt(ThreadState thread) {
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm EEE",
                Locale.ENGLISH).format(new Date());
        return "你是棱跃的通知分析 Agent，只负责一个应用中的一个通知标题："
                + thread.appLabel + "（" + thread.packageName + "），"
                + "标题：" + NotificationInsights.displayTitle(thread.title) + "。\n"
                + "现在时间：" + now + "（本地时间）。\n"
                + "这是该应用 + 该标题的持续对话。标题不同就是不同报告，"
                + "不要跨标题合并。\n"
                + "这是一个持续对话。每条新通知都是同一对话的新输入；"
                + "不要新建对话，也不要新建通知报告。\n"
                + "唯一报告 id：" + thread.reportId + "。\n"
                + "每次处理新通知后，必须调用 update_notification_report 更新这个报告。"
                + "报告要综合对话中所有通知，而不是只回复最后一条。\n"
                + "原始通知行由系统保留；报告只写总结、分析、回复和行动建议，"
                + "不要把原始通知合并成一条。\n"
                + "你只做分析和建议，不能自动执行任何操作：绝不创建待办或提醒，"
                + "绝不写入长期记忆或偏好，也不要替用户做决定或生成提问。\n"
                + "priority 只能是 urgent、action、fyi、noise：\n"
                + "- urgent：安全、支付失败、验证码、今天截止、必须马上回复或决定。\n"
                + "- action：需要回复、确认或决定，但不紧急。\n"
                + "- fyi：有信息价值，但不需要动作。\n"
                + "- noise：广告、推广、营销、优惠券、纯状态、进度、测试、无意义或明显没信息量的内容；"
                + "这些必须判为 noise，会被汇总进“无用通知”报告，不再单独展示。"
                + "headline 要直接说可忽略，key_points 留空。\n"
                + "headline：用户第一眼看到的一句话，具体、短；不要重复 summary。\n"
                + "key_points：0-4 条具体事实，写清谁、什么、时间、数字；不要空话，不要重复 headline。\n"
                + "needs_action=true 时 action_hint 写下一步；否则 key_points 只保留有用信息。\n"
                + "actions 给 2-3 个，kind 只能是 open、reply、archive；"
                + "reply 是可直接发送的内容，否则空字符串。\n"
                + "工具调用后可以给一句很短的最终说明；不要输出 Markdown。";
    }

    private void appendAssistant(ThreadState thread, String content,
                                 JSONArray toolCalls, boolean hidden) {
        try {
            JSONObject message = new JSONObject()
                    .put("role", "assistant")
                    .put("content", cleanContent(content))
                    .put("ui_time", System.currentTimeMillis());
            if (toolCalls != null && toolCalls.length() > 0) {
                message.put("tool_calls", toolCalls);
            }
            if (hidden) message.put("ui_hidden", true);
            synchronized (thread) {
                thread.messages.put(message);
                thread.updatedAt = System.currentTimeMillis();
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to append assistant message", error);
        }
    }

    private JSONObject ok(ThreadState thread, NotificationInsights.Insight insight)
            throws Exception {
        JSONArray handled = new JSONArray();
        for (String item : insight.handled) handled.put(item);
        return new JSONObject()
                .put("ok", true)
                .put("report_id", thread.reportId)
                .put("notifications", thread.notifications)
                .put("summary", insight.summary)
                .put("actions", insight.actions.size())
                .put("handled", handled);
    }

    private static JSONObject error(String message) {
        try {
            return new JSONObject().put("ok", false)
                    .put("error", clip(message, 400));
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private void persistThreads() {
        List<ThreadState> copy;
        synchronized (threads) {
            copy = new ArrayList<>(threads.values());
        }
        JSONArray array = new JSONArray();
        ConversationDb db = ConversationDb.get(context);
        for (ThreadState thread : copy) {
            synchronized (thread) {
                if (thread.messages.length() == 0) continue;
                try {
                    JSONObject tj = threadJson(thread);
                    array.put(tj);
                    if (thread.lastDbSavedAt != thread.updatedAt) {
                        JSONObject meta = new JSONObject();
                        meta.put("package", thread.packageName);
                        meta.put("app", thread.appLabel);
                        meta.put("group", thread.groupKey);
                        meta.put("report_id", thread.reportId);
                        meta.put("conversation", thread.conversationId);
                        db.saveNotificationConversation(thread.conversationId,
                                thread.appLabel + " · " + NotificationInsights.displayTitle(thread.title),
                                thread.updatedAt, thread.updatedAt, meta,
                                new JSONArray(thread.messages.toString()));
                        thread.lastDbSavedAt = thread.updatedAt;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        threadStore.save(array);
    }

    private JSONObject threadJson(ThreadState thread) {
        JSONObject json = new JSONObject();
        try {
            json.put("package", thread.packageName);
            json.put("app", thread.appLabel);
            json.put("group", thread.groupKey);
            json.put("title", thread.title);
            json.put("conversation", thread.conversationId);
            json.put("report", thread.reportId);
            json.put("messages", new JSONArray(thread.messages.toString()));
            json.put("notifications", thread.notifications);
            json.put("summary", thread.summary);
            json.put("updated", thread.updatedAt);
        } catch (Exception ignored) {
        }
        return json;
    }

    private void loadThreads() {
        JSONArray saved = threadStore.load();
        if (saved == null) return;
        synchronized (threads) {
            for (int i = 0; i < saved.length(); i++) {
                JSONObject json = saved.optJSONObject(i);
                if (json == null) continue;
                String pkg = json.optString("package", "");
                if (pkg.isEmpty()) continue;
                String title = json.optString("title", "");
                ThreadState thread = new ThreadState(pkg,
                        json.optString("app", pkg), title);
                JSONArray messages = json.optJSONArray("messages");
                if (messages != null) {
                    for (int j = 0; j < messages.length(); j++) {
                        JSONObject message = messages.optJSONObject(j);
                        if (message != null) thread.messages.put(message);
                    }
                }
                thread.notifications = json.optInt("notifications",
                        thread.messages.length());
                thread.summary = json.optString("summary", "");
                thread.updatedAt = json.optLong("updated",
                        System.currentTimeMillis());
                thread.running = false;
                threads.put(thread.groupKey, thread);
            }
        }
    }

    private static String formatNotification(NotificationCenter.Item item) {
        String at = time(item.postTime);
        return "【新通知】" + (at.isEmpty() ? "" : at) + "\n"
                + "应用：" + item.appLabel + "\n"
                + "标题：" + (item.title == null ? "" : item.title) + "\n"
                + "内容：" + (item.body == null ? "" : item.body);
    }

    private static JSONObject extractObject(String text) {
        if (text == null) return null;
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return new JSONObject(text.substring(start, end + 1));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static JSONObject parseObject(String text) {
        if (text == null || text.trim().isEmpty()) return new JSONObject();
        try {
            JSONObject object = new JSONObject(text);
            return object == null ? new JSONObject() : object;
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private static boolean hasReplyAction(NotificationInsights.Insight insight) {
        for (NotificationInsights.Action action : insight.actions) {
            if ("reply".equals(action.kind)) return true;
        }
        return false;
    }

    private static String normalizedPriority(String value) {
        switch (value == null ? "" : value.trim().toLowerCase(Locale.ROOT)) {
            case "urgent": return "urgent";
            case "action": return "action";
            case "fyi": return "fyi";
            case "noise": return "noise";
            default: return "";
        }
    }

    private static String derivePriority(String summary, String appType,
                                         NotificationInsights.Insight insight) {
        String text = summary == null ? "" : summary;
        if (text.contains("忽略") || text.contains("无需") || text.contains("测试")
                || text.contains("推广") || text.contains("营销") || text.contains("优惠")
                || text.contains("折扣") || text.contains("广告") || text.contains("活动")
                || text.contains("处理中") || text.contains("无结果")
                || text.contains("状态通知") || text.contains("灵感")) {
            return "noise";
        }
        if (hasReplyAction(insight)
                || text.contains("需要") || text.contains("需确认") || text.contains("回复")
                || text.contains("截止") || text.contains("今天") || text.contains("明天")
                || text.contains("确认") || text.contains("见面") || text.contains("当面")
                || text.contains("导师") || text.contains("联系")) {
            return "action";
        }
        return "fyi";
    }

    private static String oneOf(String value, String... allowed) {
        for (String item : allowed) {
            if (item.equals(value)) return item;
        }
        return allowed.length == 0 ? "" : allowed[0];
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

    private static String time(long millis) {
        if (millis <= 0) return "";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.ENGLISH)
                .format(new Date(millis));
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String cleanContent(String value) {
        return value == null || "null".equals(value.trim()) ? "" : value;
    }

    private static String message(Throwable error) {
        if (error == null) return "unknown";
        String text = error.getMessage();
        return text == null || text.isEmpty() ? error.getClass().getSimpleName() : text;
    }
}
