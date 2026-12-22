package com.cream.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.Locale;

/**
 * Resolves the real-time model runtime for PRISM DIVE live sessions.
 *
 * <p>The floating live agent reads its own dedicated Live Provider slot
 * ({@link ProviderStore#MODE_LIVE}), independent from the normal LLM Provider
 * and the AR Provider. For example the Live Provider can be Google AI Studio
 * (Gemini) while chat keeps using DeepSeek and voice transcription keeps using
 * MiMo. The HUD model picker stores a compatible model override in
 * {@link #PREF_MODEL}; custom model ids are accepted.</p>
 *
 * <p>Installs that predate the Live Provider slot and still have a live key /
 * OpenCode Go model in {@link #PREFS} keep working through the legacy
 * OpenCode Go transport.</p>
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

    static final String PROVIDER_LABEL = "Live Provider";
    static final String LEGACY_PROVIDER_LABEL = "OpenCode Go";
    static final String PROTOCOL_GOOGLE = "google-generative";
    static final String PROTOCOL_OPENCODE = "opencode-go";
    static final String GOOGLE_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    static final String WS_URL = "wss://opencode.ai/inference/go/openai/v1/responses";
    static final String RESPONSES_HTTP_URL = "https://opencode.ai/inference/go/openai/v1/responses";
    static final String ANTHROPIC_URL = "https://opencode.ai/inference/go/anthropic/v1/messages";

    /** Gemini presets shown in the HUD picker when the Live Provider is Google AI Studio. */
    static final String[] GOOGLE_PRESET_MODEL_IDS = {
            "gemini-4-hydrogen", "gemini-3.5-flash"
    };

    /** Legacy OpenCode Go presets kept for pre-Live-Provider installs. */
    static final String[] PRESET_MODEL_IDS = {
            "kimi-k3.2-flash", "qwen4-max"
    };

    static final class Config {
        String apiKey = "";
        String keySource = "";
        String modelId = "";
        String modelLabel = "";
        String providerLabel = PROVIDER_LABEL;
        String protocol = PROTOCOL_OPENCODE;
        String baseURL = "";
        String wsUrl = WS_URL;
        String anthropicUrl = ANTHROPIC_URL;
        String effort = "none";
        boolean fromLiveProvider = false;

        boolean hasKey() {
            return !TextUtils.isEmpty(apiKey);
        }

        boolean hasModel() {
            return !TextUtils.isEmpty(modelId);
        }

        boolean available() {
            return hasKey() && hasModel();
        }

        boolean isGoogle() {
            return PROTOCOL_GOOGLE.equalsIgnoreCase(protocol);
        }

        String displayName() {
            if (!hasModel()) return "未选择模型 · " + providerLabel;
            return modelLabel + " · " + providerLabel;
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

        ProviderStore.Config live = ProviderStore.active(app, ProviderStore.MODE_LIVE);
        if (live != null) {
            applyLiveProvider(config, live, prefs);
            return config;
        }
        if (ProviderStore.loadState(app, ProviderStore.MODE_LIVE) != null) {
            // Live Provider is configured but no provider is currently enabled:
            // do not silently fall back to the normal LLM provider/key.
            config.providerLabel = PROVIDER_LABEL;
            config.protocol = PROTOCOL_GOOGLE;
            config.modelId = normalizeModel(prefs.getString(PREF_MODEL, ""));
            config.modelLabel = modelLabel(config.modelId);
            return config;
        }

        // Legacy pre-Live-Provider installs: OpenCode Go key + model in live prefs.
        String model = normalizeModel(prefs.getString(PREF_MODEL, ""));
        String explicitKey = clean(prefs.getString(PREF_KEY, ""));
        if (!model.isEmpty() || !explicitKey.isEmpty()) {
            config.providerLabel = LEGACY_PROVIDER_LABEL;
            config.protocol = PROTOCOL_OPENCODE;
            config.modelId = model;
            config.modelLabel = model.isEmpty() ? "" : modelLabel(model);
            config.apiKey = explicitKey;
            config.keySource = explicitKey.isEmpty() ? "" : "live";
        }
        return config;
    }

    private static void applyLiveProvider(Config config, ProviderStore.Config live,
                                          SharedPreferences prefs) {
        config.fromLiveProvider = true;
        String providerName = clean(live.providerName);
        config.providerLabel = providerName.isEmpty() ? PROVIDER_LABEL : providerName;
        String protocol = clean(live.protocol);
        config.protocol = protocol.isEmpty() ? PROTOCOL_GOOGLE : protocol;
        String base = clean(live.baseURL);
        if (base.isEmpty() && PROTOCOL_GOOGLE.equalsIgnoreCase(config.protocol)) {
            base = GOOGLE_BASE_URL;
        }
        config.baseURL = base;
        config.apiKey = clean(live.apiKey);
        config.keySource = config.hasKey() ? "live-provider" : "";

        String providerModel = normalizeModel(live.modelId);
        String prefModel = normalizeModel(prefs.getString(PREF_MODEL, ""));
        String model = providerModel;
        if (!prefModel.isEmpty() && modelCompatible(config.protocol, prefModel)) {
            model = prefModel;
        }
        config.modelId = model;
        String label = modelLabel(model);
        if (label.equals(model) && model.equals(providerModel)) {
            String providerLabelForModel = clean(live.modelName);
            if (!providerLabelForModel.isEmpty()) label = providerLabelForModel;
        }
        config.modelLabel = model.isEmpty() ? "" : label;
    }

    private static boolean modelCompatible(String protocol, String model) {
        if (model == null || model.isEmpty()) return false;
        if (PROTOCOL_GOOGLE.equalsIgnoreCase(protocol)) {
            return model.toLowerCase(Locale.ROOT).startsWith("gemini");
        }
        return true;
    }

    static void saveKey(Context context, String key) {
        if (context == null) return;
        String value = clean(key);
        if (ProviderStore.ensureDefaultLiveState(context, value)) {
            SharedPreferences.Editor editor = prefs(context).edit();
            editor.remove(PREF_KEY);
            editor.apply();
            return;
        }
        SharedPreferences.Editor editor = prefs(context).edit();
        if (value.isEmpty()) editor.remove(PREF_KEY);
        else editor.putString(PREF_KEY, value);
        editor.apply();
    }

    static void setModel(Context context, String modelId) {
        if (context == null) return;
        String value = normalizeModel(modelId);
        SharedPreferences.Editor editor = prefs(context).edit();
        if (value.isEmpty()) editor.remove(PREF_MODEL);
        else editor.putString(PREF_MODEL, value);
        editor.apply();
    }

    static boolean hasKey(Context context) {
        return resolve(context).hasKey();
    }

    static boolean hasModel(Context context) {
        return resolve(context).hasModel();
    }

    /** Preset model ids shown in the HUD picker for the current Live Provider. */
    static String[] presetModelIds(Context context) {
        Config cfg = resolve(context);
        if (cfg.isGoogle()) return GOOGLE_PRESET_MODEL_IDS;
        return PRESET_MODEL_IDS;
    }

    static String modelLabel(String modelId) {
        String id = normalizeModel(modelId);
        if (id.isEmpty()) return "";
        switch (id.toLowerCase(Locale.ROOT)) {
            case "gemini-4-hydrogen":
                return "Gemini 4 Hydrogen";
            case "gemini-4-neon":
                return "Gemini 4 Neon";
            case "gemini-4-carbon":
                return "Gemini 4 Carbon";
            case "gemini-3.5-flash":
                return "Gemini 3.5 Flash";
            case "gemini-3.5-flash-lite":
                return "Gemini 3.5 Flash Lite";
            case "gemini-live-1":
                return "Gemini Live 1";
            case "gemini-live-duplex-1":
                return "Gemini Live Duplex 1";
            case "gemini-4-live":
                return "Gemini 4 Live";
            case "kimi-k3.2-flash":
                return "Kimi K3.2 Flash";
            case "qwen4-max":
                return "Qwen4 Max";
            case "kimi-k3.1-pro":
                return "Kimi K3.1 Pro";
            case "kimi-k3.1-pro-fast":
                return "Kimi K3.1 Pro Fast";
            case "kimi-k3":
                return "Kimi K3";
            case "glm-5.3":
                return "GLM-5.3";
            case "minimax-m3":
                return "MiniMax-M3";
            case "deepseek-v4.1-flash":
                return "DeepSeek V4.1 Flash";
            case "gpt-6-luna":
                return "GPT-6 Luna";
            case "claude-haiku-5-5":
                return "Claude Haiku 5.5";
            default:
                return id;
        }
    }

    static String masking(String key) {
        String value = clean(key);
        if (value.length() <= 8) return value.isEmpty() ? "" : "••••";
        return value.substring(0, 4) + "…" + value.substring(value.length() - 4);
    }

    static String normalizeModel(String value) {
        String model = clean(value);
        if (model.isEmpty() || !model.matches("[A-Za-z0-9._\\-/:]+")) return "";
        return model;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
