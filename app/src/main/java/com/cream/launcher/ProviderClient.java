package com.cream.launcher;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Built-in multi-protocol LLM runtime backing the provider settings page and all
 * in-app LLM calls. Supports the same four wire protocols the reference page
 * falls back to: openai-chat, openai-responses, anthropic-messages, google-generative.
 */
final class ProviderClient {
    static final String STREAM_TEST_PASSAGE = "Streaming responses let a language model deliver an answer while it is still being written. Instead of waiting for the final sentence, the client receives small chunks of text as soon as each part is generated. The first chunk arrives after the time to first token, and every later chunk extends the same message in order. Because the connection stays open, a user can begin reading immediately, stop a long answer that is no longer useful, or keep the conversation moving without waiting for a full page of output. A relay or gateway should pass these chunks through without collecting them into one response, because buffering hides the incremental progress and makes fast models feel slow. Well behaved streaming endpoints also send usage counts and a finish reason at the end, which lets clients report token speed and detect answers that were cut off by a length limit. When testing a provider, a longer sample gives a steadier measurement than a very short reply. Short replies finish so quickly that connection setup and the first chunk dominate the result, while a paragraph of a few hundred tokens shows how the service behaves during sustained generation. For that reason, benchmarks often ask the model to reproduce a fixed passage and then compare the time to first text with the number of output tokens produced per second.";
    static final String STREAM_TEST_PROMPT = "Copy the following text exactly as your reply. Output only the copied text, with no introduction, explanation or extra words.\n\n" + STREAM_TEST_PASSAGE;
    static final int STREAM_TEST_MAX_TOKENS = 1024;
    static final String TINY_PNG_B64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build();

    interface DeltaListener {
        void onDelta(String channel, String text);
    }

    static final class ToolCall {
        String id = "";
        String name = "";
        String arguments = "";
        int streamIndex = -1;
    }

    static final class Error {
        String code = "request_failed";
        int status = 0;
        String message = "";
        boolean retryable = false;

        JSONObject toJson() {
            JSONObject out = new JSONObject();
            try {
                out.put("code", code == null ? "request_failed" : code);
                out.put("status", status > 0 ? status : JSONObject.NULL);
                out.put("message", message == null ? "" : message);
                out.put("retryable", retryable);
            } catch (Throwable ignored) {
            }
            return out;
        }
    }

    static final class Result {
        boolean ok;
        Error error;
        String text = "";
        String reasoning = "";
        String finish = "";
        final List<ToolCall> toolCalls = new ArrayList<>();
        JSONObject usage = new JSONObject();
        long durationMs;
        int attempts = 1;
        boolean aborted;

        long firstTextMs = -1L;
        long firstReasoningMs = -1L;
        int textChunks;
        int reasoningChunks;
        long firstTokenMs = -1L;
        long generationMs;
        long decodeMs = -1L;
        double tokensPerSecond;
        String tpsBasis = "";
        double overallTokensPerSecond;
        boolean estimated;
        long outputTokens = -1L;
        long reasoningTokens = -1L;
        long textTokens = -1L;
        int textChars;
    }

    static class CallHandle {
        volatile Call call;
        volatile boolean cancelled;

        void attach(Call call) {
            this.call = call;
            if (call != null && cancelled) {
                try {
                    call.cancel();
                } catch (Throwable ignored) {
                }
            }
        }

        void detach(Call call) {
            if (this.call == call) this.call = null;
        }

        void cancel() {
            cancelled = true;
            Call c = call;
            if (c != null) {
                try {
                    c.cancel();
                } catch (Throwable ignored) {
                }
            }
        }

        boolean isCancelled() {
            return cancelled;
        }
    }

    static final class CallConfig {
        String providerId = "custom";
        String providerName = "";
        String modelId = "";
        String modelName = "";
        String protocol = "openai-chat";
        String baseURL = "";
        String apiKey = "";
        boolean keyOptional;
        int timeoutSec = 300;
        int retries;
        JSONObject env = new JSONObject();
        JSONObject extraHeaders = new JSONObject();
        JSONArray caps = new JSONArray();
        boolean jsonMode;

        boolean hasKey() {
            return apiKey != null && !apiKey.trim().isEmpty();
        }
    }

    private ProviderClient() {
    }

    static CallConfig fromStore(ProviderStore.Config cfg) {
        CallConfig c = new CallConfig();
        if (cfg == null) return c;
        c.providerId = cfg.providerId == null || cfg.providerId.isEmpty() ? "custom" : cfg.providerId;
        c.providerName = cfg.providerName == null ? "" : cfg.providerName;
        c.modelId = cfg.modelId == null ? "" : cfg.modelId;
        c.modelName = cfg.modelName == null ? "" : cfg.modelName;
        c.protocol = cfg.protocol == null || cfg.protocol.isEmpty() ? "openai-chat" : cfg.protocol;
        c.baseURL = cfg.baseURL == null ? "" : cfg.baseURL;
        c.apiKey = cfg.apiKey == null ? "" : cfg.apiKey;
        c.keyOptional = cfg.keyOptional || cfg.authNone || cfg.local;
        c.timeoutSec = cfg.timeoutSec <= 0 ? 300 : cfg.timeoutSec;
        c.retries = cfg.retries;
        c.env = cfg.env == null ? new JSONObject() : cfg.env;
        c.extraHeaders = cfg.extraHeaders == null ? new JSONObject() : cfg.extraHeaders;
        c.caps = cfg.caps == null ? new JSONArray() : cfg.caps;
        return c;
    }

    static CallConfig fromJson(JSONObject body) {
        CallConfig c = new CallConfig();
        if (body == null) return c;
        c.providerId = body.optString("providerId", "custom");
        c.providerName = body.optString("providerName", "");
        c.modelId = body.optString("modelId", "");
        c.protocol = body.optString("protocol", "openai-chat");
        String rawBase = body.optString("baseURL", "");
        JSONObject env = body.optJSONObject("env");
        c.env = env == null ? new JSONObject() : env;
        c.baseURL = ProviderStore.substituteVars(rawBase, c.env).trim().replaceAll("/+$", "");
        Object apiKey = body.opt("apiKey");
        c.apiKey = apiKey instanceof String ? ((String) apiKey).trim() : "";
        c.keyOptional = body.optBoolean("keyOptional", false) || body.optBoolean("optionalKey", false)
            || body.optBoolean("authNone", false) || body.optBoolean("local", false)
            || body.optBoolean("noKey", false);
        if (c.apiKey.isEmpty() && (!c.keyOptional || body.optBoolean("local", false))) {
            c.apiKey = ProviderStore.keyFromEnv(c.env);
        }
        c.timeoutSec = Math.max(5, Math.min(600, body.optInt("timeoutSec", 300)));
        c.retries = Math.max(0, Math.min(5, body.optInt("retries", 0)));
        JSONObject extra = body.optJSONObject("extraHeaders");
        c.extraHeaders = extra == null ? new JSONObject() : extra;
        JSONObject meta = body.optJSONObject("modelMeta");
        if (meta != null) {
            c.modelName = meta.optString("name", "");
            JSONArray caps = meta.optJSONArray("caps");
            if (caps != null) c.caps = caps;
        }
        return c;
    }

    static boolean supportedProtocol(String protocol) {
        return "openai-chat".equals(protocol) || "openai-responses".equals(protocol)
            || "anthropic-messages".equals(protocol) || "google-generative".equals(protocol)
            || "google-interactions".equals(protocol);
    }

    /** Validates endpoint settings without touching the network. */
    static Error validate(CallConfig cfg, boolean requireKey) {
        if (cfg == null) return error("missing_base_url", 0, "缺少 Base URL", false);
        if (!supportedProtocol(cfg.protocol)) {
            return error("unsupported_protocol", 0, "不支持的协议：" + cfg.protocol, false);
        }
        String base = cfg.baseURL == null ? "" : cfg.baseURL.trim();
        if (base.contains("${")) {
            List<String> missing = new ArrayList<>();
            try {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\$\\{([A-Za-z0-9_]+)\\}").matcher(base);
                while (m.find()) {
                    if (!missing.contains(m.group(1))) missing.add(m.group(1));
                }
            } catch (Throwable ignored) {
            }
            return error("missing_env", 0, "缺少环境变量：" + join(missing, "、"), false);
        }
        if (base.isEmpty()) return error("missing_base_url", 0, "缺少 Base URL", false);
        if (!base.matches("(?i)^https?://[^\\s]+$")) {
            return error("missing_base_url", 0, "请填写以 http:// 或 https:// 开头的 Base URL", false);
        }
        if (cfg.modelId == null || cfg.modelId.trim().isEmpty()) {
            return error("model_failed", 0, "缺少模型 ID", false);
        }
        if (requireKey && !cfg.hasKey() && !cfg.keyOptional) {
            return error("missing_key", 0, "缺少 API Key", false);
        }
        return null;
    }

    static Error error(String code, int status, String message, boolean retryable) {
        Error e = new Error();
        e.code = code == null ? "request_failed" : code;
        e.status = status;
        e.message = message == null ? "" : message;
        e.retryable = retryable;
        return e;
    }

    static String suggest(Error error) {
        if (error == null) return "调用失败，请检查 Base URL、协议、API Key 与模型 ID。";
        int status = error.status;
        String code = error.code == null ? "" : error.code;
        String message = error.message == null ? "" : error.message;
        if ("unsupported_protocol".equals(code) || message.contains("不支持的协议")) return "该模型协议不受支持。";
        if ("missing_env".equals(code) || message.contains("缺少环境变量")) return "请填写 Base URL 模板所需的环境变量。";
        if ("missing_base_url".equals(code)) return "请填写有效的 Base URL。";
        if (status == 401 || status == 403 || "auth_invalid".equals(code) || "missing_key".equals(code)
            || message.matches("(?is).*(authentication|missing auth credential|invalid.{0,12}(api.?key|token)|missingcredential|401|403).*")) {
            return "API Key 无效、缺失或无权限。";
        }
        if (status == 404 || message.matches("(?is).*(not.?found|does not exist|unknown model).*")) {
            return "模型或接口不存在，请检查模型 ID 与 Base URL。";
        }
        if (status == 429 || message.matches("(?is).*(rate.?limit|quota|too many requests).*")) {
            return "请求过于频繁或额度不足。";
        }
        if (message.matches("(?is).*(cors|network|fetch failed|transport|econn|enotfound|etimedout|socket|connect|failed to connect|timeout|permission denied).*")) {
            return "无法连接目标接口，请检查 Base URL、网络、VPN/代理设置与目标地址是否可达。";
        }
        return "调用失败，请检查 Base URL、协议、API Key 与模型 ID。";
    }

    static boolean isAuthError(Error error, boolean localNoKey) {
        if (error == null || localNoKey) return false;
        if (error.status == 401 || error.status == 403) return true;
        String text = (error.message == null ? "" : error.message) + " " + (error.code == null ? "" : error.code);
        return text.matches("(?is).*(auth|credential|unauthorized|forbidden|invalid.{0,12}(api.?key|token)|missing.{0,12}(api.?key|key)).*");
    }

    // ---------------------------------------------------------------- endpoints

    static String trimBase(String base) {
        return base == null ? "" : base.trim().replaceAll("/+$", "");
    }

    static String urlFor(String base, String protocol, String modelId, boolean stream) {
        String b = trimBase(base);
        if ("openai-responses".equals(protocol)) return b + "/responses";
        if ("anthropic-messages".equals(protocol)) {
            return (b.toLowerCase(Locale.ROOT).endsWith("/v1") ? b : b + "/v1") + "/messages";
        }
        if ("google-generative".equals(protocol)) {
            return b + "/models/" + encPath(modelId) + (stream ? ":streamGenerateContent?alt=sse" : ":generateContent");
        }
        if ("google-interactions".equals(protocol)) return b + "/interactions";
        return b + "/chat/completions";
    }

    static String modelsUrlFor(String base, String protocol) {
        String b = trimBase(base);
        if ("anthropic-messages".equals(protocol)) {
            return (b.toLowerCase(Locale.ROOT).endsWith("/v1") ? b : b + "/v1") + "/models";
        }
        return b + "/models";
    }

    private static String encPath(String value) {
        try {
            return java.net.URLEncoder.encode(value == null ? "" : value, "UTF-8").replace("+", "%20");
        } catch (Throwable ignored) {
            return value == null ? "" : value;
        }
    }

    static Map<String, String> headers(CallConfig cfg, boolean stream) {
        Map<String, String> h = new LinkedHashMap<>();
        String key = cfg.apiKey == null ? "" : cfg.apiKey.trim();
        String pid = cfg.providerId == null ? "" : cfg.providerId.toLowerCase(Locale.ROOT);
        String proto = cfg.protocol == null ? "openai-chat" : cfg.protocol;
        if ("anthropic-messages".equals(proto)) {
            if (!key.isEmpty()) h.put("x-api-key", key);
            h.put("anthropic-version", "2023-06-01");
        } else if ("google-generative".equals(proto) || "google-interactions".equals(proto)) {
            if (!key.isEmpty()) h.put("x-goog-api-key", key);
        } else if (!key.isEmpty()) {
            if ("azure".equals(pid)) h.put("api-key", key);
            else if ("kong".equals(pid)) h.put("apikey", key);
            else if ("portkey".equals(pid)) {
                h.put("x-portkey-api-key", key);
                h.put("Authorization", "Bearer " + key);
            } else {
                h.put("Authorization", "Bearer " + key);
            }
        }
        if ("opencode-go".equals(pid) || "opencode".equals(pid)) {
            h.put("x-opencode-session", UUID.randomUUID().toString());
        }
        if ("cloudflare-ai-gateway".equals(pid)) {
            String gw = cfg.env == null ? "" : cfg.env.optString("CLOUDFLARE_GATEWAY_ID", "");
            if (!gw.isEmpty()) h.put("cf-aig-gateway-id", gw);
            if (!key.isEmpty()) h.put("cf-aig-authorization", "Bearer " + key);
        }
        if (cfg.extraHeaders != null) {
            JSONArray names = cfg.extraHeaders.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i += 1) {
                    String name = names.optString(i, "");
                    if (!name.matches("[A-Za-z0-9-]+")) continue;
                    Object value = cfg.extraHeaders.opt(name);
                    if (value == null || value == JSONObject.NULL) continue;
                    h.put(name, String.valueOf(value));
                }
            }
        }
        h.put("Content-Type", "application/json");
        h.put("Accept", stream || "google-interactions".equals(proto) ? "text/event-stream" : "application/json");
        return h;
    }

    // ---------------------------------------------------------------- request bodies

    static JSONObject buildBody(CallConfig cfg, JSONArray messages, JSONArray tools, int maxTokens,
                                boolean stream, double temperature) throws Exception {
        String protocol = cfg.protocol == null ? "openai-chat" : cfg.protocol;
        int limit = maxTokens > 0 ? maxTokens : 512;
        if ("openai-chat".equals(protocol)) {
            JSONObject body = new JSONObject();
            body.put("model", cfg.modelId);
            body.put("messages", openAiChatMessages(messages));
            String pid = cfg.providerId == null ? "" : cfg.providerId.toLowerCase(Locale.ROOT);
            if ("groq".equals(pid)) body.put("max_completion_tokens", limit);
            else body.put("max_tokens", limit);
            if ("minimax".equals(pid)) body.put("reasoning_split", true);
            if (stream) {
                body.put("stream", true);
                body.put("stream_options", new JSONObject().put("include_usage", true));
            }
            if (temperature > 0) body.put("temperature", temperature);
            if (cfg.jsonMode) body.put("response_format", new JSONObject().put("type", "json_object"));
            if (tools != null && tools.length() > 0) {
                body.put("tools", tools);
                body.put("tool_choice", "auto");
            }
            return body;
        }
        if ("openai-responses".equals(protocol)) {
            JSONObject body = new JSONObject();
            body.put("model", cfg.modelId);
            body.put("input", openAiResponsesInput(messages));
            body.put("max_output_tokens", limit);
            body.put("store", false);
            if (stream) body.put("stream", true);
            if (temperature > 0) body.put("temperature", temperature);
            if (tools != null && tools.length() > 0) {
                JSONArray outTools = new JSONArray();
                for (int i = 0; i < tools.length(); i += 1) {
                    JSONObject fn = toolFunction(tools.optJSONObject(i));
                    if (fn == null) continue;
                    JSONObject t = new JSONObject();
                    t.put("type", "function");
                    t.put("name", fn.optString("name", ""));
                    t.put("description", fn.optString("description", ""));
                    t.put("parameters", fn.optJSONObject("parameters") == null ? new JSONObject().put("type", "object").put("properties", new JSONObject()) : fn.optJSONObject("parameters"));
                    outTools.put(t);
                }
                if (outTools.length() > 0) {
                    body.put("tools", outTools);
                    body.put("tool_choice", "auto");
                }
            }
            return body;
        }
        if ("google-interactions".equals(protocol)) {
            JSONObject body = new JSONObject();
            body.put("model", cfg.modelId);
            body.put("stream", true);
            body.put("store", false);
            JSONArray input = new JSONArray();
            StringBuilder system = new StringBuilder();
            Map<String, String> callNames = new LinkedHashMap<>();
            for (int i = 0; i < messages.length(); i += 1) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                if ("system".equals(role) || "developer".equals(role)) {
                    String text = contentText(m.opt("content"));
                    if (!text.isEmpty()) {
                        if (system.length() > 0) system.append("\n\n");
                        system.append(text);
                    }
                    continue;
                }
                if ("assistant".equals(role)) {
                    String text = contentText(m.opt("content"));
                    if (!text.isEmpty()) {
                        JSONArray content = new JSONArray().put(new JSONObject().put("type", "text").put("text", text));
                        input.put(new JSONObject().put("type", "model_output").put("content", content));
                    }
                    JSONArray calls = m.optJSONArray("tool_calls");
                    if (calls != null) {
                        for (int j = 0; j < calls.length(); j += 1) {
                            JSONObject call = calls.optJSONObject(j);
                            if (call == null) continue;
                            JSONObject fn = call.optJSONObject("function");
                            if (fn == null) fn = call;
                            String name = fn.optString("name", "");
                            String id = call.optString("id", "");
                            if (!id.isEmpty()) callNames.put(id, name);
                            Object args = parseAny(fn.optString("arguments", "{}"));
                            JSONObject step = new JSONObject();
                            step.put("type", "function_call");
                            step.put("id", id);
                            step.put("name", name);
                            step.put("arguments", args instanceof JSONObject ? args : new JSONObject());
                            step.put("signature", "skip_thought_signature_validator");
                            input.put(step);
                        }
                    }
                    continue;
                }
                if ("tool".equals(role)) {
                    String callId = m.optString("tool_call_id", "");
                    String name = callNames.containsKey(callId) ? callNames.get(callId) : m.optString("name", "tool");
                    String raw = contentText(m.opt("content"));
                    Object parsed = parseAny(raw);
                    JSONObject step = new JSONObject();
                    step.put("type", "function_result");
                    step.put("call_id", callId);
                    step.put("name", name);
                    step.put("result", parsed instanceof JSONObject ? parsed : raw);
                    input.put(step);
                    continue;
                }
                JSONArray content = new JSONArray();
                Object rawContent = m.opt("content");
                if (rawContent instanceof JSONArray) {
                    JSONArray parts = (JSONArray) rawContent;
                    for (int j = 0; j < parts.length(); j += 1) {
                        JSONObject part = parts.optJSONObject(j);
                        if (part == null) continue;
                        String type = part.optString("type", "");
                        if ("text".equals(type) || "input_text".equals(type) || part.has("text")) {
                            String text = part.optString("text", "");
                            if (!text.isEmpty()) content.put(new JSONObject().put("type", "text").put("text", text));
                        } else if ("image_url".equals(type)) {
                            JSONObject media = interactionsMedia(part);
                            if (media != null) content.put(media);
                        }
                    }
                } else {
                    String text = contentText(rawContent);
                    if (!text.isEmpty()) content.put(new JSONObject().put("type", "text").put("text", text));
                }
                if (content.length() > 0) {
                    input.put(new JSONObject().put("type", "user_input").put("content", content));
                }
            }
            if (input.length() > 0) body.put("input", input);
            if (system.length() > 0) body.put("system_instruction", system.toString());
            JSONObject gen = new JSONObject();
            gen.put("max_output_tokens", limit);
            if (temperature > 0) gen.put("temperature", temperature);
            if (tools != null && tools.length() > 0) {
                JSONArray outTools = new JSONArray();
                for (int i = 0; i < tools.length(); i += 1) {
                    JSONObject fn = toolFunction(tools.optJSONObject(i));
                    if (fn == null) continue;
                    JSONObject t = new JSONObject();
                    t.put("type", "function");
                    t.put("name", fn.optString("name", ""));
                    t.put("description", fn.optString("description", ""));
                    t.put("parameters", fn.optJSONObject("parameters") == null
                        ? new JSONObject().put("type", "object").put("properties", new JSONObject())
                        : fn.optJSONObject("parameters"));
                    outTools.put(t);
                }
                if (outTools.length() > 0) {
                    body.put("tools", outTools);
                    gen.put("tool_choice", "auto");
                }
            }
            body.put("generation_config", gen);
            return body;
        }
        if ("anthropic-messages".equals(protocol)) {
            JSONObject body = new JSONObject();
            body.put("model", cfg.modelId);
            body.put("max_tokens", limit);
            JSONArray converted = new JSONArray();
            StringBuilder system = new StringBuilder();
            for (int i = 0; i < messages.length(); i += 1) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                if ("system".equals(role) || "developer".equals(role)) {
                    String text = contentText(m.opt("content"));
                    if (!text.isEmpty()) {
                        if (system.length() > 0) system.append("\n\n");
                        system.append(text);
                    }
                    continue;
                }
                JSONArray blocks = new JSONArray();
                if ("assistant".equals(role)) {
                    String text = contentText(m.opt("content"));
                    if (!text.isEmpty()) blocks.put(new JSONObject().put("type", "text").put("text", text));
                    JSONArray calls = m.optJSONArray("tool_calls");
                    if (calls != null) {
                        for (int j = 0; j < calls.length(); j += 1) {
                            JSONObject call = calls.optJSONObject(j);
                            if (call == null) continue;
                            JSONObject fn = call.optJSONObject("function");
                            if (fn == null) fn = call;
                            JSONObject use = new JSONObject();
                            use.put("type", "tool_use");
                            use.put("id", call.optString("id", "call_" + j));
                            use.put("name", fn.optString("name", ""));
                            use.put("input", parseObject(fn.optString("arguments", "{}")));
                            blocks.put(use);
                        }
                    }
                    if (blocks.length() == 0) continue;
                    appendAnthropicMessage(converted, "assistant", blocks);
                } else if ("tool".equals(role)) {
                    JSONObject result = new JSONObject();
                    result.put("type", "tool_result");
                    result.put("tool_use_id", m.optString("tool_call_id", ""));
                    result.put("content", contentText(m.opt("content")));
                    blocks.put(result);
                    appendAnthropicMessage(converted, "user", blocks);
                } else {
                    Object content = m.opt("content");
                    if (content instanceof JSONArray) {
                        JSONArray parts = (JSONArray) content;
                        for (int j = 0; j < parts.length(); j += 1) {
                            JSONObject part = parts.optJSONObject(j);
                            if (part == null) {
                                String s = parts.optString(j, "");
                                if (!s.isEmpty()) blocks.put(new JSONObject().put("type", "text").put("text", s));
                                continue;
                            }
                            String type = part.optString("type", "");
                            if ("text".equals(type) || "input_text".equals(type) || part.has("text")) {
                                String text = part.optString("text", "");
                                if (!text.isEmpty()) blocks.put(new JSONObject().put("type", "text").put("text", text));
                            } else if ("image_url".equals(type)) {
                                JSONObject block = anthropicImageBlock(part);
                                if (block != null) blocks.put(block);
                            }
                        }
                    } else {
                        String text = contentText(content);
                        if (text.isEmpty()) continue;
                        blocks.put(new JSONObject().put("type", "text").put("text", text));
                    }
                    appendAnthropicMessage(converted, "user", blocks);
                }
            }
            body.put("messages", converted);
            if (system.length() > 0) body.put("system", system.toString());
            if (stream) body.put("stream", true);
            if (temperature > 0) body.put("temperature", temperature);
            if (tools != null && tools.length() > 0) {
                JSONArray outTools = new JSONArray();
                for (int i = 0; i < tools.length(); i += 1) {
                    JSONObject fn = toolFunction(tools.optJSONObject(i));
                    if (fn == null) continue;
                    JSONObject t = new JSONObject();
                    t.put("name", fn.optString("name", ""));
                    t.put("description", fn.optString("description", ""));
                    t.put("input_schema", fn.optJSONObject("parameters") == null ? new JSONObject().put("type", "object").put("properties", new JSONObject()) : fn.optJSONObject("parameters"));
                    outTools.put(t);
                }
                if (outTools.length() > 0) {
                    body.put("tools", outTools);
                    body.put("tool_choice", new JSONObject().put("type", "auto"));
                }
            }
            return body;
        }
        if ("google-generative".equals(protocol)) {
            JSONObject body = new JSONObject();
            JSONArray contents = new JSONArray();
            JSONArray systemParts = new JSONArray();
            Map<String, String> callNames = new LinkedHashMap<>();
            for (int i = 0; i < messages.length(); i += 1) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                if ("system".equals(role) || "developer".equals(role)) {
                    String text = contentText(m.opt("content"));
                    if (!text.isEmpty()) systemParts.put(new JSONObject().put("text", text));
                    continue;
                }
                JSONArray parts = new JSONArray();
                if ("assistant".equals(role)) {
                    String text = contentText(m.opt("content"));
                    if (!text.isEmpty()) parts.put(new JSONObject().put("text", text));
                    JSONArray calls = m.optJSONArray("tool_calls");
                    if (calls != null) {
                        for (int j = 0; j < calls.length(); j += 1) {
                            JSONObject call = calls.optJSONObject(j);
                            if (call == null) continue;
                            JSONObject fn = call.optJSONObject("function");
                            if (fn == null) fn = call;
                            String name = fn.optString("name", "");
                            String id = call.optString("id", "");
                            if (!id.isEmpty()) callNames.put(id, name);
                            JSONObject fc = new JSONObject();
                            fc.put("name", name);
                            fc.put("args", parseObject(fn.optString("arguments", "{}")));
                            parts.put(new JSONObject().put("functionCall", fc));
                        }
                    }
                    if (parts.length() > 0) contents.put(new JSONObject().put("role", "model").put("parts", parts));
                } else if ("tool".equals(role)) {
                    String callId = m.optString("tool_call_id", "");
                    String name = callNames.containsKey(callId) ? callNames.get(callId) : m.optString("name", "tool");
                    String raw = contentText(m.opt("content"));
                    Object parsed = parseAny(raw);
                    Object response = parsed instanceof JSONObject ? parsed : new JSONObject().put("result", raw);
                    JSONObject fr = new JSONObject();
                    fr.put("name", name);
                    fr.put("response", response);
                    parts.put(new JSONObject().put("functionResponse", fr));
                    contents.put(new JSONObject().put("role", "user").put("parts", parts));
                } else {
                    Object content = m.opt("content");
                    if (content instanceof JSONArray) {
                        JSONArray rawParts = (JSONArray) content;
                        for (int j = 0; j < rawParts.length(); j += 1) {
                            JSONObject part = rawParts.optJSONObject(j);
                            if (part == null) continue;
                            String type = part.optString("type", "");
                            if ("text".equals(type) || "input_text".equals(type) || part.has("text")) {
                                String text = part.optString("text", "");
                                if (!text.isEmpty()) parts.put(new JSONObject().put("text", text));
                            } else if ("image_url".equals(type)) {
                                JSONObject inline = geminiInlineData(part);
                                if (inline != null) parts.put(inline);
                            }
                        }
                    } else {
                        String text = contentText(content);
                        if (!text.isEmpty()) parts.put(new JSONObject().put("text", text));
                    }
                    if (parts.length() > 0) contents.put(new JSONObject().put("role", "user").put("parts", parts));
                }
            }
            body.put("contents", contents);
            if (systemParts.length() > 0) {
                body.put("systemInstruction", new JSONObject().put("parts", systemParts));
            }
            JSONObject gen = new JSONObject();
            gen.put("maxOutputTokens", limit);
            if (temperature > 0) gen.put("temperature", temperature);
            body.put("generationConfig", gen);
            if (tools != null && tools.length() > 0) {
                JSONArray decls = new JSONArray();
                for (int i = 0; i < tools.length(); i += 1) {
                    JSONObject fn = toolFunction(tools.optJSONObject(i));
                    if (fn == null) continue;
                    JSONObject d = new JSONObject();
                    d.put("name", fn.optString("name", ""));
                    d.put("description", fn.optString("description", ""));
                    d.put("parametersJsonSchema", fn.optJSONObject("parameters") == null ? new JSONObject().put("type", "object").put("properties", new JSONObject()) : fn.optJSONObject("parameters"));
                    decls.put(d);
                }
                if (decls.length() > 0) {
                    body.put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", decls)));
                }
            }
            return body;
        }
        throw new IOException("不支持的协议：" + protocol);
    }

    private static JSONObject interactionsMedia(JSONObject part) {
        JSONObject img = part == null ? null : part.optJSONObject("image_url");
        String url = img == null ? (part == null ? "" : part.optString("image_url", "")) : img.optString("url", "");
        if (url == null || url.isEmpty()) return null;
        try {
            if (url.startsWith("data:")) {
                int comma = url.indexOf(',');
                if (comma < 0) return null;
                String meta = url.substring(5, comma);
                String mime = meta.split(";")[0];
                String data = url.substring(comma + 1);
                return new JSONObject().put("type", "image").put("data", data)
                    .put("mime_type", mime.isEmpty() ? "image/png" : mime);
            }
            String mime = "image/jpeg";
            String lower = url.toLowerCase(Locale.ROOT);
            if (lower.contains(".png")) mime = "image/png";
            else if (lower.contains(".webp")) mime = "image/webp";
            else if (lower.contains(".gif")) mime = "image/gif";
            return new JSONObject().put("type", "image").put("uri", url).put("mime_type", mime);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void appendAnthropicMessage(JSONArray messages, String role, JSONArray blocks) throws Exception {
        if (blocks.length() == 0) return;
        if (messages.length() > 0) {
            JSONObject last = messages.optJSONObject(messages.length() - 1);
            if (last != null && role.equals(last.optString("role", ""))) {
                JSONArray content = last.optJSONArray("content");
                if (content == null) {
                    content = new JSONArray();
                    String old = last.optString("content", "");
                    if (!old.isEmpty()) content.put(new JSONObject().put("type", "text").put("text", old));
                    last.put("content", content);
                }
                for (int i = 0; i < blocks.length(); i += 1) content.put(blocks.opt(i));
                return;
            }
        }
        messages.put(new JSONObject().put("role", role).put("content", blocks));
    }

    private static JSONObject toolFunction(JSONObject tool) {
        if (tool == null) return null;
        JSONObject fn = tool.optJSONObject("function");
        return fn == null ? tool : fn;
    }

    private static JSONArray openAiChatMessages(JSONArray messages) throws Exception {
        JSONArray out = new JSONArray();
        for (int i = 0; i < messages.length(); i += 1) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            JSONObject copy = new JSONObject();
            String role = m.optString("role", "user");
            copy.put("role", role);
            Object content = m.opt("content");
            copy.put("content", content == null || content == JSONObject.NULL ? "" : content);
            if ("assistant".equals(role) && m.has("tool_calls")) copy.put("tool_calls", m.optJSONArray("tool_calls"));
            if ("tool".equals(role)) {
                copy.put("tool_call_id", m.optString("tool_call_id", ""));
            }
            out.put(copy);
        }
        return out;
    }

    private static JSONArray openAiResponsesInput(JSONArray messages) throws Exception {
        JSONArray input = new JSONArray();
        for (int i = 0; i < messages.length(); i += 1) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "user");
            if ("tool".equals(role)) {
                input.put(new JSONObject()
                    .put("type", "function_call_output")
                    .put("call_id", m.optString("tool_call_id", ""))
                    .put("output", contentText(m.opt("content"))));
                continue;
            }
            if ("assistant".equals(role)) {
                String text = contentText(m.opt("content"));
                if (!text.isEmpty()) {
                    input.put(new JSONObject().put("role", "assistant").put("content", text));
                }
                JSONArray calls = m.optJSONArray("tool_calls");
                if (calls != null) {
                    for (int j = 0; j < calls.length(); j += 1) {
                        JSONObject call = calls.optJSONObject(j);
                        if (call == null) continue;
                        JSONObject fn = call.optJSONObject("function");
                        if (fn == null) fn = call;
                        input.put(new JSONObject()
                            .put("type", "function_call")
                            .put("call_id", call.optString("id", ""))
                            .put("name", fn.optString("name", ""))
                            .put("arguments", fn.optString("arguments", "{}")));
                    }
                }
                continue;
            }
            String outRole = ("system".equals(role) || "developer".equals(role)) ? "developer" : "user";
            Object content = m.opt("content");
            if (content instanceof JSONArray) {
                JSONArray parts = new JSONArray();
                JSONArray raw = (JSONArray) content;
                for (int j = 0; j < raw.length(); j += 1) {
                    JSONObject part = raw.optJSONObject(j);
                    if (part == null) continue;
                    String type = part.optString("type", "");
                    if ("text".equals(type) || "input_text".equals(type) || part.has("text")) {
                        parts.put(new JSONObject().put("type", "input_text").put("text", part.optString("text", "")));
                    } else if ("image_url".equals(type)) {
                        JSONObject img = part.optJSONObject("image_url");
                        String url = img == null ? part.optString("image_url", "") : img.optString("url", "");
                        if (!url.isEmpty()) parts.put(new JSONObject().put("type", "input_image").put("image_url", url));
                    }
                }
                input.put(new JSONObject().put("role", outRole).put("content", parts));
            } else {
                input.put(new JSONObject().put("role", outRole).put("content", contentText(content)));
            }
        }
        return input;
    }

    private static JSONObject anthropicImageBlock(JSONObject part) {
        JSONObject img = part == null ? null : part.optJSONObject("image_url");
        String url = img == null ? (part == null ? "" : part.optString("image_url", "")) : img.optString("url", "");
        String prefix = "data:";
        int comma = url.indexOf(',');
        if (!url.startsWith(prefix) || comma < 0) return null;
        String meta = url.substring(prefix.length(), comma);
        String mime = meta.split(";")[0];
        String data = url.substring(comma + 1);
        JSONObject source = new JSONObject();
        try {
            source.put("type", "base64");
            source.put("media_type", mime.isEmpty() ? "image/png" : mime);
            source.put("data", data);
            return new JSONObject().put("type", "image").put("source", source);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONObject geminiInlineData(JSONObject part) {
        JSONObject img = part == null ? null : part.optJSONObject("image_url");
        String url = img == null ? (part == null ? "" : part.optString("image_url", "")) : img.optString("url", "");
        int comma = url.indexOf(',');
        if (!url.startsWith("data:") || comma < 0) return null;
        String meta = url.substring(5, comma);
        String mime = meta.split(";")[0];
        String data = url.substring(comma + 1);
        try {
            JSONObject inline = new JSONObject();
            inline.put("mimeType", mime.isEmpty() ? "image/png" : mime);
            inline.put("data", data);
            return new JSONObject().put("inlineData", inline);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String contentText(Object content) {
        if (content == null || content == JSONObject.NULL) return "";
        if (content instanceof String) return (String) content;
        if (content instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray arr = (JSONArray) content;
            for (int i = 0; i < arr.length(); i += 1) {
                Object item = arr.opt(i);
                if (item instanceof String) {
                    sb.append((String) item);
                } else if (item instanceof JSONObject) {
                    JSONObject obj = (JSONObject) item;
                    String type = obj.optString("type", "");
                    if ("image_url".equals(type) || "image".equals(type) || "input_image".equals(type)) continue;
                    String text = obj.optString("text", "");
                    if (text.isEmpty() && obj.has("content")) text = contentText(obj.opt("content"));
                    sb.append(text);
                }
            }
            return sb.toString();
        }
        if (content instanceof JSONObject) {
            JSONObject obj = (JSONObject) content;
            String text = obj.optString("text", "");
            if (!text.isEmpty()) return text;
            return contentText(obj.opt("content"));
        }
        return String.valueOf(content);
    }

    private static JSONObject parseObject(String text) {
        try {
            JSONObject parsed = new JSONObject(text == null || text.trim().isEmpty() ? "{}" : text.trim());
            return parsed;
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static Object parseAny(String text) {
        if (text == null) return new JSONObject();
        String t = text.trim();
        try {
            if (t.startsWith("{")) return new JSONObject(t);
            if (t.startsWith("[")) return new JSONArray(t);
        } catch (Throwable ignored) {
        }
        return t;
    }

    // ---------------------------------------------------------------- generate

    static Result generate(CallConfig cfg, JSONArray messages, JSONArray tools, int maxTokens,
                           boolean stream, DeltaListener listener, CallHandle handle, AtomicBooleanFlag cancelFlag) {
        return generate(cfg, messages, tools, maxTokens, stream, listener, handle, cancelFlag, 0d);
    }

    static Result generate(CallConfig cfg, JSONArray messages, JSONArray tools, int maxTokens,
                           boolean stream, DeltaListener listener, CallHandle handle, AtomicBooleanFlag cancelFlag,
                           double temperature) {
        int attempts = 1 + Math.max(0, Math.min(5, cfg.retries));
        Result last = null;
        for (int attempt = 1; attempt <= attempts; attempt += 1) {
            if (isCancelled(handle, cancelFlag)) {
                Result cancelled = new Result();
                cancelled.aborted = true;
                cancelled.error = error("cancelled", 0, "已取消", false);
                cancelled.attempts = attempt - 1;
                return cancelled;
            }
            Result result = generateOnce(cfg, messages, tools, maxTokens, stream, listener, handle, cancelFlag, temperature);
            result.attempts = attempt;
            last = result;
            if (result.ok || result.aborted || result.error == null || !result.error.retryable || attempt >= attempts) {
                return result;
            }
            try {
                Thread.sleep(250L * attempt);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                Result cancelled = new Result();
                cancelled.aborted = true;
                cancelled.error = error("cancelled", 0, "已取消", false);
                cancelled.attempts = attempt;
                return cancelled;
            }
        }
        return last;
    }

    /** Small flag interface so callers can pass an existing cancellation flag without extra coupling. */
    interface AtomicBooleanFlag {
        boolean get();
    }

    private static boolean isCancelled(CallHandle handle, AtomicBooleanFlag cancelFlag) {
        return (handle != null && handle.isCancelled()) || (cancelFlag != null && cancelFlag.get());
    }

    private static Result generateOnce(CallConfig cfg, JSONArray messages, JSONArray tools, int maxTokens,
                                       boolean stream, DeltaListener listener, CallHandle handle, AtomicBooleanFlag cancelFlag,
                                       double temperature) {
        long started = System.currentTimeMillis();
        Result result = new Result();
        Error invalid = validate(cfg, true);
        if (invalid != null) {
            result.error = invalid;
            result.durationMs = 0;
            return result;
        }
        try {
            JSONObject body = buildBody(cfg, messages, tools, maxTokens, stream, temperature);
            String url = urlFor(cfg.baseURL, cfg.protocol, cfg.modelId, stream);
            Request.Builder rb = new Request.Builder().url(url);
            for (Map.Entry<String, String> e : headers(cfg, stream).entrySet()) {
                rb.header(e.getKey(), e.getValue());
            }
            rb.post(RequestBody.create(body.toString(), JSON));
            Call call = HTTP.newBuilder()
                .callTimeout(Math.max(5, cfg.timeoutSec), TimeUnit.SECONDS)
                .readTimeout(Math.max(5, cfg.timeoutSec), TimeUnit.SECONDS)
                .build()
                .newCall(rb.build());
            if (handle != null) handle.attach(call);
            if (isCancelled(handle, cancelFlag)) {
                call.cancel();
                result.aborted = true;
                result.error = error("cancelled", 0, "已取消", false);
                return result;
            }
            try (Response response = call.execute()) {
                int status = response.code();
                ResponseBody rbBody = response.body();
                if (!response.isSuccessful()) {
                    String raw = rbBody == null ? "" : rbBody.string();
                    result.error = httpError(status, raw);
                    result.durationMs = System.currentTimeMillis() - started;
                    return result;
                }
                if (rbBody == null) {
                    result.error = error("invalid_response", status, "模型 API 无响应体", false);
                    result.durationMs = System.currentTimeMillis() - started;
                    return result;
                }
                String contentType = response.header("Content-Type", "");
                boolean eventStream = contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream");
                boolean interactions = "google-interactions".equals(cfg.protocol);
                if (eventStream) {
                    readStream(cfg.protocol, rbBody, listener, result, started);
                } else if (stream || interactions) {
                    String raw = rbBody.string();
                    if (raw.trim().startsWith("data:") || raw.contains("\ndata:")) {
                        parseSseText(cfg.protocol, raw, listener, result, started);
                    } else {
                        parseNonStream(cfg.protocol, new JSONObject(raw), result);
                    }
                } else {
                    String raw = rbBody.string();
                    parseNonStream(cfg.protocol, new JSONObject(raw), result);
                }
                result.durationMs = System.currentTimeMillis() - started;
                if (stream) finalizeStreamMetrics(result);
                if (result.error != null) {
                    result.ok = false;
                } else if (result.text.trim().isEmpty() && result.toolCalls.isEmpty()
                    && result.reasoning.trim().isEmpty()) {
                    result.ok = false;
                    result.error = error("empty_response", 0, "模型返回了空内容（finish=" + result.finish
                        + "，reasoning " + result.reasoning.length() + " 字符）", false);
                } else {
                    result.ok = true;
                }
                return result;
            } catch (IOException io) {
                if (isCancelled(handle, cancelFlag)) {
                    result.aborted = true;
                    result.error = error("cancelled", 0, "已取消", false);
                } else {
                    result.error = error("request_failed", 0, "请求模型 API 失败：" + io.getMessage(), true);
                }
                result.durationMs = System.currentTimeMillis() - started;
                return result;
            } finally {
                if (handle != null) handle.detach(call);
            }
        } catch (Throwable error) {
            result.error = error("request_failed", 0, error.getMessage() == null ? error.toString() : error.getMessage(), false);
            result.durationMs = System.currentTimeMillis() - started;
            return result;
        }
    }

    private static Error httpError(int status, String raw) {
        Error e = error("http_" + status, status, "", status == 429 || status >= 500);
        String message = "";
        String code = "http_" + status;
        try {
            JSONObject json = new JSONObject(raw == null ? "{}" : raw);
            Object err = json.opt("error");
            if (err instanceof JSONObject) {
                JSONObject obj = (JSONObject) err;
                message = obj.optString("message", obj.optString("msg", obj.optString("code", "")));
                String c = obj.optString("code", "");
                if (!c.isEmpty()) code = c;
            } else if (err instanceof String) {
                message = (String) err;
            } else if (json.has("message")) {
                message = json.optString("message", "");
            }
        } catch (Throwable ignored) {
            String t = raw == null ? "" : raw.trim();
            if (!t.isEmpty()) message = t.length() > 180 ? t.substring(0, 180) : t;
        }
        if (message.isEmpty()) message = "HTTP " + status;
        else message = message + "（HTTP " + status + "）";
        e.code = code;
        e.message = message;
        return e;
    }

    // ---------------------------------------------------------------- parsing

    private static void readStream(String protocol, ResponseBody body, DeltaListener listener,
                                   Result result, long started) throws Exception {
        BufferedSource source = body.source();
        String line;
        while ((line = source.readUtf8Line()) != null) {
            String t = line.trim();
            if (!t.startsWith("data:")) continue;
            String data = t.substring(5).trim();
            if (data.isEmpty() || "[DONE]".equals(data)) continue;
            JSONObject ev;
            try {
                ev = new JSONObject(data);
            } catch (Throwable ignored) {
                continue;
            }
            applyStreamEvent(protocol, ev, listener, result, started);
        }
    }

    private static void parseSseText(String protocol, String text, DeltaListener listener,
                                     Result result, long started) {
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("data:")) continue;
            String data = t.substring(5).trim();
            if (data.isEmpty() || "[DONE]".equals(data)) continue;
            try {
                applyStreamEvent(protocol, new JSONObject(data), listener, result, started);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void pushText(Result result, DeltaListener listener, String delta, long started) {
        if (delta == null || delta.isEmpty()) return;
        if (result.firstTextMs < 0) result.firstTextMs = System.currentTimeMillis() - started;
        result.textChunks += 1;
        result.text += delta;
        if (listener != null) listener.onDelta("text", delta);
    }

    private static void pushReasoning(Result result, DeltaListener listener, String delta, long started) {
        if (delta == null || delta.isEmpty()) return;
        if (result.firstReasoningMs < 0) result.firstReasoningMs = System.currentTimeMillis() - started;
        result.reasoningChunks += 1;
        result.reasoning += delta;
        if (listener != null) listener.onDelta("reasoning", delta);
    }

    private static void applyStreamEvent(String protocol, JSONObject ev, DeltaListener listener,
                                         Result result, long started) {
        if ("openai-chat".equals(protocol)) {
            if (ev.has("error") && !ev.isNull("error")) {
                result.error = streamError(ev);
                return;
            }
            if (ev.optJSONObject("usage") != null) mergeUsage(result, "openai-chat", ev.optJSONObject("usage"));
            JSONArray choices = ev.optJSONArray("choices");
            if (choices != null && choices.length() > 0) {
                JSONObject choice = choices.optJSONObject(0);
                if (choice != null) {
                    JSONObject delta = choice.optJSONObject("delta");
                    if (delta == null) delta = choice.optJSONObject("message");
                    if (delta != null) {
                        String reasoning = stringValue(delta, "reasoning_content");
                        if (reasoning.isEmpty()) reasoning = stringValue(delta, "reasoning");
                        pushReasoning(result, listener, reasoning, started);
                        pushText(result, listener, contentText(delta.opt("content")), started);
                        mergeToolCalls(result, delta.optJSONArray("tool_calls"));
                    }
                    String fr = choice.optString("finish_reason", "");
                    if (!fr.isEmpty() && !"null".equals(fr)) result.finish = fr;
                }
            }
            return;
        }
        if ("openai-responses".equals(protocol)) {
            String type = ev.optString("type", "");
            if ("response.output_text.delta".equals(type)) {
                pushText(result, listener, ev.optString("delta", ""), started);
            } else if ("response.reasoning_summary_text.delta".equals(type) || "response.reasoning_text.delta".equals(type)) {
                pushReasoning(result, listener, ev.optString("delta", ""), started);
            } else if ("response.output_item.added".equals(type)) {
                JSONObject item = ev.optJSONObject("item");
                if (item != null && "function_call".equals(item.optString("type", ""))) {
                    ToolCall call = new ToolCall();
                    call.id = item.optString("call_id", item.optString("id", "call_" + result.toolCalls.size()));
                    call.name = item.optString("name", "");
                    call.arguments = item.optString("arguments", "");
                    result.toolCalls.add(call);
                }
            } else if ("response.function_call_arguments.delta".equals(type)) {
                String itemId = ev.optString("item_id", ev.optString("call_id", ""));
                ToolCall call = findToolCall(result, itemId, ev.optInt("output_index", -1));
                if (call != null) call.arguments += ev.optString("delta", "");
            } else if ("response.function_call_arguments.done".equals(type)) {
                String itemId = ev.optString("item_id", ev.optString("call_id", ""));
                ToolCall call = findToolCall(result, itemId, ev.optInt("output_index", -1));
                if (call != null && ev.has("arguments")) call.arguments = ev.optString("arguments", call.arguments);
            } else if ("response.output_item.done".equals(type)) {
                JSONObject item = ev.optJSONObject("item");
                if (item != null && "function_call".equals(item.optString("type", ""))) {
                    ToolCall call = findToolCall(result, item.optString("call_id", item.optString("id", "")), -1);
                    if (call == null) {
                        call = new ToolCall();
                        result.toolCalls.add(call);
                    }
                    call.id = item.optString("call_id", item.optString("id", call.id));
                    call.name = item.optString("name", call.name);
                    call.arguments = item.optString("arguments", call.arguments);
                }
            } else if ("response.completed".equals(type)) {
                JSONObject resp = ev.optJSONObject("response");
                if (resp != null) {
                    mergeUsage(result, "openai-responses", resp.optJSONObject("usage"));
                    if (!resp.optString("status", "").isEmpty()) result.finish = resp.optString("status", "");
                    if (result.text.isEmpty()) {
                        ParseHolder ph = new ParseHolder();
                        parseResponsesOutput(resp, ph);
                        if (!ph.text.isEmpty()) result.text = ph.text;
                        if (!ph.reasoning.isEmpty()) result.reasoning = ph.reasoning;
                        if (result.toolCalls.isEmpty()) result.toolCalls.addAll(ph.toolCalls);
                    }
                }
            } else if ("response.failed".equals(type) || "error".equals(type)) {
                JSONObject resp = ev.optJSONObject("response");
                JSONObject err = resp == null ? ev.optJSONObject("error") : resp.optJSONObject("error");
                String msg = err == null ? ev.optString("message", "Responses 流返回错误") : err.optString("message", "Responses 流返回错误");
                result.error = error("stream_error", 0, msg, false);
            }
            return;
        }
        if ("google-interactions".equals(protocol)) {
            String eventType = ev.optString("event_type", "");
            if ("step.start".equals(eventType)) {
                int index = ev.optInt("index", 0);
                JSONObject step = ev.optJSONObject("step");
                if (step != null) {
                    String type = step.optString("type", "");
                    if ("thought".equals(type)) {
                        JSONArray summary = step.optJSONArray("summary");
                        if (summary != null) {
                            for (int i = 0; i < summary.length(); i += 1) {
                                JSONObject part = summary.optJSONObject(i);
                                if (part != null) pushReasoning(result, listener, part.optString("text", ""), started);
                            }
                        }
                    } else if ("model_output".equals(type)) {
                        JSONArray content = step.optJSONArray("content");
                        if (content != null) {
                            for (int i = 0; i < content.length(); i += 1) {
                                JSONObject part = content.optJSONObject(i);
                                if (part != null && "text".equals(part.optString("type", "text"))) {
                                    pushText(result, listener, part.optString("text", ""), started);
                                }
                            }
                        }
                    } else if ("function_call".equals(type)) {
                        ToolCall call = new ToolCall();
                        String id = step.optString("id", "");
                        call.id = id.isEmpty() ? "call_" + index : id;
                        call.name = step.optString("name", "");
                        Object args = step.opt("arguments");
                        call.arguments = args instanceof JSONObject && ((JSONObject) args).length() > 0
                            ? args.toString() : "";
                        call.streamIndex = index;
                        result.toolCalls.add(call);
                    }
                }
            } else if ("step.delta".equals(eventType)) {
                int index = ev.optInt("index", 0);
                JSONObject delta = ev.optJSONObject("delta");
                if (delta != null) {
                    String dt = delta.optString("type", "");
                    if ("text".equals(dt)) {
                        pushText(result, listener, delta.optString("text", ""), started);
                    } else if ("thought_summary".equals(dt)) {
                        JSONObject content = delta.optJSONObject("content");
                        String text = content == null ? delta.optString("text", "") : content.optString("text", "");
                        pushReasoning(result, listener, text, started);
                    } else if ("arguments_delta".equals(dt)) {
                        ToolCall call = null;
                        for (ToolCall row : result.toolCalls) {
                            if (row.streamIndex == index) {
                                call = row;
                                break;
                            }
                        }
                        if (call != null) call.arguments += delta.optString("arguments", "");
                    }
                }
            } else if ("interaction.status_update".equals(eventType)) {
                mergeUsage(result, protocol, ev.optJSONObject("usage"));
            } else if ("interaction.completed".equals(eventType)) {
                JSONObject interaction = ev.optJSONObject("interaction");
                if (interaction != null) {
                    mergeUsage(result, protocol, interaction.optJSONObject("usage"));
                    String status = interaction.optString("status", "");
                    if ("failed".equals(status) || "cancelled".equals(status)) {
                        String msg = "Google Interactions " + status;
                        JSONArray errors = interaction.optJSONArray("errors");
                        if (errors != null && errors.length() > 0) {
                            JSONObject first = errors.optJSONObject(0);
                            if (first != null && !first.optString("message", "").isEmpty()) {
                                msg = first.optString("message", msg);
                            }
                        }
                        result.error = error("stream_error", 0, msg, false);
                    } else if ("requires_action".equals(status) || !result.toolCalls.isEmpty()) {
                        result.finish = "tool_calls";
                    } else if ("incomplete".equals(status)) {
                        result.finish = "length";
                    } else {
                        result.finish = "stop";
                    }
                }
            } else if ("error".equals(eventType)) {
                Object err = ev.opt("error");
                String msg = "Google Interactions stream error";
                if (err instanceof JSONObject) {
                    JSONObject obj = (JSONObject) err;
                    String m = obj.optString("message", "");
                    if (!m.isEmpty()) msg = m;
                    else msg = obj.optString("error_type", obj.optString("code", msg));
                } else if (err instanceof String) {
                    msg = (String) err;
                }
                result.error = error("stream_error", 0, msg, false);
            }
            return;
        }
        if ("anthropic-messages".equals(protocol)) {
            String type = ev.optString("type", "");
            if ("message_start".equals(type)) {
                JSONObject msg = ev.optJSONObject("message");
                if (msg != null) mergeUsage(result, "anthropic-messages", msg.optJSONObject("usage"));
            } else if ("content_block_start".equals(type)) {
                JSONObject block = ev.optJSONObject("content_block");
                int index = ev.optInt("index", 0);
                if (block != null && "tool_use".equals(block.optString("type", ""))) {
                    ToolCall call = new ToolCall();
                    call.id = block.optString("id", "call_" + index);
                    call.name = block.optString("name", "");
                    call.arguments = "";
                    call.streamIndex = index;
                    result.toolCalls.add(call);
                }
            } else if ("content_block_delta".equals(type)) {
                JSONObject delta = ev.optJSONObject("delta");
                if (delta != null) {
                    String dt = delta.optString("type", "");
                    if ("text_delta".equals(dt)) pushText(result, listener, delta.optString("text", ""), started);
                    else if ("thinking_delta".equals(dt)) pushReasoning(result, listener, delta.optString("thinking", delta.optString("text", "")), started);
                    else if ("input_json_delta".equals(dt)) {
                        int index = ev.optInt("index", 0);
                        ToolCall call = null;
                        for (ToolCall row : result.toolCalls) {
                            if (row.streamIndex == index) {
                                call = row;
                                break;
                            }
                        }
                        if (call != null) call.arguments += delta.optString("partial_json", "");
                    }
                }
            } else if ("message_delta".equals(type)) {
                JSONObject delta = ev.optJSONObject("delta");
                if (delta != null && !delta.optString("stop_reason", "").isEmpty()) {
                    result.finish = mapAnthropicFinish(delta.optString("stop_reason", ""));
                }
                mergeUsage(result, "anthropic-messages", ev.optJSONObject("usage"));
            } else if ("error".equals(type)) {
                JSONObject err = ev.optJSONObject("error");
                result.error = error("stream_error", 0, err == null ? "Anthropic 流返回错误" : err.optString("message", "Anthropic 流返回错误"), false);
            } else if ("message_stop".equals(type)) {
                // nothing
            }
            return;
        }
        if ("google-generative".equals(protocol)) {
            if (ev.has("error") && !ev.isNull("error")) {
                JSONObject err = ev.optJSONObject("error");
                result.error = error("stream_error", 0, err == null ? "Gemini 流返回错误" : err.optString("message", "Gemini 流返回错误"), false);
                return;
            }
            mergeUsage(result, "google-generative", ev.optJSONObject("usageMetadata"));
            ParseHolder ph = new ParseHolder();
            parseGeminiPayload(ev, ph);
            pushReasoning(result, listener, ph.reasoningDelta, started);
            pushText(result, listener, ph.textDelta, started);
            if (!ph.toolCalls.isEmpty()) result.toolCalls.addAll(ph.toolCalls);
            if (!ph.finish.isEmpty()) result.finish = mapGeminiFinish(ph.finish);
        }
    }

    private static ToolCall findToolCall(Result result, String id, int index) {
        if (id != null && !id.isEmpty()) {
            for (ToolCall c : result.toolCalls) {
                if (id.equals(c.id)) return c;
            }
        }
        if (index >= 0 && index < result.toolCalls.size()) return result.toolCalls.get(index);
        return null;
    }

    private static Error streamError(JSONObject ev) {
        Object err = ev.opt("error");
        String msg = "流返回错误";
        if (err instanceof JSONObject) {
            JSONObject obj = (JSONObject) err;
            msg = obj.optString("message", obj.optString("code", msg));
        } else if (err instanceof String) {
            msg = (String) err;
        } else if (ev.has("message")) {
            msg = ev.optString("message", msg);
        }
        return error("stream_error", 0, msg, false);
    }

    private static void mergeToolCalls(Result result, JSONArray calls) {
        if (calls == null) return;
        for (int i = 0; i < calls.length(); i += 1) {
            JSONObject row = calls.optJSONObject(i);
            if (row == null) continue;
            int index = row.optInt("index", i);
            while (result.toolCalls.size() <= index) result.toolCalls.add(new ToolCall());
            ToolCall slot = result.toolCalls.get(index);
            String id = row.optString("id", "");
            if (!id.isEmpty()) slot.id = id;
            JSONObject fn = row.optJSONObject("function");
            if (fn != null) {
                String name = fn.optString("name", "");
                if (!name.isEmpty()) slot.name = name;
                String args = stringValue(fn, "arguments");
                if (!args.isEmpty()) slot.arguments += args;
            } else {
                String name = row.optString("name", "");
                if (!name.isEmpty()) slot.name = name;
                String args = stringValue(row, "arguments");
                if (!args.isEmpty()) slot.arguments += args;
            }
        }
    }

    private static String stringValue(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return "";
        Object value = obj.opt(key);
        if (value instanceof String) return (String) value;
        if (value instanceof JSONObject || value instanceof JSONArray) return value.toString();
        return String.valueOf(value);
    }

    private static final class ParseHolder {
        String text = "";
        String reasoning = "";
        String textDelta = "";
        String reasoningDelta = "";
        String finish = "";
        long outputTokens = -1L;
        long reasoningTokens = -1L;
        final List<ToolCall> toolCalls = new ArrayList<>();
    }

    private static void parseNonStream(String protocol, JSONObject json, Result result) throws Exception {
        if (json == null) throw new IOException("响应不是有效 JSON");
        if (json.has("error") && !json.isNull("error")) {
            Object err = json.opt("error");
            String message = err instanceof JSONObject
                ? ((JSONObject) err).optString("message", ((JSONObject) err).optString("msg", err.toString()))
                : String.valueOf(err);
            result.error = error("api_error", 0, message, false);
            return;
        }
        if ("openai-chat".equals(protocol)) {
            mergeUsage(result, protocol, json.optJSONObject("usage"));
            JSONArray choices = json.optJSONArray("choices");
            if (choices == null || choices.length() == 0) throw new IOException("模型没有返回 choice");
            JSONObject choice = choices.optJSONObject(0);
            JSONObject msg = choice == null ? null : choice.optJSONObject("message");
            if (msg == null && choice != null) msg = choice.optJSONObject("delta");
            if (msg == null) throw new IOException("模型没有返回 message");
            result.text = contentText(msg.opt("content"));
            result.reasoning = stringValue(msg, "reasoning_content");
            if (result.reasoning.isEmpty()) result.reasoning = stringValue(msg, "reasoning");
            result.finish = choice.optString("finish_reason", "");
            JSONArray calls = msg.optJSONArray("tool_calls");
            if (calls != null) {
                for (int i = 0; i < calls.length(); i += 1) {
                    JSONObject row = calls.optJSONObject(i);
                    if (row == null) continue;
                    ToolCall call = new ToolCall();
                    call.id = row.optString("id", "call_" + i);
                    JSONObject fn = row.optJSONObject("function");
                    if (fn == null) fn = row;
                    call.name = fn.optString("name", "");
                    call.arguments = fn.optString("arguments", "");
                    result.toolCalls.add(call);
                }
            }
            if (msg.has("function_call") && !msg.isNull("function_call")) {
                JSONObject fn = msg.optJSONObject("function_call");
                if (fn != null) {
                    ToolCall call = new ToolCall();
                    call.id = "call_" + result.toolCalls.size();
                    call.name = fn.optString("name", "");
                    call.arguments = fn.optString("arguments", "");
                    result.toolCalls.add(call);
                }
            }
            return;
        }
        if ("openai-responses".equals(protocol)) {
            mergeUsage(result, protocol, json.optJSONObject("usage"));
            ParseHolder ph = new ParseHolder();
            parseResponsesOutput(json, ph);
            result.text = ph.text;
            result.reasoning = ph.reasoning;
            result.toolCalls.addAll(ph.toolCalls);
            result.finish = json.optString("status", "");
            if (result.text.isEmpty()) result.text = json.optString("output_text", "");
            return;
        }
        if ("anthropic-messages".equals(protocol)) {
            mergeUsage(result, protocol, json.optJSONObject("usage"));
            result.finish = mapAnthropicFinish(json.optString("stop_reason", ""));
            JSONArray content = json.optJSONArray("content");
            if (content != null) {
                for (int i = 0; i < content.length(); i += 1) {
                    JSONObject block = content.optJSONObject(i);
                    if (block == null) continue;
                    String type = block.optString("type", "");
                    if ("text".equals(type)) {
                        result.text += block.optString("text", "");
                    } else if ("thinking".equals(type)) {
                        result.reasoning += block.optString("thinking", block.optString("text", ""));
                    } else if ("tool_use".equals(type)) {
                        ToolCall call = new ToolCall();
                        call.id = block.optString("id", "call_" + i);
                        call.name = block.optString("name", "");
                        Object input = block.opt("input");
                        call.arguments = input == null ? "{}" : (input instanceof String ? (String) input : input.toString());
                        result.toolCalls.add(call);
                    }
                }
            }
            return;
        }
        if ("google-generative".equals(protocol)) {
            mergeUsage(result, protocol, json.optJSONObject("usageMetadata"));
            ParseHolder ph = new ParseHolder();
            parseGeminiPayload(json, ph);
            result.text = ph.textDelta;
            result.reasoning = ph.reasoningDelta;
            result.toolCalls.addAll(ph.toolCalls);
            result.finish = mapGeminiFinish(ph.finish);
        }
    }

    private static void parseResponsesOutput(JSONObject json, ParseHolder ph) {
        if (json == null) return;
        JSONArray output = json.optJSONArray("output");
        if (output != null) {
            for (int i = 0; i < output.length(); i += 1) {
                JSONObject item = output.optJSONObject(i);
                if (item == null) continue;
                String type = item.optString("type", "");
                if ("message".equals(type)) {
                    JSONArray content = item.optJSONArray("content");
                    if (content != null) {
                        for (int j = 0; j < content.length(); j += 1) {
                            JSONObject part = content.optJSONObject(j);
                            if (part == null) continue;
                            String pt = part.optString("type", "");
                            if ("output_text".equals(pt) || "text".equals(pt)) ph.text += part.optString("text", "");
                        }
                    }
                } else if ("function_call".equals(type)) {
                    ToolCall call = new ToolCall();
                    call.id = item.optString("call_id", item.optString("id", "call_" + ph.toolCalls.size()));
                    call.name = item.optString("name", "");
                    call.arguments = item.optString("arguments", "");
                    ph.toolCalls.add(call);
                } else if ("reasoning".equals(type)) {
                    JSONArray summary = item.optJSONArray("summary");
                    if (summary != null) {
                        for (int j = 0; j < summary.length(); j += 1) {
                            JSONObject s = summary.optJSONObject(j);
                            if (s != null) ph.reasoning += s.optString("text", "");
                        }
                    }
                }
            }
        }
    }

    private static void parseGeminiPayload(JSONObject json, ParseHolder ph) {
        JSONArray candidates = json.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) return;
        JSONObject cand = candidates.optJSONObject(0);
        if (cand == null) return;
        String fr = cand.optString("finishReason", "");
        if (!fr.isEmpty()) ph.finish = fr;
        JSONObject content = cand.optJSONObject("content");
        JSONArray parts = content == null ? null : content.optJSONArray("parts");
        if (parts == null) return;
        for (int i = 0; i < parts.length(); i += 1) {
            JSONObject part = parts.optJSONObject(i);
            if (part == null) continue;
            if (part.optBoolean("thought", false)) {
                String t = part.optString("text", "");
                if (!t.isEmpty()) {
                    ph.reasoningDelta += t;
                    if (ph.reasoning.isEmpty()) ph.reasoning = ph.reasoningDelta;
                }
                continue;
            }
            String text = part.optString("text", "");
            if (!text.isEmpty()) {
                ph.textDelta += text;
                ph.text = ph.textDelta;
            }
            JSONObject fc = part.optJSONObject("functionCall");
            if (fc != null) {
                ToolCall call = new ToolCall();
                call.id = fc.optString("id", "call_" + (ph.toolCalls.size() + 100));
                call.name = fc.optString("name", "");
                Object args = fc.opt("args");
                call.arguments = args == null ? "{}" : (args instanceof String ? (String) args : args.toString());
                ph.toolCalls.add(call);
            }
        }
    }

    private static void mergeUsage(Result result, String protocol, JSONObject u) {
        if (u == null) return;
        try {
            JSONObject usage = result.usage == null ? new JSONObject() : result.usage;
            long input = -1L, output = -1L, total = -1L, cacheRead = -1L, cacheWrite = -1L, reasoning = -1L;
            if ("openai-chat".equals(protocol)) {
                input = optLong(u, "prompt_tokens", -1);
                output = optLong(u, "completion_tokens", -1);
                total = optLong(u, "total_tokens", -1);
                JSONObject pd = u.optJSONObject("prompt_tokens_details");
                cacheRead = pd == null ? optLong(u, "prompt_cache_hit_tokens", -1) : optLong(pd, "cached_tokens", -1);
                JSONObject cd = u.optJSONObject("completion_tokens_details");
                if (cd == null) cd = u.optJSONObject("output_tokens_details");
                reasoning = cd == null ? -1 : optLong(cd, "reasoning_tokens", -1);
            } else if ("openai-responses".equals(protocol)) {
                input = optLong(u, "input_tokens", -1);
                output = optLong(u, "output_tokens", -1);
                total = optLong(u, "total_tokens", -1);
                JSONObject id = u.optJSONObject("input_tokens_details");
                cacheRead = id == null ? -1 : optLong(id, "cached_tokens", -1);
                JSONObject od = u.optJSONObject("output_tokens_details");
                reasoning = od == null ? -1 : optLong(od, "reasoning_tokens", -1);
            } else if ("anthropic-messages".equals(protocol)) {
                input = optLong(u, "input_tokens", -1);
                output = optLong(u, "output_tokens", -1);
                cacheRead = optLong(u, "cache_read_input_tokens", -1);
                cacheWrite = optLong(u, "cache_creation_input_tokens", -1);
                if (input >= 0 && output >= 0) total = input + Math.max(0, cacheRead) + Math.max(0, cacheWrite) + output;
            } else if ("google-interactions".equals(protocol)) {
                input = optLong(u, "total_input_tokens", -1);
                output = optLong(u, "total_output_tokens", -1);
                total = optLong(u, "total_tokens", -1);
                cacheRead = optLong(u, "total_cached_tokens", -1);
                reasoning = optLong(u, "total_thought_tokens", -1);
            } else if ("google-generative".equals(protocol)) {
                input = optLong(u, "promptTokenCount", -1);
                output = optLong(u, "candidatesTokenCount", -1);
                total = optLong(u, "totalTokenCount", -1);
                cacheRead = optLong(u, "cachedContentTokenCount", -1);
                reasoning = optLong(u, "thoughtsTokenCount", -1);
            }
            if (input >= 0) usage.put("inputTokens", input);
            if (output >= 0) usage.put("outputTokens", output);
            if (total >= 0) usage.put("totalTokens", total);
            if (cacheRead >= 0) usage.put("cacheReadTokens", cacheRead);
            if (cacheWrite >= 0) usage.put("cacheWriteTokens", cacheWrite);
            if (reasoning >= 0) usage.put("reasoningTokens", reasoning);
            if ("anthropic-messages".equals(protocol) && usage.has("inputTokens") && usage.has("outputTokens")) {
                usage.put("totalTokens", usage.optLong("inputTokens")
                    + Math.max(0, usage.optLong("cacheReadTokens", 0))
                    + Math.max(0, usage.optLong("cacheWriteTokens", 0))
                    + usage.optLong("outputTokens"));
            } else if (!usage.has("totalTokens") && usage.has("inputTokens") && usage.has("outputTokens")) {
                usage.put("totalTokens", usage.optLong("inputTokens") + Math.max(0, usage.optLong("cacheReadTokens", 0)) + usage.optLong("outputTokens"));
            }
            result.usage = usage;
        } catch (Throwable ignored) {
        }
    }

    private static long optLong(JSONObject obj, String key, long fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback;
        Object v = obj.opt(key);
        if (v instanceof Number) return ((Number) v).longValue();
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String mapAnthropicFinish(String reason) {
        if (reason == null) return "";
        if ("end_turn".equals(reason) || "stop_sequence".equals(reason)) return "stop";
        if ("tool_use".equals(reason)) return "tool_calls";
        if ("max_tokens".equals(reason)) return "length";
        return reason;
    }

    private static String mapGeminiFinish(String reason) {
        if (reason == null) return "";
        if ("STOP".equals(reason)) return "stop";
        if ("MAX_TOKENS".equals(reason)) return "length";
        return reason.toLowerCase(Locale.ROOT);
    }

    private static void finalizeStreamMetrics(Result result) {
        result.textChars = result.text == null ? 0 : result.text.length();
        long out = result.usage.optLong("outputTokens", -1L);
        if (out < 0 && result.text != null && !result.text.isEmpty()) {
            out = Math.max(1L, (long) Math.ceil(result.text.length() / 4.0d));
            result.estimated = true;
        }
        long reasoning = result.usage.optLong("reasoningTokens", -1L);
        long textTokens = out >= 0 ? Math.max(0L, out - Math.max(0L, reasoning)) : (result.text.isEmpty() ? 0L : Math.max(1L, (long) Math.ceil(result.text.length() / 4.0d)));
        result.outputTokens = out;
        result.reasoningTokens = reasoning;
        result.textTokens = textTokens;
        long firstToken = result.firstTextMs >= 0 ? result.firstTextMs : result.firstReasoningMs;
        if (result.firstTextMs >= 0 && result.firstReasoningMs >= 0) firstToken = Math.min(result.firstTextMs, result.firstReasoningMs);
        result.firstTokenMs = firstToken;
        result.generationMs = firstToken >= 0 ? Math.max(0L, result.durationMs - firstToken) : result.durationMs;
        result.decodeMs = result.firstTextMs >= 0 ? Math.max(0L, result.durationMs - result.firstTextMs) : -1L;
        if (textTokens > 0) {
            if (result.decodeMs > 0) {
                result.tokensPerSecond = round1(textTokens / (result.decodeMs / 1000.0d));
                result.tpsBasis = result.estimated ? "estimated" : "visible-text";
            } else {
                result.tokensPerSecond = round1(textTokens / (Math.max(result.durationMs, 1L) / 1000.0d));
                result.tpsBasis = "total";
            }
        }
        if (out > 0) {
            result.overallTokensPerSecond = round1(out / (Math.max(result.generationMs, 1L) / 1000.0d));
        }
        try {
            if (out >= 0 && !result.usage.has("outputTokens")) result.usage.put("outputTokens", out);
            if (out >= 0 && !result.usage.has("totalTokens")) {
                result.usage.put("totalTokens", result.usage.optLong("inputTokens", 0) + out);
            }
            if (result.estimated) result.usage.put("estimated", true);
        } catch (Throwable ignored) {
        }
    }

    static double round1(double value) {
        return Math.round(value * 10.0d) / 10.0d;
    }

    static String fmtFirstMs(long ms) {
        if (ms < 0) return "—";
        if (ms < 1000) return Math.round(ms) + "ms";
        return String.format(Locale.ROOT, "%.2f", ms / 1000.0d) + "s";
    }

    static String streamStepMessage(Result st) {
        if (st == null || st.firstTextMs < 0) return "流结束但未收到正文文本增量（仅有思考内容或空响应）";
        StringBuilder sb = new StringBuilder();
        sb.append("首字 ").append(fmtFirstMs(st.firstTextMs));
        if (st.tokensPerSecond > 0) {
            sb.append(" · ").append(st.estimated ? "约 " : "").append(trimNumber(st.tokensPerSecond))
                .append(" tok/s").append(st.estimated ? "（估算）" : "");
        } else {
            sb.append(" · tok/s 未提供（上游未返回 usage）");
        }
        if (st.textTokens >= 0) {
            sb.append(" · 输出 ").append(st.textTokens).append(" tokens");
            if (st.reasoningTokens > 0) sb.append("（另思考 ").append(st.reasoningTokens).append(" tokens）");
        }
        if (st.textChars > 0) sb.append(" · ").append(st.textChars).append(" 字符");
        return sb.toString();
    }

    private static String trimNumber(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.001d) return String.valueOf((long) Math.rint(v));
        return String.valueOf(v);
    }

    // ---------------------------------------------------------------- discover

    static JSONObject discover(CallConfig cfg) {
        JSONObject out = new JSONObject();
        try {
            Error invalid = validate(cfg, false);
            if (invalid != null && !"model_failed".equals(invalid.code)) {
                out.put("ok", false);
                out.put("error", invalid.toJson());
                return out;
            }
            if (!cfg.hasKey() && !cfg.keyOptional) {
                out.put("ok", false);
                out.put("error", error("missing_key", 0, "缺少 API Key", false).toJson());
                return out;
            }
            String url = modelsUrlFor(cfg.baseURL, cfg.protocol);
            Map<String, String> headers = headers(cfg, false);
            headers.remove("Content-Type");
            headers.remove("Accept");
            headers.put("Accept", "application/json");
            Request.Builder rb = new Request.Builder().url(url).get();
            for (Map.Entry<String, String> e : headers.entrySet()) rb.header(e.getKey(), e.getValue());
            OkHttpClient client = HTTP.newBuilder().callTimeout(Math.max(5, cfg.timeoutSec), TimeUnit.SECONDS).build();
            try (Response resp = client.newCall(rb.build()).execute()) {
                int status = resp.code();
                String raw = resp.body() == null ? "" : resp.body().string();
                JSONObject json = null;
                try {
                    json = raw == null || raw.trim().isEmpty() ? null : new JSONObject(raw);
                } catch (Throwable ignored) {
                }
                if (!resp.isSuccessful()) {
                    JSONObject e = error("http_" + status, status, "HTTP " + status, false).toJson();
                    if (json != null) {
                        Object err = json.opt("error");
                        if (err instanceof JSONObject) {
                            String msg = ((JSONObject) err).optString("message", ((JSONObject) err).optString("msg", "HTTP " + status));
                            e.put("message", msg + "（HTTP " + status + "）");
                        } else if (err instanceof String) {
                            e.put("message", err + "（HTTP " + status + "）");
                        }
                    }
                    out.put("ok", false);
                    out.put("status", status);
                    out.put("error", e);
                    return out;
                }
                JSONArray items = json == null ? null : json.optJSONArray("data");
                if (items == null && json != null) items = json.optJSONArray("models");
                JSONArray models = new JSONArray();
                if (items != null) {
                    for (int i = 0; i < items.length(); i += 1) {
                        Object rawItem = items.opt(i);
                        String id = "";
                        JSONObject item = rawItem instanceof JSONObject ? (JSONObject) rawItem : null;
                        if (item != null) {
                            id = item.optString("id", item.optString("name", item.optString("model", "")));
                        } else if (rawItem instanceof String) {
                            id = (String) rawItem;
                        }
                        if (id == null || id.isEmpty()) continue;
                        JSONObject model = new JSONObject();
                        model.put("id", id);
                        String name = item == null ? id : item.optString("display_name", item.optString("name", id));
                        model.put("name", name == null || name.isEmpty() ? id : name);
                        long ctx = item == null ? -1 : firstPositive(item, new String[]{"context_window", "context_length", "max_context_length"});
                        JSONObject limits = item == null ? null : item.optJSONObject("limits");
                        if (ctx <= 0 && limits != null) ctx = limits.optLong("context", 0L);
                        if (ctx > 0) model.put("contextWindow", ctx);
                        long maxOut = item == null ? -1 : firstPositive(item, new String[]{"max_output_tokens", "max_output"});
                        if (maxOut <= 0 && limits != null) maxOut = limits.optLong("output", 0L);
                        if (maxOut > 0) model.put("maxOutputTokens", maxOut);
                        models.put(model);
                    }
                }
                out.put("ok", true);
                out.put("models", models);
                return out;
            }
        } catch (Throwable error) {
            try {
                out.put("ok", false);
                out.put("error", error("request_failed", 0, error.getMessage() == null ? "模型发现失败" : error.getMessage(), true).toJson());
            } catch (Throwable ignored) {
            }
            return out;
        }
    }

    private static long firstPositive(JSONObject obj, String[] keys) {
        if (obj == null) return -1;
        for (String k : keys) {
            long v = obj.optLong(k, 0L);
            if (v > 0) return v;
        }
        return -1;
    }

    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }
}
