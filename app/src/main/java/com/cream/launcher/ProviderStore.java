package com.cream.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Persistent provider/model configuration shared by the embedded provider settings
 * page and the model calls in the app. Three independent configurations are kept:
 * LLM Provider (normal chat / tools / vision / reasoning), AR Provider (audio input
 * transcription for the home voice mic) and Live Provider (PRISM DIVE's real-time
 * floating agent, e.g. Google Gemini). The web settings page posts its state
 * JSON to the local provider server which stores it under the matching mode.
 */
final class ProviderStore {
    static final String MODE_LLM = "llm";
    static final String MODE_AR = "ar";
    static final String MODE_LIVE = "live";
    private static final String PREFS = "bibiagent_provider_v1";
    private static final String KEY_STATE = "state_json";
    private static final String KEY_STATE_AR = "ar_state_json";
    private static final String KEY_STATE_LIVE = "live_state_json";
    private static final String DEFAULT_MODEL = "deepseek-v4.1-flash";
    private static final String OPENCODE_GO_URL = "https://opencode.ai/zen/go/v1/chat/completions";
    static volatile Context appContext;

    static final class Config {
        String providerId = "custom";
        String providerName = "";
        String modelId = "";
        String modelName = "";
        String protocol = "openai-chat";
        String baseURL = "";
        String apiKey = "";
        boolean keyOptional = false;
        boolean authNone = false;
        boolean local = false;
        int timeoutSec = 300;
        int retries = 3;
        JSONObject env = new JSONObject();
        JSONObject extraHeaders = new JSONObject();
        JSONArray caps = new JSONArray();
        double priceIn = -1d;
        double priceOut = -1d;
        boolean priceUnknown = true;
        boolean priceLocal = false;
        long maxOutputTokens = -1L;

        boolean hasKey() {
            return apiKey != null && !apiKey.trim().isEmpty();
        }

        boolean usable() {
            if (baseURL == null || baseURL.trim().isEmpty()) return false;
            if (modelId == null || modelId.trim().isEmpty()) return false;
            return hasKey() || keyOptional || authNone || local;
        }
    }

    private ProviderStore() {
    }

    static String normalizeMode(String mode) {
        String value = mode == null ? "" : mode.trim();
        if (MODE_AR.equalsIgnoreCase(value)) return MODE_AR;
        if (MODE_LIVE.equalsIgnoreCase(value)) return MODE_LIVE;
        return MODE_LLM;
    }

    private static String stateKey(String mode) {
        String normalized = normalizeMode(mode);
        if (MODE_AR.equals(normalized)) return KEY_STATE_AR;
        if (MODE_LIVE.equals(normalized)) return KEY_STATE_LIVE;
        return KEY_STATE;
    }

    static void init(Context context) {
        if (context != null) {
            appContext = context.getApplicationContext();
        }
    }

    static Config active() {
        return active(MODE_LLM);
    }

    static Config active(String mode) {
        Context ctx = appContext;
        if (ctx == null) return null;
        return active(ctx, mode);
    }

    static JSONObject loadState(Context context) {
        return loadState(context, MODE_LLM);
    }

    static JSONObject loadState(Context context, String mode) {
        if (context == null) return null;
        init(context);
        return loadStateInternal(context, mode);
    }

    private static synchronized JSONObject loadStateInternal(Context context, String mode) {
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, 0);
        String raw = prefs.getString(stateKey(mode), "");
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONObject(raw);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void saveState(Context context, String json) {
        saveState(context, MODE_LLM, json);
    }

    static void saveState(Context context, String mode, String json) {
        if (context == null || json == null) return;
        init(context);
        try {
            JSONObject parsed = new JSONObject(json);
            if (parsed.optJSONArray("providers") == null) return;
        } catch (Throwable ignored) {
            return;
        }
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, 0);
        prefs.edit().putString(stateKey(mode), json).apply();
    }

    static JSONObject legacyAi(Context context) {
        return legacyAi(context, MODE_LLM);
    }

    static JSONObject legacyAi(Context context, String mode) {
        if (context == null) return null;
        // AR and Live Providers are configured separately; only the LLM configuration
        // inherits Cream Launcher's existing chat key as its legacy starting point.
        if (!MODE_LLM.equals(normalizeMode(mode))) return null;
        // Cream Launcher's existing agent key lives in the shared app preferences.
        SharedPreferences prefs = context.getSharedPreferences("cream_launcher", 0);
        String key = prefs.getString("agent_api_key", "");
        if (key == null || key.trim().isEmpty()) return null;
        String model = DEFAULT_MODEL;
        String endpoint = OPENCODE_GO_URL;
        JSONObject out = new JSONObject();
        try {
            out.put("key", key.trim());
            out.put("model", model == null || model.trim().isEmpty() ? DEFAULT_MODEL : model.trim());
            out.put("baseUrl", baseFromEndpoint(endpoint));
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String baseFromEndpoint(String endpoint) {
        String value = endpoint == null ? "" : endpoint.trim();
        if (value.isEmpty()) return "https://opencode.ai/zen/go/v1";
        value = value.replaceAll("/+$", "");
        if (value.endsWith("/chat/completions")) {
            value = value.substring(0, value.length() - "/chat/completions".length());
        } else if (value.endsWith("/responses")) {
            value = value.substring(0, value.length() - "/responses".length());
        } else if (value.endsWith("/messages")) {
            value = value.substring(0, value.length() - "/messages".length());
        }
        return value.replaceAll("/+$", "");
    }

    static Config active(Context context) {
        return active(context, MODE_LLM);
    }

    static Config active(Context context, String mode) {
        if (context == null) return null;
        init(context);
        JSONObject state = loadStateInternal(context, mode);
        if (state != null) {
            Config config = fromState(state);
            if (config != null) return config;
            return null;
        }
        return legacyConfig(context, mode);
    }

    private static Config legacyConfig(Context context, String mode) {
        JSONObject legacy = legacyAi(context, mode);
        if (legacy == null) return null;
        Config config = new Config();
        config.providerId = "opencode-go";
        config.providerName = "OpenCode Go";
        config.modelId = legacy.optString("model", DEFAULT_MODEL);
        config.modelName = config.modelId;
        config.protocol = "openai-chat";
        config.baseURL = legacy.optString("baseUrl", "https://opencode.ai/zen/go/v1");
        config.apiKey = legacy.optString("key", "");
        config.keyOptional = false;
        config.timeoutSec = 300;
        config.retries = 1;
        config.caps = new JSONArray().put("tools").put("vision").put("reasoning");
        return config;
    }

    private static Config fromState(JSONObject state) {
        JSONArray providers = state.optJSONArray("providers");
        if (providers == null || providers.length() == 0) return null;
        JSONObject provider = null;
        for (int i = 0; i < providers.length(); i += 1) {
            JSONObject p = providers.optJSONObject(i);
            if (p != null && p.optBoolean("enabled", false)) {
                provider = p;
                break;
            }
        }
        if (provider == null) return null;
        JSONArray models = provider.optJSONArray("models");
        JSONObject model = null;
        if (models != null) {
            for (int i = 0; i < models.length(); i += 1) {
                JSONObject m = models.optJSONObject(i);
                if (m != null && m.optBoolean("enabled", false)) {
                    model = m;
                    break;
                }
            }
            if (model == null) {
                String remembered = provider.optString("_activeModelId", "");
                if (!remembered.isEmpty()) {
                    for (int i = 0; i < models.length(); i += 1) {
                        JSONObject m = models.optJSONObject(i);
                        if (m != null && remembered.equals(m.optString("id", ""))) {
                            model = m;
                            break;
                        }
                    }
                }
            }
        }
        if (model == null && models != null && models.length() > 0) {
            model = models.optJSONObject(0);
        }
        if (model == null) return null;

        Config config = new Config();
        String catalogId = provider.optString("catalogId", "");
        String presetId = provider.optString("presetId", "");
        config.providerId = !catalogId.isEmpty() ? catalogId : (!presetId.isEmpty() ? presetId : provider.optString("id", "custom"));
        config.providerName = provider.optString("name", config.providerId);
        config.modelId = model.optString("id", "");
        config.modelName = model.optString("name", config.modelId);
        String protocol = model.optString("protocol", "");
        if (protocol.isEmpty()) protocol = provider.optString("protocol", "");
        if (protocol.isEmpty()) protocol = protocolFromApi(model.optString("api", provider.optString("api", "")));
        config.protocol = protocol.isEmpty() ? "openai-chat" : protocol;

        JSONObject env = provider.optJSONObject("envValues");
        config.env = env == null ? new JSONObject() : env;
        String base = resolveBaseURL(provider, model, config.env);
        config.baseURL = base;

        String secret = provider.optString("secret", "");
        if (secret.isEmpty()) secret = provider.optString("apiKey", "");
        config.apiKey = secret == null ? "" : secret.trim();
        config.keyOptional = provider.optBoolean("optionalKey", false)
            || provider.optBoolean("authNone", false) || provider.optBoolean("local", false)
            || provider.optBoolean("noKey", false);
        config.authNone = provider.optBoolean("authNone", false);
        config.local = provider.optBoolean("local", false);
        if (config.apiKey.isEmpty() && (!config.authNone || config.local)) {
            config.apiKey = keyFromEnv(config.env);
        }
        config.timeoutSec = clampInt(provider.optInt("timeout", 300), 5, 600);
        config.retries = clampInt(provider.optInt("retries", 3), 0, 5);
        JSONObject extra = provider.optJSONObject("extraSettings");
        config.extraHeaders = extra == null ? new JSONObject() : extra;
        JSONArray caps = model.optJSONArray("caps");
        config.caps = caps == null ? new JSONArray() : caps;
        config.priceIn = model.optDouble("priceIn", -1d);
        config.priceOut = model.optDouble("priceOut", -1d);
        config.priceUnknown = model.optBoolean("priceUnknown", config.priceIn < 0 && config.priceOut < 0);
        config.priceLocal = model.optBoolean("local", false);
        config.maxOutputTokens = parseTokenLimit(model);
        return config;
    }

    private static long parseTokenLimit(JSONObject model) {
        if (model == null) return -1L;
        long direct = model.optLong("maxOutputTokens", -1L);
        if (direct > 0) return direct;
        Object out = model.opt("out");
        if (out instanceof Number) {
            long v = ((Number) out).longValue();
            return v > 0 ? v : -1L;
        }
        if (!(out instanceof String)) return -1L;
        String s = ((String) out).trim().toLowerCase(java.util.Locale.ROOT).replace(",", "");
        if (s.isEmpty()) return -1L;
        try {
            double mul = 1d;
            if (s.endsWith("k")) {
                mul = 1000d;
                s = s.substring(0, s.length() - 1);
            } else if (s.endsWith("m")) {
                mul = 1000000d;
                s = s.substring(0, s.length() - 1);
            }
            double n = Double.parseDouble(s);
            if (n <= 0) return -1L;
            return Math.round(n * mul);
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    /** Picks an API key / token value from provider environment variables when secret is empty. */
    static String keyFromEnv(JSONObject env) {
        if (env == null) return "";
        try {
            JSONArray names = env.names();
            if (names == null) return "";
            for (int i = 0; i < names.length(); i += 1) {
                String name = names.optString(i, "");
                if (!name.matches("(?i).*(API_KEY|APIKEY|TOKEN|PAT|CREDENTIAL)$")) continue;
                String value = env.optString(name, "");
                if (value != null && !value.trim().isEmpty()) return value.trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String protocolFromApi(String api) {
        if ("chat-completions".equals(api)) return "openai-chat";
        if ("responses".equals(api)) return "openai-responses";
        if ("messages".equals(api)) return "anthropic-messages";
        if ("interactions".equals(api)) return "google-interactions";
        if ("converse".equals(api)) return "bedrock-converse";
        return "";
    }

    private static String resolveBaseURL(JSONObject provider, JSONObject model, JSONObject env) {
        String modelBase = model.optString("baseUrl", "");
        if (modelBase.isEmpty()) modelBase = model.optString("baseUrlTemplate", "");
        String providerBase = provider.optString("baseUrl", "");
        boolean custom = provider.optBoolean("custom", false);
        boolean customized = provider.optBoolean("baseUrlCustomized", false);
        String base;
        if (custom) base = providerBase;
        else if (customized && !providerBase.isEmpty()) base = providerBase;
        else base = !modelBase.isEmpty() ? modelBase : (!providerBase.isEmpty() ? providerBase : provider.optString("baseUrlTemplate", ""));
        base = substituteVars(base, env);
        return base == null ? "" : base.trim().replaceAll("/+$", "");
    }

    static String substituteVars(String text, JSONObject env) {
        if (text == null || !text.contains("${")) return text == null ? "" : text;
        String out = text;
        try {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\$\\{([A-Za-z0-9_]+)\\}").matcher(text);
            StringBuffer sb = new StringBuffer();
            while (matcher.find()) {
                String name = matcher.group(1);
                String value = env == null ? "" : env.optString(name, "");
                String replacement = value == null || value.trim().isEmpty() ? matcher.group(0) : value.trim();
                matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(sb);
            out = sb.toString();
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    static boolean hasUsableConfig(Context context) {
        return hasUsableConfig(context, MODE_LLM);
    }

    static boolean hasUsableConfig(Context context, String mode) {
        Config config = active(context, mode);
        return config != null && config.usable();
    }

    static String summary(Context context) {
        return summary(context, MODE_LLM);
    }

    static String summary(Context context, String mode) {
        Config config = active(context, mode);
        if (config == null) return "未启用";
        String name = config.providerName == null || config.providerName.isEmpty() ? config.providerId : config.providerName;
        String model = config.modelName == null || config.modelName.isEmpty() ? config.modelId : config.modelName;
        return name + " · " + model;
    }

    static String shortModel(Context context) {
        Config config = active(context);
        if (config == null) return DEFAULT_MODEL;
        if (config.modelName != null && !config.modelName.isEmpty()) return config.modelName;
        return config.modelId == null || config.modelId.isEmpty() ? DEFAULT_MODEL : config.modelId;
    }

    static String modelId(Context context) {
        Config config = active(context);
        if (config == null || config.modelId == null || config.modelId.isEmpty()) return DEFAULT_MODEL;
        return config.modelId;
    }

    static String providerName(Context context) {
        Config config = active(context);
        if (config == null) return "";
        return config.providerName == null || config.providerName.isEmpty() ? config.providerId : config.providerName;
    }

    // ------------------------------------------------------------ live provider helpers

    static String maskKey(String key) {
        String value = key == null ? "" : key.trim();
        if (value.isEmpty()) return "";
        if (value.length() <= 8) return "••••";
        return value.substring(0, 4) + "…" + value.substring(value.length() - 4);
    }

    /** Replaces the active provider's stored key for the given mode (e.g. from the Live key dialog). */
    static boolean updateActiveKey(Context context, String mode, String key) {
        if (context == null) return false;
        init(context);
        String value = key == null ? "" : key.trim();
        if (value.isEmpty()) return false;
        JSONObject state = loadStateInternal(context, mode);
        if (state == null) return false;
        JSONArray providers = state.optJSONArray("providers");
        if (providers == null) return false;
        JSONObject target = null;
        for (int i = 0; i < providers.length(); i += 1) {
            JSONObject p = providers.optJSONObject(i);
            if (p != null && p.optBoolean("enabled", false)) {
                target = p;
                break;
            }
        }
        if (target == null) return false;
        try {
            target.put("secret", value);
            target.put("keyMasked", maskKey(value));
            target.put("keySource", "stored");
            target.put("status", "ready");
            target.put("errorMessage", "");
            saveState(context, mode, state.toString());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Creates the default Live Provider state (Google Gemini / AI Studio) when none
     * exists yet, or updates its active key when it does. Used by the Live key dialog
     * so the floating live agent always reads its key from the Live Provider slot.
     */
    static boolean ensureDefaultLiveState(Context context, String key) {
        if (context == null) return false;
        init(context);
        if (loadStateInternal(context, MODE_LIVE) != null) {
            return updateActiveKey(context, MODE_LIVE, key);
        }
        try {
            JSONObject state = defaultLiveState(key);
            saveState(context, MODE_LIVE, state.toString());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static JSONObject defaultLiveState(String key) throws Exception {
        final String base = "https://generativelanguage.googleapis.com/v1beta";
        JSONArray models = new JSONArray();
        models.put(geminiModel("gemini-4-hydrogen", "Gemini 4 Hydrogen", "1M", "64k",
            new String[]{"tools", "vision", "reasoning"}, 1.50, 7.50, 0.075,
            "low / medium / high / xhigh", true, base));
        models.put(geminiModel("gemini-4-neon", "Gemini 4 Neon", "1M", "64k",
            new String[]{"tools", "vision", "reasoning"}, 3.00, 15.00, 0.15,
            "low / medium / high / xhigh", false, base));
        models.put(geminiModel("gemini-4-carbon", "Gemini 4 Carbon", "1M", "64k",
            new String[]{"tools", "vision", "reasoning"}, 4.00, 20.00, 0.20,
            "low / medium / high / xhigh", false, base));
        models.put(geminiModel("gemini-3.5-flash", "Gemini 3.5 Flash", "1M", "64k",
            new String[]{"tools", "vision", "reasoning"}, 1.50, 9.00, -1d,
            "minimal / low / medium / high", false, base));

        String value = key == null ? "" : key.trim();
        JSONObject provider = new JSONObject();
        provider.put("id", "google");
        provider.put("presetId", "google");
        provider.put("catalogId", "google");
        provider.put("custom", false);
        provider.put("name", "Google");
        provider.put("initials", "GO");
        provider.put("desc", "Gemini 系列 · 原生多模态（AI Studio）");
        provider.put("protocol", "google-generative");
        provider.put("protocols", new JSONArray().put("google-generative"));
        provider.put("baseUrl", base);
        provider.put("baseUrlDefault", base);
        provider.put("baseUrlTemplate", base);
        provider.put("baseUrlCustomized", false);
        provider.put("status", value.isEmpty() ? "needs_key" : "ready");
        provider.put("keyMasked", maskKey(value));
        provider.put("keySource", value.isEmpty() ? "none" : "stored");
        provider.put("secret", value);
        provider.put("enabled", true);
        provider.put("latency", JSONObject.NULL);
        provider.put("lastTest", "尚未测试");
        provider.put("errorMessage", "");
        provider.put("local", false);
        provider.put("authNone", false);
        provider.put("optionalKey", false);
        provider.put("models", models);
        provider.put("env", new JSONArray().put("GEMINI_API_KEY"));
        provider.put("envValues", new JSONObject());
        provider.put("extraSettings", JSONObject.NULL);
        provider.put("pkg", JSONObject.NULL);
        provider.put("runtime", "native");
        provider.put("discovery", JSONObject.NULL);
        provider.put("keyHeader", JSONObject.NULL);
        provider.put("placeholder", "");
        provider.put("requiresBaseUrl", false);
        provider.put("docsUrl", "https://ai.google.dev/gemini-api/docs");
        provider.put("plugin", JSONObject.NULL);
        provider.put("reasoningEffort", "");
        provider.put("timeout", 300);
        provider.put("retries", 3);
        provider.put("_activeModelId", "gemini-4-hydrogen");

        JSONObject state = new JSONObject();
        state.put("v", 1);
        state.put("theme", "light");
        state.put("expandedProviderId", JSONObject.NULL);
        state.put("selectedTab", "models");
        state.put("providers", new JSONArray().put(provider));
        return state;
    }

    private static JSONObject geminiModel(String id, String name, String ctx, String out,
                                          String[] caps, double priceIn, double priceOut,
                                          double cacheRead, String reasoning, boolean enabled,
                                          String base) throws Exception {
        JSONObject m = new JSONObject();
        m.put("id", id);
        m.put("name", name);
        m.put("ctx", ctx);
        m.put("out", out);
        JSONArray capArray = new JSONArray();
        for (String cap : caps) capArray.put(cap);
        m.put("caps", capArray);
        m.put("enabled", enabled);
        m.put("priceIn", priceIn);
        m.put("priceOut", priceOut);
        if (cacheRead > 0) m.put("priceCacheRead", cacheRead);
        m.put("reasoning", reasoning);
        m.put("local", false);
        m.put("api", "google-generative");
        m.put("protocol", "google-generative");
        m.put("baseUrl", base);
        m.put("baseUrlTemplate", base);
        m.put("runtime", "native");
        m.put("deprecated", false);
        return m;
    }
}
