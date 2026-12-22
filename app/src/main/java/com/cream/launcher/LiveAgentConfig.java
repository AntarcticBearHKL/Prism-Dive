package com.cream.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Resolves the real-time model runtime for PRISM DIVE live sessions.
 *
 * <p>The live agent is pinned to OpenCode Go's Qwen4 Max by default. API keys
 * are reused from (in order) a dedicated live key, any configured OpenCode Go
 * provider entry, the legacy Cream/OpenCode key, or a matching enabled
 * provider. This keeps existing provider settings usable without forcing the
 * user to reconfigure their normal chat model.</p>
 */
final class LiveAgentConfig {
    static final String PREFS = "prism_live_agent";
    static final String PREF_KEY = "api_key";
    static final String PREF_MODEL = "model";
    static final String PREF_LAST_MODE = "mode";
    static final String PREF_ANNOTATIONS = "annotations";
    static final String PREF_PROACTIVE = "proactive";
    static final String PREF_TTS = "tts";
    static final String PREF_THINKING = "thinking";

    static final int MODE_DRIVE = 0;
    static final int MODE_GUIDE = 1;

    static final String DEFAULT_MODEL = "qwen4-max";
    static final String MODEL_LABEL = "Qwen4 Max";
    static final String PROVIDER_LABEL = "OpenCode Go";
    static final String WS_URL = "wss://opencode.ai/inference/go/openai/v1/responses";
    static final String RESPONSES_HTTP_URL = "https://opencode.ai/inference/go/openai/v1/responses";
    static final String ANTHROPIC_URL = "https://opencode.ai/inference/go/anthropic/v1/messages";

    static final class Config {
        String apiKey = "";
        String keySource = "";
        String modelId = DEFAULT_MODEL;
        String modelLabel = MODEL_LABEL;
        String wsUrl = WS_URL;
        String anthropicUrl = ANTHROPIC_URL;
        String effort = "none";

        boolean available() {
            return !TextUtils.isEmpty(apiKey) && !TextUtils.isEmpty(modelId);
        }

        String displayName() {
            return modelLabel + " · " + PROVIDER_LABEL;
        }
    }

    private LiveAgentConfig() {
    }

    static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, 0);
    }

    static Config resolve(Context context) {
        Config config = new Config();
        if (context == null) return config;
        Context app = context.getApplicationContext();
        ProviderStore.init(app);
        SharedPreferences prefs = prefs(app);
        config.modelId = sanitizeModel(prefs.getString(PREF_MODEL, DEFAULT_MODEL));
        config.modelLabel = DEFAULT_MODEL.equals(config.modelId) ? MODEL_LABEL : config.modelId;

        String explicit = clean(prefs.getString(PREF_KEY, ""));
        if (!explicit.isEmpty()) {
            config.apiKey = explicit;
            config.keySource = "live";
            return config;
        }

        String fromProviders = keyFromProviderState(app);
        if (!fromProviders.isEmpty()) {
            config.apiKey = fromProviders;
            config.keySource = "provider";
            return config;
        }

        String legacy = legacyKey(app);
        if (!legacy.isEmpty()) {
            config.apiKey = legacy;
            config.keySource = "legacy";
            return config;
        }

        String fromActive = activeGoKey(app);
        if (!fromActive.isEmpty()) {
            config.apiKey = fromActive;
            config.keySource = "active";
        }
        return config;
    }

    static void saveKey(Context context, String key) {
        if (context == null) return;
        String value = clean(key);
        SharedPreferences.Editor editor = prefs(context).edit();
        if (value.isEmpty()) editor.remove(PREF_KEY);
        else editor.putString(PREF_KEY, value);
        editor.apply();
    }

    static void setModel(Context context, String modelId) {
        if (context == null) return;
        String value = sanitizeModel(modelId);
        prefs(context).edit().putString(PREF_MODEL, value).apply();
    }

    static boolean hasKey(Context context) {
        return resolve(context).available();
    }

    static String masking(String key) {
        String value = clean(key);
        if (value.length() <= 8) return value.isEmpty() ? "" : "••••";
        return value.substring(0, 4) + "…" + value.substring(value.length() - 4);
    }

    private static String sanitizeModel(String value) {
        String model = clean(value);
        if (model.isEmpty() || !model.matches("[A-Za-z0-9._\\-/]+")) return DEFAULT_MODEL;
        return model;
    }

    private static String keyFromProviderState(Context context) {
        JSONObject state = ProviderStore.loadState(context, ProviderStore.MODE_LLM);
        if (state == null) return "";
        JSONArray providers = state.optJSONArray("providers");
        if (providers == null) return "";

        String enabledGo = "";
        String anyGo = "";
        String enabledOpenCode = "";
        for (int i = 0; i < providers.length(); i += 1) {
            JSONObject provider = providers.optJSONObject(i);
            if (provider == null) continue;
            String key = providerKey(provider);
            if (key.isEmpty()) continue;
            boolean enabled = provider.optBoolean("enabled", false);
            boolean go = isGoProvider(provider);
            boolean openCode = mentionsOpenCode(provider);
            if (enabled && go && enabledGo.isEmpty()) enabledGo = key;
            if (go && anyGo.isEmpty()) anyGo = key;
            if (enabled && openCode && enabledOpenCode.isEmpty()) enabledOpenCode = key;
        }
        if (!enabledGo.isEmpty()) return enabledGo;
        if (!anyGo.isEmpty()) return anyGo;
        return enabledOpenCode;
    }

    private static String activeGoKey(Context context) {
        ProviderStore.Config active = ProviderStore.active(context, ProviderStore.MODE_LLM);
        if (active == null || active.apiKey == null) return "";
        String base = active.baseURL == null ? "" : active.baseURL.toLowerCase(Locale.ROOT);
        String provider = ((active.providerId == null ? "" : active.providerId) + " "
                + (active.providerName == null ? "" : active.providerName)).toLowerCase(Locale.ROOT);
        if (base.contains("opencode.ai") || provider.contains("opencode")) {
            return clean(active.apiKey);
        }
        return "";
    }

    private static String legacyKey(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences("cream_launcher", 0);
            return clean(prefs.getString("agent_api_key", ""));
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String providerKey(JSONObject provider) {
        String key = clean(provider.optString("secret", ""));
        if (key.isEmpty()) key = clean(provider.optString("apiKey", ""));
        if (key.isEmpty()) {
            JSONObject env = provider.optJSONObject("envValues");
            key = clean(ProviderStore.keyFromEnv(env));
        }
        // The settings page masks stored keys in keyMasked; never treat a mask as a key.
        if (key.indexOf('…') >= 0 || key.contains("****")) return "";
        return key;
    }

    private static boolean isGoProvider(JSONObject provider) {
        String ids = (provider.optString("id", "") + " " + provider.optString("catalogId", "") + " "
                + provider.optString("presetId", "") + " " + provider.optString("name", ""))
                .toLowerCase(Locale.ROOT);
        if (ids.contains("opencode-go") || ids.contains("opencode go")) return true;
        String base = (provider.optString("baseUrl", "") + " " + provider.optString("baseUrlTemplate", ""))
                .toLowerCase(Locale.ROOT);
        if (base.contains("opencode.ai/inference/go") || base.contains("opencode.ai/zen/go")) return true;
        JSONArray models = provider.optJSONArray("models");
        if (models != null) {
            for (int i = 0; i < models.length(); i += 1) {
                JSONObject model = models.optJSONObject(i);
                if (model == null || !model.optBoolean("enabled", false)) continue;
                String mb = (model.optString("baseUrl", "") + " "
                        + model.optString("baseUrlTemplate", "")).toLowerCase(Locale.ROOT);
                if (mb.contains("opencode.ai/inference/go") || mb.contains("opencode.ai/zen/go")) return true;
            }
        }
        return false;
    }

    private static boolean mentionsOpenCode(JSONObject provider) {
        String text = (provider.optString("id", "") + " " + provider.optString("catalogId", "") + " "
                + provider.optString("presetId", "") + " " + provider.optString("name", "") + " "
                + provider.optString("baseUrl", "") + " " + provider.optString("baseUrlTemplate", ""))
                .toLowerCase(Locale.ROOT);
        return text.contains("opencode");
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
