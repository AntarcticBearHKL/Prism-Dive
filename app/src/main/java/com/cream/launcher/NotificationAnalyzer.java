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
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One LLM pass per app burst: summary, app type, suggested actions and
 * knowledge-base operations. The raw notifications are never merged here.
 */
final class NotificationAnalyzer {

    private static final String TAG = "CreamNotifyAI";
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String ENDPOINT =
            "https://opencode.ai/zen/go/v1/chat/completions";
    private static final String MODEL = "deepseek-v4.1-flash";
    private static final long DEBOUNCE_MS = 1_200L;
    private static final int MAX_BATCH = 8;

    private static volatile NotificationAnalyzer instance;

    private final Context context;
    private final NotificationInsights insights;
    private final MemoryService memory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, List<NotificationCenter.Item>> pending = new HashMap<>();
    private final Map<String, Runnable> timers = new HashMap<>();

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
    }

    void onCaptured(NotificationCenter.Item item) {
        if (item == null || item.packageName.isEmpty()) return;
        final String pkg = item.packageName;
        synchronized (pending) {
            List<NotificationCenter.Item> batch = pending.get(pkg);
            if (batch == null) {
                batch = new ArrayList<>();
                pending.put(pkg, batch);
            }
            batch.add(item);
            if (timers.containsKey(pkg)) return;
            Runnable run = () -> flush(pkg);
            timers.put(pkg, run);
            main.postDelayed(run, DEBOUNCE_MS);
        }
    }

    private void flush(String pkg) {
        List<NotificationCenter.Item> batch;
        synchronized (pending) {
            timers.remove(pkg);
            batch = pending.remove(pkg);
        }
        if (batch == null || batch.isEmpty()) return;
        if (batch.size() > MAX_BATCH) {
            batch = new ArrayList<>(batch.subList(batch.size() - MAX_BATCH, batch.size()));
        }
        final List<NotificationCenter.Item> request = batch;
        worker.execute(() -> analyze(pkg, request));
    }

    private void analyze(String pkg, List<NotificationCenter.Item> batch) {
        HttpURLConnection connection = null;
        try {
            String key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(PREF_API_KEY, "");
            key = key == null ? "" : key.trim();
            if (key.isEmpty()) return;

            NotificationCenter.Item latest = batch.get(batch.size() - 1);
            String prompt = buildPrompt(batch, latest);
            JSONObject body = new JSONObject()
                    .put("model", MODEL)
                    .put("messages", new JSONArray()
                            .put(new JSONObject()
                                    .put("role", "system")
                                    .put("content", prompt))
                            .put(new JSONObject()
                                    .put("role", "user")
                                    .put("content", "分析这批通知，只返回 JSON。")))
                    .put("temperature", 0.2)
                    .put("max_tokens", 1200)
                    .put("stream", false);

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            connection = (HttpURLConnection) new URL(ENDPOINT).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(60_000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "cream-launcher/1.0");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("x-opencode-session", "cream-notify");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }

            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String response = readAll(stream);
            if (status < 200 || status >= 300) {
                Log.w(TAG, "HTTP " + status + ": " + clip(response, 400));
                return;
            }

            JSONObject root;
            try {
                JSONObject envelope = new JSONObject(response);
                JSONArray choices = envelope.optJSONArray("choices");
                JSONObject message = null;
                if (choices != null && choices.length() > 0) {
                    JSONObject choice = choices.optJSONObject(0);
                    if (choice != null) message = choice.optJSONObject("message");
                }
                String content = message == null ? "" : message.optString("content", "");
                if (content.trim().isEmpty() && message != null) {
                    content = message.optString("reasoning_content", "");
                }
                String json = extractJson(content);
                if (json.isEmpty()) {
                    Log.w(TAG, "No JSON in model reply: " + clip(content, 300));
                    return;
                }
                root = new JSONObject(json);
            } catch (Exception error) {
                Log.w(TAG, "Unable to parse model reply", error);
                return;
            }

            NotificationInsights.Insight insight = new NotificationInsights.Insight();
            insight.packageName = pkg;
            insight.appLabel = latest.appLabel;
            insight.appType = clip(root.optString("app_type", ""), 24);
            insight.summary = clip(root.optString("summary", ""), 240);
            insight.reply = clip(root.optString("reply", ""), 300);
            insight.itemId = latest.id;
            insight.updated = System.currentTimeMillis();

            JSONArray actions = root.optJSONArray("actions");
            if (actions != null) {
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
                NotificationInsights.Action reply = new NotificationInsights.Action();
                reply.label = "回复：" + clip(insight.reply, 16);
                reply.kind = "reply";
                reply.value = insight.reply;
                insight.actions.add(0, reply);
                if (insight.actions.size() > 3) {
                    insight.actions.remove(insight.actions.size() - 1);
                }
            }

            JSONArray ops = root.optJSONArray("knowledge");
            if (ops != null) {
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
                    } else {
                        String value = topic.isEmpty() ? content : topic + "：" + content;
                        memory.add(value, "fact", "notification:" + pkg,
                                insight.appLabel + " · " + latest.title, "notify");
                    }
                }
            }

            JSONArray prefs = root.optJSONArray("preferences");
            if (prefs != null) {
                java.util.Set<String> muted = context.getSharedPreferences(
                                PREFS, Context.MODE_PRIVATE)
                        .getStringSet("pref_muted_attributes", new java.util.HashSet<>());
                for (int i = 0; i < prefs.length() && i < 3; i++) {
                    JSONObject source = prefs.optJSONObject(i);
                    if (source == null) continue;
                    String attribute = clip(source.optString("attribute", ""), 60).trim();
                    String value = clip(source.optString("value", ""), 240).trim();
                    if (attribute.isEmpty() || value.isEmpty()) continue;
                    if (muted.contains(attribute.toLowerCase(Locale.ROOT))) continue;
                    double confidence = Math.max(0.25,
                            Math.min(0.8, source.optDouble("confidence", 0.45)));
                    MemoryStore.Preference preference = new MemoryStore.Preference();
                    preference.id = java.util.UUID.randomUUID().toString();
                    preference.attribute = attribute;
                    preference.value = value;
                    preference.evidence = clip(source.optString("evidence", ""), 240);
                    preference.question = clip(source.optString("question", ""), 200);
                    if (preference.question.isEmpty()) {
                        preference.question = "我注意到"
                                + clip(preference.evidence.isEmpty()
                                ? value : preference.evidence, 60)
                                + "，要记住「" + clip(value, 40) + "」吗？";
                    }
                    preference.source = insight.appLabel;
                    preference.status = "pending";
                    preference.confidence = confidence;
                    preference.createdAt = System.currentTimeMillis();
                    preference.updatedAt = preference.createdAt;
                    memory.store().upsertPreference(preference);
                }
            }

            insights.put(insight);
        } catch (Exception error) {
            Log.w(TAG, "Notification analysis failed", error);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private String buildPrompt(List<NotificationCenter.Item> batch,
                               NotificationCenter.Item latest) {
        StringBuilder text = new StringBuilder();
        text.append("你是 Cream 的通知分析器。根据下面这批同一应用的通知，")
                .append("判断用户现在需要知道什么、下一步可能做什么。\n\n")
                .append("应用：").append(latest.appLabel)
                .append("（").append(latest.packageName).append("）\n")
                .append("时间范围：").append(time(batch.get(0).postTime))
                .append(" - ").append(time(latest.postTime)).append("\n")
                .append("通知（从旧到新）：\n");
        for (int i = 0; i < batch.size(); i++) {
            NotificationCenter.Item item = batch.get(i);
            text.append(i + 1).append(". 标题：").append(item.title)
                    .append("；内容：").append(item.body).append("\n");
        }
        text.append("\n相关长期记忆（可能为空）：\n");
        List<MemoryService.Hit> memories = memory.search(
                (latest.title == null ? "" : latest.title) + " "
                        + (latest.body == null ? "" : latest.body),
                5, "notify", false);
        if (memories.isEmpty()) text.append("（空）\n");
        for (MemoryService.Hit hit : memories) {
            text.append("- ").append(clip(hit.memory.content, 200)).append("\n");
        }
        text.append("\n只输出一个 JSON 对象，不要 Markdown、不要解释：\n")
                .append("{\n")
                .append("  \"summary\": \"一句话，40 字内，说明发生了什么、需要用户注意什么\",\n")
                .append("  \"app_type\": \"聊天 / 社交 / 购物 / 支付 / 新闻 / 邮件 / 系统 / 其他\",\n")
                .append("  \"actions\": [\n")
                .append("    {\"label\": \"10 字内\", \"kind\": \"open|reply|archive\", ")
                .append("\"value\": \"回复内容，非 reply 为空\"}\n")
                .append("  ],\n")
                .append("  \"reply\": \"聊天消息给出一条可直接发送的回复，否则空字符串\",\n")
                .append("  \"knowledge\": [\n")
                .append("    {\"op\": \"add|update|delete\", \"topic\": \"简短主题\", ")
                .append("\"content\": \"值得长期记住的事实\"}\n")
                .append("  ],\n")
                .append("  \"preferences\": [\n")
                .append("    {\"attribute\": \"饮品偏好\", \"value\": \"喜欢茉莉花茶，不加糖\", ")
                .append("\"confidence\": 0.65, \"evidence\": \"最近三次都点这个\", ")
                .append("\"question\": \"我注意到你常点茉莉花茶，要记住吗？\"}\n")
                .append("  ]\n")
                .append("}\n\n")
                .append("规则：\n")
                .append("- actions 给 2-3 个，按推荐顺序；open 表示打开应用，")
                .append("reply 表示把 value 放进输入框，archive 表示归档这条通知。\n")
                .append("- 聊天软件要说明是谁说了什么，reply 要结合上下文。\n")
                .append("- 只有长期有用的事实才写 knowledge；验证码、促销、临时状态都不要写。")
                .append("update/delete 的 topic 必须与已知知识库完全一致。\n")
                .append("- preferences 只写稳定的个人偏好，0-2 条；健康、政治、宗教、")
                .append("性取向、财务等敏感内容不要写；没有就空数组。confidence 用 0.3-0.8。\n")
                .append("- 不要输出 JSON 以外的任何字符。");
        return text.toString();
    }

    private static boolean hasReplyAction(NotificationInsights.Insight insight) {
        for (NotificationInsights.Action action : insight.actions) {
            if ("reply".equals(action.kind)) return true;
        }
        return false;
    }

    private static String time(long millis) {
        if (millis <= 0L) return "";
        return new SimpleDateFormat("HH:mm", Locale.ENGLISH).format(new Date(millis));
    }

    private static String extractJson(String text) {
        if (text == null) return "";
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return "";
        return text.substring(start, end + 1);
    }

    private static String oneOf(String value, String... allowed) {
        for (String item : allowed) {
            if (item.equals(value)) return value;
        }
        return allowed[0];
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        try (InputStream input = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        }
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}
