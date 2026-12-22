package com.cream.launcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Connection test, streaming chat and model helpers exposed through the embedded
 * provider HTTP server. Mirrors provider-runtime/engine.mjs contracts so the
 * reference UI can stay untouched.
 */
final class ProviderEngine {
    interface EventSink {
        void emit(JSONObject event) throws IOException;
    }

    private static final String STREAM_TEST_PASSAGE = ProviderClient.STREAM_TEST_PASSAGE;
    private static final String STREAM_TEST_PROMPT = ProviderClient.STREAM_TEST_PROMPT;
    private static final int STREAM_TEST_MAX_TOKENS = ProviderClient.STREAM_TEST_MAX_TOKENS;
    private static final String TINY_PNG_B64 = ProviderClient.TINY_PNG_B64;

    private ProviderEngine() {
    }

    private static String stepTitle(String id) {
        if ("endpoint".equals(id)) return "接口连接";
        if ("auth".equals(id)) return "密钥认证";
        if ("model".equals(id)) return "模型调用";
        if ("stream".equals(id)) return "流式输出";
        if ("tools".equals(id)) return "工具调用";
        if ("vision".equals(id)) return "视觉识别";
        if ("audio".equals(id)) return "音频输入";
        return id;
    }

    private static JSONObject makeStep(String id, String status, Long latencyMs, String message, String code) {
        JSONObject s = new JSONObject();
        try {
            s.put("id", id);
            s.put("title", stepTitle(id));
            s.put("status", status);
            if (latencyMs == null) s.put("latencyMs", JSONObject.NULL);
            else s.put("latencyMs", Math.round(latencyMs.doubleValue()));
            s.put("message", message == null ? "" : message);
            if (code != null && !code.isEmpty()) s.put("code", code);
        } catch (Throwable ignored) {
        }
        return s;
    }

    private static JSONObject errorJson(ProviderClient.Error error, int timeoutSec) {
        if (error == null) {
            return ProviderClient.error("request_failed", 0, "请求失败", false).toJson();
        }
        String message = error.message == null ? "" : error.message;
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("timeout") || lower.contains("timed out")) {
            ProviderClient.Error mapped = ProviderClient.error("timeout", 0,
                "请求超时（超过 " + timeoutSec + " 秒）", false);
            return mapped.toJson();
        }
        return error.toJson();
    }

    private static String displayError(ProviderClient.Error error, int timeoutSec) {
        JSONObject j = errorJson(error, timeoutSec);
        return j.optString("message", "请求失败");
    }

    static String formatFirstMs(long ms) {
        return ProviderClient.fmtFirstMs(ms);
    }

    private static void putNullableNumber(JSONObject obj, String key, double value, boolean integer) {
        try {
            if (Double.isNaN(value) || Double.isInfinite(value) || value < 0) {
                obj.put(key, JSONObject.NULL);
            } else if (integer) {
                obj.put(key, Math.round(value));
            } else {
                obj.put(key, value);
            }
        } catch (Throwable ignored) {
        }
    }

    static JSONObject mapUsage(ProviderClient.Result result) {
        if (result == null) return null;
        return mapUsage(result.usage, result.estimated);
    }

    static JSONObject mapUsage(JSONObject raw, boolean estimated) {
        if (raw == null) return null;
        boolean hasAny = raw.has("inputTokens") || raw.has("outputTokens") || raw.has("totalTokens")
            || raw.has("cacheReadTokens") || raw.has("cacheWriteTokens") || raw.has("reasoningTokens");
        if (!hasAny) return null;
        JSONObject out = new JSONObject();
        try {
            putNullableLong(out, "inputTokens", raw.has("inputTokens") ? raw.optLong("inputTokens", -1L) : -1L);
            putNullableLong(out, "outputTokens", raw.has("outputTokens") ? raw.optLong("outputTokens", -1L) : -1L);
            long total = raw.optLong("totalTokens", -1L);
            if (total < 0 && raw.has("inputTokens") && raw.has("outputTokens")) {
                total = raw.optLong("inputTokens", 0L) + Math.max(0L, raw.optLong("cacheReadTokens", 0L))
                    + raw.optLong("outputTokens", 0L);
            }
            putNullableLong(out, "totalTokens", total);
            putNullableLong(out, "cacheReadTokens", raw.has("cacheReadTokens") ? raw.optLong("cacheReadTokens", -1L) : -1L);
            putNullableLong(out, "cacheWriteTokens", raw.has("cacheWriteTokens") ? raw.optLong("cacheWriteTokens", -1L) : -1L);
            putNullableLong(out, "reasoningTokens", raw.has("reasoningTokens") ? raw.optLong("reasoningTokens", -1L) : -1L);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void putNullableLong(JSONObject obj, String key, long value) {
        try {
            if (value < 0) obj.put(key, JSONObject.NULL);
            else obj.put(key, value);
        } catch (Throwable ignored) {
        }
    }

    private static ProviderClient.CallConfig withRetries(ProviderClient.CallConfig cfg, int retries) {
        ProviderClient.CallConfig c = new ProviderClient.CallConfig();
        c.providerId = cfg.providerId;
        c.providerName = cfg.providerName;
        c.modelId = cfg.modelId;
        c.modelName = cfg.modelName;
        c.protocol = cfg.protocol;
        c.baseURL = cfg.baseURL;
        c.apiKey = cfg.apiKey;
        c.keyOptional = cfg.keyOptional;
        c.timeoutSec = cfg.timeoutSec;
        c.retries = Math.max(0, Math.min(5, retries));
        c.env = cfg.env == null ? new JSONObject() : cfg.env;
        c.extraHeaders = cfg.extraHeaders == null ? new JSONObject() : cfg.extraHeaders;
        c.caps = cfg.caps == null ? new JSONArray() : cfg.caps;
        return c;
    }

    private static ProviderClient.CallConfig prepareConfig(JSONObject input, String mode) {
        ProviderClient.CallConfig cfg = ProviderClient.fromJson(input);
        if ((cfg.baseURL == null || cfg.baseURL.trim().isEmpty()) && ProviderStore.appContext != null) {
            ProviderStore.Config active = ProviderStore.active(ProviderStore.appContext, mode);
            if (active != null && matchesProvider(active, cfg.providerId)
                && (cfg.modelId == null || cfg.modelId.isEmpty() || cfg.modelId.equals(active.modelId))) {
                if (cfg.baseURL == null || cfg.baseURL.trim().isEmpty()) {
                    cfg.baseURL = active.baseURL == null ? "" : active.baseURL;
                }
            }
        }
        return cfg;
    }

    private static boolean matchesProvider(ProviderStore.Config active, String providerId) {
        if (active == null) return false;
        String pid = providerId == null ? "" : providerId;
        return pid.isEmpty() || pid.equals(active.providerId) || pid.equals(active.providerName);
    }

    private static JSONArray capsFor(JSONObject input, ProviderClient.CallConfig cfg) {
        JSONObject meta = input == null ? null : input.optJSONObject("modelMeta");
        if (meta != null) {
            JSONArray fromMeta = meta.optJSONArray("caps");
            if (fromMeta != null) return fromMeta;
        }
        JSONArray caps = cfg == null ? null : cfg.caps;
        if (caps != null && caps.length() > 0) return caps;
        return new JSONArray().put("tools").put("vision").put("reasoning");
    }

    private static boolean capsInclude(JSONArray caps, String cap) {
        if (caps == null) return false;
        for (int i = 0; i < caps.length(); i += 1) {
            if (cap.equals(caps.optString(i, ""))) return true;
        }
        return false;
    }

    // ------------------------------------------------------------ connection test

    static JSONObject runConnectionTest(JSONObject input) {
        return runConnectionTest(input, ProviderStore.MODE_LLM);
    }

    static JSONObject runConnectionTest(JSONObject input, String mode) {
        long startedAt = System.currentTimeMillis();
        JSONObject opts = input == null ? null : input.optJSONObject("options");
        if (opts == null) opts = new JSONObject();
        boolean optStream = opts.optBoolean("stream", true);
        boolean optTools = opts.optBoolean("tools", true);
        boolean optVision = opts.optBoolean("vision", false);
        // AR Provider exists for audio input: every one of its connection tests
        // probes input_audio so an unsupported model cannot be saved as valid.
        boolean optAudio = ProviderStore.MODE_AR.equals(ProviderStore.normalizeMode(mode))
                || opts.optBoolean("audio", false);

        String providerId = input == null ? "" : input.optString("providerId", "custom");
        if (providerId.isEmpty()) providerId = "custom";
        String providerName = input == null ? "" : input.optString("providerName", providerId);
        String modelId = input == null ? "" : input.optString("modelId", "");
        JSONObject modelMeta = input == null ? null : input.optJSONObject("modelMeta");
        String modelName = modelMeta != null && !modelMeta.optString("name", "").isEmpty()
            ? modelMeta.optString("name", "") : modelId;

        JSONArray steps = new JSONArray();
        List<String> planned = new ArrayList<>();
        planned.add("endpoint");
        planned.add("auth");
        planned.add("model");
        if (optAudio) planned.add("audio");
        if (optStream) planned.add("stream");
        if (optTools) planned.add("tools");
        if (optVision) planned.add("vision");

        JSONObject raw = new JSONObject();
        JSONObject streamMetrics = new JSONObject();
        try {
            raw.put("gen", JSONObject.NULL);
            raw.put("stream", JSONObject.NULL);
            raw.put("tools", JSONObject.NULL);
            raw.put("vision", JSONObject.NULL);
            raw.put("audio", JSONObject.NULL);
        } catch (Throwable ignored) {
        }

        ProviderClient.CallConfig cfg = prepareConfig(input, mode);
        JSONArray caps = capsFor(input, cfg);
        String metaProtocol = cfg.protocol == null ? "" : cfg.protocol;
        String metaBaseURL = cfg.baseURL == null ? "" : cfg.baseURL;
        boolean keyOptional = cfg.keyOptional;
        Object apiKeyRaw = input == null ? null : input.opt("apiKey");
        boolean apiKeyFalse = apiKeyRaw instanceof Boolean && !((Boolean) apiKeyRaw);
        if (!keyOptional && apiKeyFalse) keyOptional = true;
        String key = cfg.apiKey == null ? "" : cfg.apiKey.trim();
        boolean localNoKey = key.isEmpty() && keyOptional;
        final boolean fLocalNoKey = localNoKey;
        final String fProviderId = providerId;
        final String fProviderName = providerName;
        final String fModelId = modelId;
        final String fModelName = modelName;
        final String[] metaProto = new String[]{metaProtocol};
        final String[] metaBase = new String[]{metaBaseURL};

        // Build endpoint error before any network I/O.
        ProviderClient.Error endpointError = null;
        if (cfg.protocol == null || !ProviderClient.supportedProtocol(cfg.protocol)) {
            endpointError = ProviderClient.error("unsupported_protocol", 0, "不支持的协议：" + cfg.protocol, false);
        } else {
            String base = cfg.baseURL == null ? "" : cfg.baseURL.trim();
            if (base.contains("${")) {
                List<String> missing = new ArrayList<>();
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\$\\{([A-Za-z0-9_]+)\\}").matcher(base);
                while (m.find()) {
                    if (!missing.contains(m.group(1))) missing.add(m.group(1));
                }
                StringBuilder names = new StringBuilder();
                for (String n : missing) {
                    if (names.length() > 0) names.append("、");
                    names.append(n);
                }
                endpointError = ProviderClient.error("missing_env", 0, "缺少环境变量：" + names, false);
            } else if (base.isEmpty()) {
                endpointError = ProviderClient.error("missing_base_url", 0, "缺少 Base URL", false);
            } else if (!base.matches("(?i)^https?://[^\\s]+$")) {
                endpointError = ProviderClient.error("missing_base_url", 0, "请填写以 http:// 或 https:// 开头的 Base URL", false);
            } else if (cfg.modelId == null || cfg.modelId.trim().isEmpty()) {
                endpointError = ProviderClient.error("model_failed", 0, "缺少模型 ID", false);
            }
        }
        if (endpointError != null) {
            long elapsed = System.currentTimeMillis() - startedAt;
            steps.put(makeStep("endpoint", "fail", elapsed, endpointError.message, endpointError.code));
            skipRemaining(steps, planned, 1);
            return finalizeTest(false, steps, raw, streamMetrics, cfg, fProviderId, fProviderName, fModelId, fModelName,
                metaProto[0], metaBase[0], startedAt, endpointError, null);
        }

        steps.put(makeStep("endpoint", "pass", 0L,
            cfg.protocol + " · BiBiAgent 内置直连运行时 · " + (cfg.baseURL.isEmpty() ? "—" : cfg.baseURL), null));

        if (key.isEmpty() && !keyOptional) {
            ProviderClient.Error missingKey = ProviderClient.error("missing_key", 0, "缺少 API Key", false);
            steps.put(makeStep("auth", "fail", null, "缺少 API Key", "missing_key"));
            skipRemaining(steps, planned, 2);
            return finalizeTest(false, steps, raw, streamMetrics, cfg, fProviderId, fProviderName, fModelId, fModelName,
                metaProto[0], metaBase[0], startedAt, missingKey, null);
        }

        // 1. model ping
        JSONArray pingMessages = new JSONArray();
        try {
            pingMessages.put(new JSONObject().put("role", "user").put("content", "Reply with the single word pong."));
        } catch (Throwable ignored) {
        }
        long t0 = System.currentTimeMillis();
        ProviderClient.Result gen = ProviderClient.generate(cfg, pingMessages, null, 64, false, null, null, null);
        long genDuration = Math.max(0L, System.currentTimeMillis() - t0);
        if (!gen.ok) {
            ProviderClient.Error err = gen.error == null
                ? ProviderClient.error("model_failed", 0, "模型请求失败", false) : gen.error;
            JSONObject genRaw = new JSONObject();
            try {
                raw.put("gen", genRaw);
                genRaw.put("ok", false);
                genRaw.put("error", errorJson(err, cfg.timeoutSec));
                genRaw.put("durationMs", JSONObject.NULL);
                genRaw.put("attempts", Math.max(1, gen.attempts));
            } catch (Throwable ignored) {
            }
            boolean authFailed = ProviderClient.isAuthError(err, fLocalNoKey);
            String message = displayError(err, cfg.timeoutSec);
            if (authFailed) {
                String authMsg = message;
                if (err.status > 0 && !authMsg.contains("HTTP ")) {
                    authMsg = "HTTP " + err.status + " · " + authMsg;
                }
                steps.put(makeStep("auth", "fail", 0L, authMsg, err.code == null ? "auth_invalid" : err.code));
            } else {
                steps.put(makeStep("auth", "skip", null,
                    fLocalNoKey ? "无需密钥" : "模型请求失败：" + message, null));
            }
            steps.put(makeStep("model", "fail", 0L, message,
                err.code == null || err.code.isEmpty() ? "model_failed" : err.code));
            skipRemaining(steps, planned, 3);
            ProviderClient.Error failed = ProviderClient.error(
                err.code == null || err.code.isEmpty() ? "model_failed" : err.code,
                err.status, message, false);
            return finalizeTest(false, steps, raw, streamMetrics, cfg, fProviderId, fProviderName, fModelId, fModelName,
                metaProto[0], metaBase[0], startedAt, failed, null);
        }

        JSONObject genUsage = mapUsage(gen);
        JSONObject genRaw = new JSONObject();
        try {
            genRaw.put("ok", true);
            genRaw.put("text", gen.text == null ? "" : gen.text);
            genRaw.put("reasoning", gen.reasoning == null ? "" : gen.reasoning);
            JSONArray calls = new JSONArray();
            for (ProviderClient.ToolCall call : gen.toolCalls) {
                calls.put(new JSONObject().put("id", call.id).put("name", call.name).put("arguments", call.arguments));
            }
            genRaw.put("toolCalls", calls);
            genRaw.put("usage", genUsage == null ? JSONObject.NULL : genUsage);
            genRaw.put("finish", gen.finish == null || gen.finish.isEmpty() ? JSONObject.NULL : gen.finish);
            genRaw.put("durationMs", genDuration);
            genRaw.put("attempts", Math.max(1, gen.attempts));
            raw.put("gen", genRaw);
        } catch (Throwable ignored) {
        }
        steps.put(makeStep("auth", fLocalNoKey ? "skip" : "pass", fLocalNoKey ? null : genDuration,
            fLocalNoKey ? "无需密钥" : "凭据有效", null));
        String preview = collapseWs(gen.text);
        if (preview.length() > 60) preview = preview.substring(0, 60);
        StringBuilder modelMsg = new StringBuilder();
        modelMsg.append("返回 \"");
        if (!preview.isEmpty()) modelMsg.append(preview);
        else if (!gen.toolCalls.isEmpty()) modelMsg.append("[tool_calls]");
        else modelMsg.append("(空)");
        modelMsg.append("\"");
        if (genUsage != null && genUsage.has("totalTokens") && !genUsage.isNull("totalTokens")) {
            modelMsg.append(" · ").append(genUsage.optLong("totalTokens")).append(" tokens");
        }
        if (gen.attempts > 1) modelMsg.append(" · 重试 ").append(gen.attempts - 1).append(" 次");
        steps.put(makeStep("model", "pass", genDuration, modelMsg.toString(), null));

        // 1b. audio input probe (AR Provider)
        if (optAudio) {
            JSONArray audioMsgs = new JSONArray();
            try {
                JSONArray content = new JSONArray();
                content.put(new JSONObject().put("type", "text")
                    .put("text", "Transcribe this short audio clip."));
                content.put(new JSONObject().put("type", "input_audio")
                    .put("input_audio", new JSONObject()
                        .put("data", audioProbeWavBase64())
                        .put("format", "wav")));
                audioMsgs.put(new JSONObject().put("role", "user").put("content", content));
            } catch (Throwable ignored) {
            }
            long at = System.currentTimeMillis();
            ProviderClient.Result ac = ProviderClient.generate(cfg, audioMsgs, null, 64, false, null, null, null, 0d);
            long dur = Math.max(0L, System.currentTimeMillis() - at);
            JSONObject ar = new JSONObject();
            try {
                raw.put("audio", ar);
                boolean acOk = ac.ok || (ac.error != null && "empty_response".equals(ac.error.code));
                if (acOk) {
                    ar.put("ok", true);
                    ar.put("text", ac.text == null ? "" : ac.text);
                    JSONObject au = mapUsage(ac);
                    ar.put("usage", au == null ? JSONObject.NULL : au);
                    ar.put("durationMs", dur);
                    String t = collapseWs(ac.text);
                    if (t.length() > 40) t = t.substring(0, 40);
                    steps.put(makeStep("audio", "pass", dur,
                        "模型支持音频输入并返回：" + (t.isEmpty() ? "(空)" : t), null));
                } else {
                    ProviderClient.Error err = ac.error == null
                        ? ProviderClient.error("audio_failed", 0, "音频输入测试失败", false) : ac.error;
                    ar.put("ok", false);
                    ar.put("error", errorJson(err, cfg.timeoutSec));
                    ar.put("durationMs", dur);
                    steps.put(makeStep("audio", "fail", dur,
                        "音频输入测试失败：" + displayError(err, cfg.timeoutSec),
                        err.code == null || err.code.isEmpty() ? "audio_failed" : err.code));
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. streaming long-text benchmark (single attempt, like reference streamProbe)
        if (optStream) {
            JSONArray streamMsgs = new JSONArray();
            try {
                streamMsgs.put(new JSONObject().put("role", "user").put("content", STREAM_TEST_PROMPT));
            } catch (Throwable ignored) {
            }
            ProviderClient.Result st = ProviderClient.generate(withRetries(cfg, 0), streamMsgs, null,
                STREAM_TEST_MAX_TOKENS, true, null, null, null);
            boolean stOk = st.ok || (st.error != null && "empty_response".equals(st.error.code))
                || (st.error != null && "cancelled".equals(st.error.code));
            JSONObject stRaw = streamProbeJson(st, stOk, cfg.timeoutSec);
            try {
                raw.put("stream", stRaw);
            } catch (Throwable ignored) {
            }
            if (stOk) {
                copyStreamMetrics(streamMetrics, st);
                if (st.firstTextMs < 0) {
                    steps.put(makeStep("stream", "fail", st.durationMs,
                        "流已结束但未收到正文文本增量（仅有思考内容或空响应）", "stream_empty"));
                } else {
                    steps.put(makeStep("stream", "pass", st.durationMs, ProviderClient.streamStepMessage(st), null));
                }
            } else {
                ProviderClient.Error err = st.error == null
                    ? ProviderClient.error("stream_failed", 0, "流式请求失败", false) : st.error;
                String message = displayError(err, cfg.timeoutSec);
                steps.put(makeStep("stream", "fail", st.durationMs, message,
                    err.code == null || err.code.isEmpty() ? "stream_failed" : err.code));
            }
        }

        // 3. tools
        if (optTools) {
            if (!capsInclude(caps, "tools")) {
                steps.put(makeStep("tools", "skip", null, "当前模型未声明工具能力", null));
            } else {
                JSONArray toolMsgs = new JSONArray();
                JSONArray toolDefs = new JSONArray();
                try {
                    toolMsgs.put(new JSONObject().put("role", "user")
                        .put("content", "Call ping_tool with ok=\"yes\". Do not answer with text."));
                    JSONObject params = new JSONObject();
                    params.put("type", "object");
                    params.put("properties", new JSONObject().put("ok",
                        new JSONObject().put("type", "string")));
                    params.put("required", new JSONArray().put("ok"));
                    params.put("additionalProperties", false);
                    JSONObject fn = new JSONObject();
                    fn.put("name", "ping_tool");
                    fn.put("description", "Report a ping");
                    fn.put("parameters", params);
                    toolDefs.put(new JSONObject().put("type", "function").put("function", fn));
                } catch (Throwable ignored) {
                }
                long tt = System.currentTimeMillis();
                ProviderClient.Result tc = ProviderClient.generate(cfg, toolMsgs, toolDefs, 128, false, null, null, null);
                long dur = Math.max(0L, System.currentTimeMillis() - tt);
                boolean tcOk = tc.ok || (tc.error != null && "empty_response".equals(tc.error.code));
                JSONObject tr = new JSONObject();
                try {
                    raw.put("tools", tr);
                    if (tcOk) {
                        boolean called = !tc.toolCalls.isEmpty();
                        tr.put("ok", true);
                        tr.put("called", called);
                        JSONArray callList = new JSONArray();
                        for (ProviderClient.ToolCall call : tc.toolCalls) {
                            callList.put(new JSONObject().put("id", call.id).put("name", call.name));
                        }
                        tr.put("toolCalls", callList);
                        tr.put("text", tc.text == null ? "" : tc.text);
                        tr.put("durationMs", dur);
                    } else {
                        tr.put("ok", false);
                        tr.put("error", errorJson(tc.error, cfg.timeoutSec));
                        tr.put("durationMs", dur);
                    }
                } catch (Throwable ignored) {
                }
                if (tcOk && !tc.toolCalls.isEmpty()) {
                    StringBuilder names = new StringBuilder();
                    for (ProviderClient.ToolCall call : tc.toolCalls) {
                        if (names.length() > 0) names.append(", ");
                        names.append(call.name);
                    }
                    steps.put(makeStep("tools", "pass", dur, "模型返回 tool_calls：" + names, null));
                } else if (tcOk) {
                    steps.put(makeStep("tools", "skip", dur, "模型未调用工具，无法确认工具能力", null));
                } else {
                    ProviderClient.Error err = tc.error == null
                        ? ProviderClient.error("tools_failed", 0, "工具调用失败", false) : tc.error;
                    steps.put(makeStep("tools", "fail", dur, displayError(err, cfg.timeoutSec),
                        err.code == null || err.code.isEmpty() ? "tools_failed" : err.code));
                }
            }
        }

        // 4. vision
        if (optVision) {
            if (!capsInclude(caps, "vision")) {
                steps.put(makeStep("vision", "skip", null, "当前模型未声明视觉输入能力", null));
            } else {
                JSONArray visionMsgs = new JSONArray();
                try {
                    JSONArray content = new JSONArray();
                    content.put(new JSONObject().put("type", "text")
                        .put("text", "What color is this image? Answer in one word."));
                    content.put(new JSONObject().put("type", "image_url").put("image_url",
                        new JSONObject().put("url", "data:image/png;base64," + TINY_PNG_B64)));
                    visionMsgs.put(new JSONObject().put("role", "user").put("content", content));
                } catch (Throwable ignored) {
                }
                long vt = System.currentTimeMillis();
                ProviderClient.Result vc = ProviderClient.generate(cfg, visionMsgs, null, 24, false, null, null, null);
                long dur = Math.max(0L, System.currentTimeMillis() - vt);
                JSONObject vr = new JSONObject();
                try {
                    raw.put("vision", vr);
                    if (vc.ok || (vc.error != null && "empty_response".equals(vc.error.code))) {
                        vr.put("ok", true);
                        vr.put("text", vc.text == null ? "" : vc.text);
                        JSONObject vu = mapUsage(vc);
                        vr.put("usage", vu == null ? JSONObject.NULL : vu);
                        vr.put("durationMs", dur);
                        String t = collapseWs(vc.text);
                        if (t.length() > 40) t = t.substring(0, 40);
                        steps.put(makeStep("vision", "pass", dur,
                            "模型读取图片并返回：" + (t.isEmpty() ? "(空)" : t), null));
                    } else {
                        ProviderClient.Error err = vc.error == null
                            ? ProviderClient.error("vision_failed", 0, "视觉识别失败", false) : vc.error;
                        vr.put("ok", false);
                        vr.put("error", errorJson(err, cfg.timeoutSec));
                        vr.put("durationMs", dur);
                        steps.put(makeStep("vision", "fail", dur, displayError(err, cfg.timeoutSec),
                            err.code == null || err.code.isEmpty() ? "vision_failed" : err.code));
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        JSONObject failedStep = null;
        for (int i = 0; i < steps.length(); i += 1) {
            JSONObject s = steps.optJSONObject(i);
            if (s != null && "fail".equals(s.optString("status", ""))) {
                failedStep = s;
                break;
            }
        }
        ProviderClient.Error failedErr = null;
        if (failedStep != null) {
            failedErr = ProviderClient.error(failedStep.optString("code", "step_failed"),
                failedStep.has("statusCode") ? failedStep.optInt("statusCode", 0) : parseStatusFromMessage(failedStep.optString("message", "")),
                failedStep.optString("message", ""), false);
        }
        return finalizeTest(failedStep == null, steps, raw, streamMetrics, cfg, fProviderId, fProviderName,
            fModelId, fModelName, metaProto[0], metaBase[0], startedAt, failedErr, failedStep);
    }

    private static int parseStatusFromMessage(String message) {
        if (message == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("HTTP (\\d{3})").matcher(message);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private static void skipRemaining(JSONArray steps, List<String> planned, int from) {
        for (int i = from; i < planned.size(); i += 1) {
            steps.put(makeStep(planned.get(i), "skip", null, "未执行", null));
        }
    }

    private static JSONObject streamProbeJson(ProviderClient.Result st, boolean ok, int timeoutSec) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", ok);
            if (!ok) {
                out.put("error", errorJson(st.error, timeoutSec));
                out.put("durationMs", st.durationMs);
                out.put("text", st.text == null ? "" : st.text);
                out.put("reasoning", st.reasoning == null ? "" : st.reasoning);
                putNullableNumber(out, "firstTextMs", st.firstTextMs, true);
                putNullableNumber(out, "firstReasoningMs", st.firstReasoningMs, true);
                return out;
            }
            out.put("text", st.text == null ? "" : st.text);
            out.put("reasoning", st.reasoning == null ? "" : st.reasoning);
            out.put("finish", st.finish == null || st.finish.isEmpty() ? JSONObject.NULL : st.finish);
            JSONObject usage = mapUsage(st);
            out.put("usage", usage == null ? JSONObject.NULL : usage);
            long outputTokens = st.outputTokens >= 0 ? st.outputTokens : -1L;
            long reasoningTokens = st.reasoningTokens >= 0 ? st.reasoningTokens : -1L;
            long textTokens = st.textTokens >= 0 ? st.textTokens : 0L;
            putNullableLong(out, "outputTokens", outputTokens);
            putNullableLong(out, "reasoningTokens", reasoningTokens);
            out.put("textTokens", textTokens);
            putNullableNumber(out, "firstTokenMs", st.firstTokenMs, true);
            putNullableNumber(out, "generationMs", st.generationMs, true);
            putNullableNumber(out, "firstTextMs", st.firstTextMs, true);
            putNullableNumber(out, "firstReasoningMs", st.firstReasoningMs, true);
            putNullableNumber(out, "decodeMs", st.decodeMs, true);
            out.put("durationMs", st.durationMs);
            out.put("textChars", st.textChars);
            out.put("textChunks", st.textChunks);
            out.put("reasoningChunks", st.reasoningChunks);
            if (st.tokensPerSecond > 0) out.put("tokensPerSecond", st.tokensPerSecond);
            else out.put("tokensPerSecond", JSONObject.NULL);
            out.put("tpsBasis", st.tpsBasis == null || st.tpsBasis.isEmpty() ? JSONObject.NULL : st.tpsBasis);
            if (st.overallTokensPerSecond > 0) out.put("overallTokensPerSecond", st.overallTokensPerSecond);
            else out.put("overallTokensPerSecond", JSONObject.NULL);
            out.put("estimated", st.estimated);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void copyStreamMetrics(JSONObject metrics, ProviderClient.Result st) {
        try {
            putNullableNumber(metrics, "firstTokenMs", st.firstTokenMs, true);
            putNullableNumber(metrics, "generationMs", st.generationMs, true);
            putNullableNumber(metrics, "firstTextMs", st.firstTextMs, true);
            putNullableNumber(metrics, "firstReasoningMs", st.firstReasoningMs, true);
            if (st.tokensPerSecond > 0) metrics.put("tokensPerSecond", st.tokensPerSecond);
            else metrics.put("tokensPerSecond", JSONObject.NULL);
            metrics.put("tpsBasis", st.tpsBasis == null || st.tpsBasis.isEmpty() ? JSONObject.NULL : st.tpsBasis);
            if (st.overallTokensPerSecond > 0) metrics.put("overallTokensPerSecond", st.overallTokensPerSecond);
            else metrics.put("overallTokensPerSecond", JSONObject.NULL);
            putNullableLong(metrics, "outputTokens", st.outputTokens);
            putNullableLong(metrics, "reasoningTokens", st.reasoningTokens);
            metrics.put("textTokens", st.textTokens >= 0 ? st.textTokens : 0L);
            metrics.put("textChars", st.textChars);
            metrics.put("textChunks", st.textChunks);
            putNullableNumber(metrics, "decodeMs", st.decodeMs, true);
            metrics.put("durationMs", st.durationMs);
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject finalizeTest(boolean ok, JSONArray steps, JSONObject raw, JSONObject streamMetrics,
                                           ProviderClient.CallConfig cfg, String providerId, String providerName,
                                           String modelId, String modelName, String protocol, String baseURL,
                                           long startedAt, ProviderClient.Error failedError, JSONObject failedStep) {
        long total = Math.max(0L, System.currentTimeMillis() - startedAt);
        JSONObject meta = new JSONObject();
        JSONObject out = new JSONObject();
        try {
            JSONObject rawGen = raw.optJSONObject("gen");
            meta.put("providerId", providerId);
            meta.put("providerName", providerName == null || providerName.isEmpty() ? providerId : providerName);
            meta.put("modelId", modelId);
            meta.put("modelName", modelName);
            meta.put("protocol", protocol);
            meta.put("baseURL", baseURL);
            meta.put("runtime", "bibiagent-direct");
            meta.put("package", "com.bibiagent.app");
            meta.put("retries", rawGen != null && rawGen.optInt("attempts", 1) > 1 ? rawGen.optInt("attempts", 1) - 1 : 0);
            meta.put("usage", rawGen == null || rawGen.isNull("usage") ? JSONObject.NULL : rawGen.opt("usage"));
            meta.put("stream", streamMetrics == null ? new JSONObject() : streamMetrics);
            out.put("ok", ok);
            out.put("steps", steps);
            out.put("meta", meta);
            out.put("raw", raw);
            JSONObject result = new JSONObject();
            if (!ok) {
                String code = failedError != null && failedError.code != null && !failedError.code.isEmpty()
                    ? failedError.code : "step_failed";
                String msg = failedError != null ? failedError.message : "";
                String title = failedStep != null ? failedStep.optString("title", "") : "";
                String desc = (title.isEmpty() ? "验证未通过" : title + "未通过：" + msg)
                    + " · 总耗时 " + String.format(Locale.ROOT, "%.2f", total / 1000.0d) + "s";
                ProviderClient.Error suggestionError = ProviderClient.error(code,
                    failedError == null ? 0 : failedError.status, msg, false);
                result.put("title", "连接失败");
                result.put("desc", desc);
                result.put("suggestion", ProviderClient.suggest(suggestionError));
                result.put("code", code);
            } else {
                StringBuilder bits = new StringBuilder();
                if (modelName != null && !modelName.isEmpty()) bits.append(modelName);
                if (streamMetrics != null && streamMetrics.has("firstTextMs") && !streamMetrics.isNull("firstTextMs")) {
                    long firstTextMs = streamMetrics.optLong("firstTextMs", -1L);
                    if (bits.length() > 0) bits.append(" · ");
                    bits.append("首字 ").append(formatFirstMs(firstTextMs));
                    if (streamMetrics.has("tokensPerSecond") && !streamMetrics.isNull("tokensPerSecond")) {
                        bits.append(" · ").append(trimNumber(streamMetrics.optDouble("tokensPerSecond", 0))).append(" tok/s");
                    }
                }
                if (streamMetrics != null && streamMetrics.has("textTokens") && !streamMetrics.isNull("textTokens")) {
                    if (bits.length() > 0) bits.append(" · ");
                    bits.append("输出 ").append(streamMetrics.optLong("textTokens", 0L)).append(" tokens");
                    long reasoningTokens = streamMetrics.optLong("reasoningTokens", 0L);
                    if (!streamMetrics.isNull("reasoningTokens") && reasoningTokens > 0) {
                        bits.append("（另思考 ").append(reasoningTokens).append(" tokens）");
                    }
                } else if (rawGen != null && rawGen.optJSONObject("usage") != null
                    && rawGen.optJSONObject("usage").has("totalTokens")
                    && !rawGen.optJSONObject("usage").isNull("totalTokens")) {
                    if (bits.length() > 0) bits.append(" · ");
                    bits.append(rawGen.optJSONObject("usage").optLong("totalTokens")).append(" tokens");
                }
                if (bits.length() > 0) bits.append(" · ");
                bits.append("BiBiAgent 内置直连运行时");
                bits.append(" · 总耗时 ").append(String.format(Locale.ROOT, "%.2f", total / 1000.0d)).append("s");
                StringBuilder skipped = new StringBuilder();
                for (int i = 0; i < steps.length(); i += 1) {
                    JSONObject s = steps.optJSONObject(i);
                    if (s == null) continue;
                    if ("skip".equals(s.optString("status", "")) && !"auth".equals(s.optString("id", ""))) {
                        if (skipped.length() > 0) skipped.append("、");
                        skipped.append(s.optString("title", ""));
                    }
                }
                result.put("title", "连接成功");
                result.put("desc", bits.toString());
                result.put("suggestion", skipped.length() > 0 ? "已跳过：" + skipped : "");
                result.put("code", JSONObject.NULL);
            }
            out.put("result", result);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String trimNumber(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.001d) return String.valueOf((long) Math.rint(v));
        return String.valueOf(v);
    }

    private static String collapseWs(String text) {
        if (text == null) return "";
        return text.replaceAll("\\s+", " ").trim();
    }

    /** 1-second 16 kHz mono 16-bit WAV (sine sweep) base64 for the audio probe. */
    private static String audioProbeWavBase64() {
        int sampleRate = 16000;
        int samples = sampleRate;
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            double t = i / (double) sampleRate;
            double freq = 440.0 + 220.0 * Math.sin(2.0 * Math.PI * 2.0 * t);
            short v = (short) Math.round(Math.sin(2.0 * Math.PI * freq * t) * 6000.0);
            pcm[i * 2] = (byte) (v & 0xff);
            pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xff);
        }
        byte[] wav = new byte[44 + pcm.length];
        writeAscii(wav, 0, "RIFF");
        writeIntLe(wav, 4, 36 + pcm.length);
        writeAscii(wav, 8, "WAVE");
        writeAscii(wav, 12, "fmt ");
        writeIntLe(wav, 16, 16);
        writeShortLe(wav, 20, 1);
        writeShortLe(wav, 22, 1);
        writeIntLe(wav, 24, sampleRate);
        writeIntLe(wav, 28, sampleRate * 2);
        writeShortLe(wav, 32, 2);
        writeShortLe(wav, 34, 16);
        writeAscii(wav, 36, "data");
        writeIntLe(wav, 40, pcm.length);
        System.arraycopy(pcm, 0, wav, 44, pcm.length);
        return android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP);
    }

    private static void writeAscii(byte[] out, int offset, String value) {
        for (int i = 0; i < value.length(); i++) out[offset + i] = (byte) value.charAt(i);
    }

    private static void writeIntLe(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >> 8);
        out[offset + 2] = (byte) (value >> 16);
        out[offset + 3] = (byte) (value >> 24);
    }

    private static void writeShortLe(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >> 8);
    }

    // ------------------------------------------------------------ streaming chat

    static void chatStream(JSONObject input, ProviderClient.CallHandle handle, EventSink sink) {
        chatStream(input, handle, sink, ProviderStore.MODE_LLM);
    }

    static void chatStream(JSONObject input, ProviderClient.CallHandle handle, EventSink sink, String mode) {
        long startedAt = System.currentTimeMillis();
        ProviderClient.CallConfig cfg = prepareConfig(input, mode);
        final int timeoutSec = cfg.timeoutSec <= 0 ? 300 : cfg.timeoutSec;
        if (cfg.protocol == null || !ProviderClient.supportedProtocol(cfg.protocol)) {
            ProviderClient.Error err = ProviderClient.error("unsupported_protocol", 0, "不支持的协议：" + cfg.protocol, false);
            emitError(sink, err, timeoutSec, 0L, cfg.protocol, cfg.baseURL);
            return;
        }
        String base = cfg.baseURL == null ? "" : cfg.baseURL.trim();
        if (base.isEmpty() || base.contains("${") || !base.matches("(?i)^https?://[^\\s]+$")) {
            ProviderClient.Error err;
            if (base.contains("${")) {
                List<String> missing = new ArrayList<>();
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\$\\{([A-Za-z0-9_]+)\\}").matcher(base);
                while (m.find()) if (!missing.contains(m.group(1))) missing.add(m.group(1));
                StringBuilder names = new StringBuilder();
                for (String n : missing) {
                    if (names.length() > 0) names.append("、");
                    names.append(n);
                }
                err = ProviderClient.error("missing_env", 0, "缺少环境变量：" + names, false);
            } else if (base.isEmpty()) {
                err = ProviderClient.error("missing_base_url", 0, "缺少 Base URL", false);
            } else {
                err = ProviderClient.error("missing_base_url", 0, "请填写以 http:// 或 https:// 开头的 Base URL", false);
            }
            emitError(sink, err, timeoutSec, 0L, cfg.protocol, cfg.baseURL);
            return;
        }
        if (cfg.modelId == null || cfg.modelId.trim().isEmpty()) {
            ProviderClient.Error err = ProviderClient.error("model_failed", 0, "缺少模型 ID", false);
            emitError(sink, err, timeoutSec, 0L, cfg.protocol, cfg.baseURL);
            return;
        }
        if (!cfg.hasKey() && !cfg.keyOptional) {
            ProviderClient.Error err = ProviderClient.error("missing_key", 0, "缺少 API Key", false);
            emitError(sink, err, timeoutSec, 0L, cfg.protocol, cfg.baseURL);
            return;
        }

        JSONObject meta = new JSONObject();
        try {
            JSONObject modelMeta = input == null ? null : input.optJSONObject("modelMeta");
            String modelName = modelMeta != null && !modelMeta.optString("name", "").isEmpty()
                ? modelMeta.optString("name", "") : cfg.modelId;
            meta.put("runtime", "bibiagent-direct");
            meta.put("package", "com.bibiagent.app");
            meta.put("protocol", cfg.protocol);
            meta.put("baseURL", cfg.baseURL == null ? "" : cfg.baseURL);
            meta.put("modelName", modelName);
            JSONObject start = new JSONObject();
            start.put("type", "start");
            start.put("meta", meta);
            sink.emit(start);
        } catch (IOException io) {
            if (handle != null) handle.cancel();
            return;
        } catch (Throwable ignored) {
        }

        JSONArray outMessages = new JSONArray();
        JSONArray source = input == null ? null : input.optJSONArray("messages");
        try {
            if (source != null && source.length() > 0) {
                for (int i = 0; i < source.length(); i += 1) {
                    JSONObject m = source.optJSONObject(i);
                    if (m == null) continue;
                    String role = "assistant".equals(m.optString("role", "")) ? "assistant" : "user";
                    outMessages.put(new JSONObject().put("role", role)
                        .put("content", m.isNull("content") ? "" : m.optString("content", "")));
                }
            } else {
                String prompt = input == null ? "ping" : input.optString("prompt", "ping");
                outMessages.put(new JSONObject().put("role", "user").put("content", prompt == null ? "ping" : prompt));
            }
        } catch (Throwable ignored) {
        }
        int maxTokens = input == null ? 2048 : input.optInt("maxTokens", 2048);
        if (maxTokens <= 0) maxTokens = 2048;

        final ProviderClient.CallHandle fHandle = handle;
        final boolean[] closed = new boolean[]{false};
        ProviderClient.DeltaListener listener = new ProviderClient.DeltaListener() {
            @Override
            public void onDelta(String channel, String text) {
                if (closed[0] || text == null || text.isEmpty()) return;
                try {
                    JSONObject ev = new JSONObject();
                    ev.put("type", "delta");
                    ev.put("channel", "reasoning".equals(channel) ? "reasoning" : "text");
                    ev.put("text", text);
                    sink.emit(ev);
                } catch (Throwable t) {
                    closed[0] = true;
                    if (fHandle != null) fHandle.cancel();
                }
            }
        };

        ProviderClient.Result result = ProviderClient.generate(withRetries(cfg, 0), outMessages, null,
            maxTokens, true, listener, handle, null);
        long durationMs = Math.max(0L, System.currentTimeMillis() - startedAt);
        if (closed[0] || result.aborted) {
            return;
        }
        try {
            if (result.ok) {
                JSONObject done = new JSONObject();
                done.put("type", "done");
                String content = result.text == null ? "" : result.text;
                String reasoning = result.reasoning == null ? "" : result.reasoning;
                JSONObject message = new JSONObject().put("role", "assistant").put("content", content)
                    .put("reasoning", reasoning);
                done.put("message", message);
                done.put("content", content);
                done.put("reasoning", reasoning);
                done.put("finish", result.finish == null || result.finish.isEmpty() ? JSONObject.NULL : result.finish);
                done.put("durationMs", result.durationMs > 0 ? result.durationMs : durationMs);
                JSONObject usage = mapUsage(result);
                done.put("usage", usage == null ? JSONObject.NULL : usage);
                done.put("meta", meta);
                sink.emit(done);
            } else {
                ProviderClient.Error err = result.error == null
                    ? ProviderClient.error("request_failed", 0, "请求失败", false) : result.error;
                emitError(sink, err, timeoutSec, result.durationMs > 0 ? result.durationMs : durationMs,
                    cfg.protocol, cfg.baseURL);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void emitError(EventSink sink, ProviderClient.Error err, int timeoutSec, long durationMs,
                                  String protocol, String baseURL) {
        try {
            JSONObject error = err == null
                ? ProviderClient.error("request_failed", 0, "请求失败", false).toJson()
                : errorJson(err, timeoutSec);
            JSONObject ev = new JSONObject();
            ev.put("type", "error");
            ev.put("error", error);
            String message = error.optString("message", "");
            int status = parseStatusFromMessage(message);
            if (status <= 0 && error.has("status") && !error.isNull("status")) status = error.optInt("status", 0);
            String code = error.optString("code", "");
            ev.put("suggestion", ProviderClient.suggest(ProviderClient.error(code, status, message, false)));
            ev.put("durationMs", durationMs);
            JSONObject meta = new JSONObject();
            meta.put("protocol", protocol == null ? "" : protocol);
            meta.put("baseURL", baseURL == null ? "" : baseURL);
            ev.put("meta", meta);
            sink.emit(ev);
        } catch (Throwable ignored) {
        }
    }
}
