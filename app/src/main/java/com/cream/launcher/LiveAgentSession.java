package com.cream.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Central real-time agent for PRISM DIVE. Owns one live session: model turns
 * over {@link LiveModelClient}, continuous screen/AX context, streaming DSL
 * execution with local safety gates, voice barge-in, companion annotations,
 * transcript mirroring and the HUD-facing state.
 *
 * <p>All session state lives on the main thread. Model callbacks arrive on
 * main through {@link LiveModelClient}; the single action worker runs screen
 * control off-main and reports back via main-thread posts.</p>
 */
final class LiveAgentSession {
    private static final String TAG = "PrismLiveSession";

    static final int UI_CONNECTING = 0;
    static final int UI_LISTENING = 1;
    static final int UI_OBSERVING = 2;
    static final int UI_THINKING = 3;
    static final int UI_ACTING = 4;
    static final int UI_APPROVAL = 5;
    static final int UI_PAUSED = 6;
    static final int UI_ERROR = 7;

    private static final int MAX_AUTO_STEPS = 12;
    private static final long PROACTIVE_COOLDOWN_MS = 16_000L;
    private static final long USER_SETTLE_MS = 7_000L;
    private static final long PROACTIVE_STABLE_MS = 3_200L;
    private static final long APPROVAL_TIMEOUT_SECONDS = 30L;

    private static volatile LiveAgentSession current;

    // ------------------------------------------------------------------ statics

    static synchronized LiveAgentSession ensure(Context context) {
        if (current == null) {
            current = new LiveAgentSession(context.getApplicationContext());
        }
        return current;
    }

    @Nullable
    static LiveAgentSession current() {
        return current;
    }

    static boolean isSessionActive() {
        LiveAgentSession s = current;
        return s != null && s.active;
    }

    static void reloadConfigFromPrefs() {
        LiveAgentSession s = current;
        if (s == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) s.reloadConfig();
        else s.main.post(s::reloadConfig);
    }

    static void onAccessibilityConnected() {
        LiveAgentSession s = current;
        if (s != null && s.active) {
            s.main.postDelayed(LiveHudOverlay::onSessionStarted, 260L);
        }
    }

    static void onAccessibilityDisconnected(Context context) {
        LiveAgentSession s = current;
        if (s != null && s.active) {
            s.stopByUser("accessibility_lost");
        } else {
            LiveSessionService.stop(context);
        }
    }

    static void onForegroundPackageChanged(String packageName) {
        LiveAgentSession s = current;
        if (s == null || !s.active || packageName == null) return;
        s.main.post(() -> s.handleForegroundPackage(packageName));
    }

    static void onHumanTouch(String packageName) {
        LiveAgentSession s = current;
        if (s == null || !s.active) return;
        s.main.post(() -> s.handleHumanTouch(packageName));
    }

    static void onScreenInteractive(boolean interactive) {
        LiveAgentSession s = current;
        if (s == null || !s.active) return;
        s.main.post(() -> s.setScreenInteractive(interactive));
    }

    static void onHudPanelChanged(boolean expanded) {
        LiveAgentSession s = current;
        if (s == null || !s.active) return;
        s.main.post(s::updateCapturePolicy);
    }

    private void updateCapturePolicy() {
        if (screen == null) return;
        boolean panelOpen = LiveHudOverlay.isPanelExpanded();
        // Pause polling while an idle panel is open, but keep feeding an in-flight
        // turn so its continuation never waits on a paused capture source.
        boolean paused = !active || ownUiForeground || !screenInteractive
                || (panelOpen && !turnActive && pendingContextGen < 0);
        screen.setCapturePaused(paused);
        screen.setHighFrequency(active && turnActive && !paused);
    }

    private void resetBargeCandidate() {
        bargeCandidateNorm = "";
        bargeCandidateAt = 0L;
    }

    private static int commonPrefixLength(String a, String b) {
        if (a == null || b == null) return 0;
        int limit = Math.min(a.length(), b.length());
        int i = 0;
        while (i < limit && a.charAt(i) == b.charAt(i)) i++;
        return i;
    }

    // ------------------------------------------------------------------ fields

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<String> turnResultLines = new ArrayList<>();
    private final Deque<String> history = new ArrayDeque<>();

    private volatile boolean active;
    private LiveAgentConfig.Config config = new LiveAgentConfig.Config();
    private LiveScreenSource screen;
    private LiveModelClient modelClient;
    private LiveVoiceEngine voice;
    private LiveTts tts;
    private ExecutorService actionExecutor;
    private ExecutorService contextExecutor;
    private AgentRun mirror;
    private String taskId = "";
    private String sessionId = "";
    private boolean titleFromUser = false;

    private volatile int mode = LiveAgentConfig.MODE_DRIVE;
    private boolean annotationsEnabled = true;
    private boolean proactiveEnabled = true;
    private boolean ttsEnabled = false;
    private boolean thinkingEnabled = false;

    private int uiState = UI_CONNECTING;
    private String companionText = "";
    private String userText = "";
    private String partialText = "";
    private String statusDetail = "";
    private String errorText = "";
    private String voiceNotice = "";
    private String latencyLabel = "";
    private String lastTransport = "";
    private long lastTtftMs = -1L;

    private volatile boolean approvalPending;
    private volatile String approvalText = "";
    private volatile boolean approvalDecision;
    private volatile CountDownLatch pendingApprovalLatch;

    private volatile int turnGen;
    private boolean turnActive;
    private boolean turnTerminal;
    private boolean turnDraining;
    private volatile boolean turnProactive;
    private boolean turnContinuation;
    private boolean turnThinkingRequested;
    private boolean turnDone;
    private boolean turnAsked;
    private boolean turnSilent;
    private boolean turnCanceled;
    private boolean actionsAttempted;
    private boolean sawAnyLine;
    private int pendingTasks;
    private int stepCount;
    private int repeatCount;
    private String lastActionSig = "";
    private String lastActionScreenHash = "";
    private String currentUserUtterance = "";
    private String lastSayText = "";
    private String turnContinuationSummary = "";
    private String turnSnapshotId = "";
    private String turnPackage = "";
    private String turnAppLabel = "";
    private int turnFrameGen;
    private String turnScreenHash = "";
    private volatile String lastTypedEid = "";
    private volatile String lastTypedSnapshotId = "";
    private volatile long suppressHumanTouchUntil;
    private boolean openIssuedThisTurn;

    private String foregroundPackage = "";
    private String lastFencePackage = "";
    private volatile long lastPackageChangeAt;
    private long cleanFrameAfter;
    private String lastContextPackage = "";
    private String lastContextApp = "";
    private int lastContextNodes;

    private boolean ownUiForeground;
    private boolean screenInteractive = true;
    private boolean ttsSpeaking;

    private long lastTurnEndAt;
    private long lastProactiveAt;
    private long lastFrameUiNotifyAt;
    private String stableSig = "";
    private long stableSince;
    private String lastProactiveSig = "";
    private boolean bargeInTriggered;
    private String bargeCandidateNorm = "";
    private long bargeCandidateAt;
    private final Runnable bargeResetRunnable = () -> {
        bargeInTriggered = false;
        resetBargeCandidate();
    };

    private static final int MAX_CONTEXT_RETRIES = 22;
    private int pendingContextGen = -1;
    private int pendingContextRetry;
    private int contextInFlightGen = -1;
    private long turnStartedAt;
    private long contextSnapshotMs;
    private long turnContextPreparedAt;
    private int batchActionCount;
    private long lastProactiveEventRevision = -1;
    private long lastProactiveEventAt = -1;
    private final Runnable contextRetryRunnable = () -> {
        if (!active || !turnActive) return;
        int gen = pendingContextGen;
        if (gen == turnGen) sendTurnContext(gen, pendingContextRetry + 1);
    };

    private final Runnable observationLoop = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            try {
                observationTick();
            } catch (Throwable error) {
                Log.w(TAG, "Observation tick failed", error);
            }
            if (active) main.postDelayed(this, 850L);
        }
    };

    private LiveAgentSession(Context app) {
        this.app = app;
        this.taskId = "live-" + System.currentTimeMillis();
    }

    // ------------------------------------------------------------------ lifecycle

    void attachScreenSource(LiveScreenSource source) {
        this.screen = source;
    }

    boolean isRunning() {
        return active;
    }

    /** Called by the foreground service once the screen source is attached. */
    void begin() {
        if (active) return;
        active = true;
        config = LiveAgentConfig.resolve(app);
        loadPreferences();
        sessionId = "prism-live-" + taskId + "-" + UUID();
        actionExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "prism-live-actions");
            t.setDaemon(true);
            return t;
        });
        contextExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "prism-live-context");
            t.setDaemon(true);
            return t;
        });
        modelClient = new LiveModelClient(sessionId);
        if (config.available()) {
            try {
                modelClient.warmUp(config);
            } catch (Throwable ignored) {
            }
        }
        voice = new LiveVoiceEngine(app, voiceCallback);
        tts = new LiveTts(app, ttsCallback);
        companionText = "我在。直接说你要做什么，我会边操作边圈出重点。";
        behaviorIfLocked();
        AgentRuntime runtime = AgentRuntime.get(app);
        mirror = runtime.getOrCreateRun(taskId, "");
        mirror.beginLiveMirror("");
        mirror.appendLiveCompanion(companionText);
        if (!config.hasKey()) {
            errorText = keyMissingMessage();
            statusDetail = keyMissingLabel();
            uiState = UI_ERROR;
        } else if (!config.hasModel()) {
            errorText = noModelMessage();
            statusDetail = "等待选择实时模型";
            uiState = UI_ERROR;
        } else {
            statusDetail = "实时接管 · " + config.modelLabel + " 已就绪";
            uiState = UI_LISTENING;
        }
        latencyLabel = config.available() ? "实时流 · 待命"
                : (config.hasKey() ? "未选择模型" : "未配置 Key");
        lastProactiveAt = System.currentTimeMillis();
        lastTurnEndAt = lastProactiveAt;
        lastProactiveEventRevision = -1;
        lastProactiveEventAt = -1;
        updateCapturePolicy();
        LiveAnnotationOverlay.setVisible(false);
        if (voice != null) {
            voice.start();
        }
        notifyState();
        main.postDelayed(observationLoop, 2600L);
        // If the service attached while an old HUD was not yet visible, try now.
        if (CreamAccessibilityService.get() != null) {
            main.postDelayed(LiveHudOverlay::onSessionStarted, 120L);
        }
    }

    private static String UUID() {
        return java.util.UUID.randomUUID().toString().substring(0, 8);
    }

    private void behaviorIfLocked() {
        try {
            android.app.KeyguardManager km = (android.app.KeyguardManager)
                    app.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                screenInteractive = false;
                ownUiForeground = false;
            }
        } catch (Throwable ignored) {
        }
    }

    private void loadPreferences() {
        android.content.SharedPreferences prefs = LiveAgentConfig.prefs(app);
        mode = prefs.getInt(LiveAgentConfig.PREF_LAST_MODE, LiveAgentConfig.MODE_DRIVE) == LiveAgentConfig.MODE_GUIDE
                ? LiveAgentConfig.MODE_GUIDE : LiveAgentConfig.MODE_DRIVE;
        annotationsEnabled = prefs.getBoolean(LiveAgentConfig.PREF_ANNOTATIONS, true);
        proactiveEnabled = prefs.getBoolean(LiveAgentConfig.PREF_PROACTIVE, true);
        ttsEnabled = prefs.getBoolean(LiveAgentConfig.PREF_TTS, false);
        thinkingEnabled = prefs.getBoolean(LiveAgentConfig.PREF_THINKING, false);
    }

    private void saveMode() {
        LiveAgentConfig.prefs(app).edit().putInt(LiveAgentConfig.PREF_LAST_MODE, mode).apply();
    }

    private void reloadConfig() {
        if (!active) return;
        LiveAgentConfig.Config old = config;
        LiveAgentConfig.Config fresh = LiveAgentConfig.resolve(app);
        boolean oldAvailable = old != null && old.available();
        boolean newAvailable = fresh.available();
        boolean oldHasModel = old != null && old.hasModel();
        String oldKey = old == null ? "" : old.apiKey;
        String oldModel = old == null ? "" : old.modelId;
        boolean keyChanged = oldAvailable && newAvailable && !oldKey.equals(fresh.apiKey);
        boolean modelChanged = old != null && !oldModel.equals(fresh.modelId);
        boolean becameAvailable = newAvailable && !oldAvailable;
        config = fresh;
        if (newAvailable && (becameAvailable || keyChanged || modelChanged)) {
            errorText = "";
            lastTransport = "";
            lastTtftMs = -1L;
            latencyLabel = "实时流 · 待命";
            if (uiState == UI_ERROR) uiState = UI_LISTENING;
            if (modelChanged && oldHasModel) {
                statusDetail = "已切换模型 · " + fresh.modelLabel + " · 听你说";
                companionText = "已切换到 " + fresh.modelLabel + "。";
            } else if (becameAvailable) {
                statusDetail = fresh.modelLabel + " 已接入 " + fresh.providerLabel + " · 听你说";
                companionText = "已接上 " + fresh.modelLabel + "，准备好了。";
            } else {
                statusDetail = "Key 已更新 · " + fresh.modelLabel + " 就绪";
                companionText = "Key 已更新，继续吧。";
            }
            if (keyChanged || modelChanged) {
                if (turnActive || approvalPending) interruptTurnInternal("config_changed", true);
                if (modelClient != null) {
                    try {
                        modelClient.close();
                    } catch (Throwable ignored) {
                    }
                }
                modelClient = new LiveModelClient(sessionId);
                try {
                    modelClient.warmUp(config);
                } catch (Throwable ignored) {
                }
            }
            notifyState();
        } else if (!newAvailable) {
            errorText = !fresh.hasKey() ? keyMissingMessage() : noModelMessage();
            statusDetail = !fresh.hasKey() ? keyMissingLabel() : "等待选择实时模型";
            uiState = UI_ERROR;
            notifyState();
        } else {
            notifyState();
        }
    }

    private static String keyMissingLabel() {
        return "等待填写 Live Provider Key";
    }

    private static String keyMissingMessage() {
        return "Live Provider 未配置 API Key。请在 设置 → Live Provider 中填写 Gemini API Key，或点「填写 Key」粘贴。";
    }

    private static String noModelMessage() {
        return "未选择实时模型。点 HUD 的模型名称选择 Gemini 模型，或在 设置 → Live Provider 中配置支持图片输入的模型。";
    }

    void onServiceDestroyed() {
        if (active) {
            stopInternal("service_destroyed", false, false);
        }
    }

    void failFromService(String message) {
        errorText = message == null ? "实时服务启动失败" : message;
        statusDetail = errorText;
        uiState = UI_ERROR;
        notifyHudOnly();
        stopInternal("service_failed", false, false);
    }

    void forceStopForReplacement() {
        stopInternal("replaced", false, false);
    }

    /** HUD STOP, notification STOP or accessibility loss. */
    void stopByUser(String reason) {
        stopInternal(reason == null ? "user_stop" : reason, true, true);
    }

    private void stopInternal(String reason, boolean requestServiceStop, boolean userStopped) {
        if (!active && current != this) {
            if (requestServiceStop) LiveSessionService.stop(app);
            return;
        }
        boolean wasActive = active;
        active = false;
        main.removeCallbacks(observationLoop);
        main.removeCallbacks(bargeResetRunnable);
        turnGen++;
        int oldGen = turnGen;
        resolveApprovalInternal(false);
        if (modelClient != null) {
            try {
                modelClient.close();
            } catch (Throwable ignored) {
            }
        }
        if (actionExecutor != null) {
            List<Runnable> pending = actionExecutor.shutdownNow();
            if (!pending.isEmpty()) Log.d(TAG, "Dropped queued actions: " + pending.size());
        }
        pendingContextGen = -1;
        contextInFlightGen = -1;
        main.removeCallbacks(contextRetryRunnable);
        if (contextExecutor != null) {
            contextExecutor.shutdownNow();
            contextExecutor = null;
        }
        resetBargeCandidate();
        if (voice != null) {
            try {
                voice.destroy();
            } catch (Throwable ignored) {
            }
        }
        if (tts != null) {
            try {
                tts.shutdown();
            } catch (Throwable ignored) {
            }
        }
        if (screen != null) {
            try {
                screen.stop();
            } catch (Throwable ignored) {
            }
        }
        turnActive = false;
        approvalPending = false;
        approvalText = "";
        pendingTasks = 0;
        if (mirror != null) {
            try {
                mirror.finishLiveMirror(userStopped ? (reason == null ? "stopped" : reason) : "done",
                        companionText);
            } catch (Throwable ignored) {
            }
            mirror = null;
        }
        if (current == this) current = null;
        LiveAnnotationOverlay.clear();
        LiveThoughtOverlay.clear();
        LiveThoughtOverlay.setVisible(false);
        LiveHudOverlay.onSessionEnded();
        if (requestServiceStop) LiveSessionService.stop(app);
        Log.i(TAG, "Live session ended: " + reason + " (wasActive=" + wasActive + ", gen=" + oldGen + ")");
    }

    // ------------------------------------------------------------------ preference UI actions

    int getUiState() {
        return uiState;
    }

    String statusLabel() {
        switch (uiState) {
            case UI_LISTENING: return "正在看屏";
            case UI_OBSERVING: return "陪伴观察中";
            case UI_THINKING: return turnThinkingRequested ? "思考中" : "处理中";
            case UI_ACTING: return "正在操作";
            case UI_APPROVAL: return "等你确认";
            case UI_PAUSED: return "已暂停";
            case UI_ERROR: return needsConfig() ? "待配置" : "连接异常";
            case UI_CONNECTING:
            default: return "连接中";
        }
    }

    /** Capsule text: live status while busy, otherwise the latest companion line. */
    String capsuleLabel() {
        if ((uiState == UI_LISTENING || uiState == UI_PAUSED)
                && companionText != null && !companionText.trim().isEmpty()) {
            return clip(companionText, 26);
        }
        return statusLabel();
    }

    String modelLine() {
        return config == null ? "未选择模型 · Live Provider" : config.displayName();
    }

    String currentModelId() {
        return config == null ? "" : config.modelId;
    }

    private String modelName() {
        return config != null && config.hasModel() ? config.modelLabel : "实时模型";
    }

    private String modelDisplayName() {
        return config != null && config.hasModel() ? config.displayName() : "实时模型";
    }

    int getMode() {
        return mode;
    }

    boolean isAnnotationsEnabled() {
        return annotationsEnabled;
    }

    boolean isProactiveEnabled() {
        return proactiveEnabled;
    }

    boolean isTtsEnabled() {
        return ttsEnabled;
    }

    boolean needsKey() {
        return config == null || !config.hasKey();
    }

    boolean needsConfig() {
        return config == null || !config.available();
    }

    String getUserText() {
        return userText == null ? "" : userText;
    }

    String getCompanionText() {
        return companionText == null ? "" : companionText;
    }

    String getPartialText() {
        return partialText == null ? "" : partialText;
    }

    String getErrorText() {
        return errorText == null ? "" : errorText;
    }

    boolean isApprovalPending() {
        return approvalPending;
    }

    String getApprovalText() {
        return approvalText == null ? "" : approvalText;
    }

    boolean isTurnActive() {
        return turnActive;
    }

    boolean isVoiceActive() {
        return voice != null && voice.isContinuousEnabled();
    }

    String getMicLabel() {
        if (voice == null) return "语音 关";
        if (voice.isFallback()) {
            if (voice.isFallbackRecording()) return "结束录音";
            if (voice.isFallbackTranscribing()) return "识别中…";
            return "点击录音";
        }
        return voice.isContinuousEnabled() ? "语音 开" : "语音 关";
    }

    String detailLine() {
        String d = statusDetail == null ? "" : statusDetail;
        if (approvalPending && approvalText != null && !approvalText.isEmpty()) {
            d = "等待确认：" + approvalText;
        } else if (voiceNotice != null && !voiceNotice.isEmpty()) {
            d = d.isEmpty() ? voiceNotice : d + " · " + voiceNotice;
        }
        return d;
    }

    String latencyLabel() {
        if (config == null || !config.available()) {
            return config != null && config.hasKey() ? "未选择模型" : "未配置 Key";
        }
        if (lastTtftMs >= 0L) {
            String transport = lastTransport.isEmpty() ? "WS" : lastTransport;
            return transport + " · 首字 " + String.format(Locale.ROOT, "%.2fs", lastTtftMs / 1000f);
        }
        if (turnActive && uiState == UI_THINKING) return "等待首字…";
        return "实时流 · 待命";
    }

    String contextLine() {
        String pkg = foregroundPackage == null ? "" : foregroundPackage;
        if (pkg.isEmpty()) pkg = lastContextPackage == null ? "" : lastContextPackage;
        boolean sameAsContext = pkg.equals(lastContextPackage);
        String label = sameAsContext && lastContextApp != null && !lastContextApp.isEmpty()
                ? lastContextApp : pkg;
        if (label == null || label.isEmpty()) label = "等待画面";
        StringBuilder sb = new StringBuilder(label);
        LiveScreenSource.Frame frame = screen == null ? null : screen.latest();
        if (frame != null) {
            sb.append(" · 画面 ").append(Math.min(9999L, frame.ageMs())).append("ms");
        } else {
            sb.append(" · 等待首帧");
        }
        if (sameAsContext && lastContextNodes > 0) sb.append(" · ").append(lastContextNodes).append(" 节点");
        if (LiveSafety.isSensitivePackage(pkg)) sb.append(" · 敏感界面仅陪伴");
        if (frame != null && frame.dark) sb.append(" · 画面不可见");
        return sb.toString();
    }

    void setMode(int newMode) {
        mode = newMode == LiveAgentConfig.MODE_GUIDE
                ? LiveAgentConfig.MODE_GUIDE : LiveAgentConfig.MODE_DRIVE;
        saveMode();
        statusDetail = mode == LiveAgentConfig.MODE_GUIDE
                ? "讲解模式 · 只注释和讲解，不直接操作"
                : "操控模式 · 直接操作 + 陪伴注释";
        notifyState();
    }

    void toggleAnnotations() {
        annotationsEnabled = !annotationsEnabled;
        LiveAgentConfig.prefs(app).edit().putBoolean(LiveAgentConfig.PREF_ANNOTATIONS, annotationsEnabled).apply();
        if (!annotationsEnabled) LiveAnnotationOverlay.clear();
        statusDetail = annotationsEnabled ? "陪伴注释已开启" : "陪伴注释已关闭";
        notifyState();
    }

    void toggleProactive() {
        proactiveEnabled = !proactiveEnabled;
        LiveAgentConfig.prefs(app).edit().putBoolean(LiveAgentConfig.PREF_PROACTIVE, proactiveEnabled).apply();
        if (proactiveEnabled) {
            stableSig = "";
            lastProactiveSig = "";
        }
        statusDetail = proactiveEnabled ? "主动陪伴已开启" : "主动陪伴已关闭";
        notifyState();
    }

    void toggleTts() {
        ttsEnabled = !ttsEnabled;
        LiveAgentConfig.prefs(app).edit().putBoolean(LiveAgentConfig.PREF_TTS, ttsEnabled).apply();
        if (!ttsEnabled && tts != null) tts.stop();
        if (ttsEnabled && tts != null) tts.speak("语音回复已开启。");
        notifyState();
    }

    boolean isThinkingEnabled() {
        return thinkingEnabled;
    }

    void toggleThinking() {
        thinkingEnabled = !thinkingEnabled;
        LiveAgentConfig.prefs(app).edit().putBoolean(LiveAgentConfig.PREF_THINKING, thinkingEnabled).apply();
        if (!thinkingEnabled) {
            LiveThoughtOverlay.clear();
            companionText = "好，思考内容默认不显示了。";
            statusDetail = "思考过程已隐藏";
        } else {
            companionText = "思考过程会实时打在屏幕上。";
            statusDetail = "思考 ON · 下一轮请求开始把思考流式打到屏幕上（速度会慢一些）";
        }
        remember("棱跃: " + companionText);
        if (mirror != null) mirror.appendLiveCompanion(companionText);
        notifyState();
    }

    void onMicButtonPressed() {
        if (voice != null) voice.onMicButtonPressed();
        main.postDelayed(this::notifyHudOnly, 80L);
    }

    /** The expanded HUD panel was collapsed, so the next capture should prefer a panel-free frame. */
    void markHudCollapsedForCleanFrame() {
        cleanFrameAfter = System.currentTimeMillis();
    }

    void submitText(String raw) {
        final String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) return;
        main.post(() -> handleUserInput(text, "text"));
    }

    void interruptByUser(String reason) {
        main.post(() -> {
            if (!active) return;
            if (turnActive || approvalPending) {
                interruptTurnInternal(reason == null ? "user_interrupt" : reason, true);
                statusDetail = "已打断当前任务 · 听你说";
            } else {
                statusDetail = "我停着，直接说下一步。";
            }
            notifyState();
        });
    }

    void approve(boolean allow) {
        main.post(() -> {
            if (!approvalPending) return;
            approvalDecision = allow;
            approvalPending = false;
            approvalText = "";
            CountDownLatch latch = pendingApprovalLatch;
            if (latch != null) latch.countDown();
            if (allow) {
                uiState = UI_ACTING;
                statusDetail = "已允许 · 继续执行";
            } else {
                uiState = turnActive ? UI_ACTING : UI_LISTENING;
                statusDetail = "已取消这一步";
            }
            notifyState();
        });
    }

    // ------------------------------------------------------------------ foreground / lock / touch

    private void handleForegroundPackage(String pkg) {
        if (!active || pkg == null) return;
        String name = pkg.trim();
        if (name.isEmpty() || name.equals(app.getPackageName())
                || "com.android.systemui".equals(name) || "android".equals(name)) {
            return;
        }
        if (!name.equals(foregroundPackage)) {
            boolean hadPrevious = foregroundPackage != null && !foregroundPackage.isEmpty();
            if (hadPrevious) lastPackageChangeAt = System.currentTimeMillis();
            foregroundPackage = name;
            LiveAnnotationOverlay.clear();
            if (screen != null) screen.invalidateFence();
            lastFencePackage = name;
        }
    }

    private void applyOwnUiForeground(boolean own) {
        if (ownUiForeground == own) return;
        ownUiForeground = own;
        if (!active) return;
        updateCapturePolicy();
        if (own) {
            if (turnActive || approvalPending) {
                interruptTurnInternal("own_ui", false);
            }
            if (tts != null) tts.stop();
            if (voice != null) voice.setPaused(true);
            uiState = UI_PAUSED;
            statusDetail = "已暂停 · 回到其他应用后继续";
            lastTurnEndAt = System.currentTimeMillis();
            LiveAnnotationOverlay.setVisible(false);
            LiveSessionService.updateStatus(statusLabel());
        } else {
            stableSig = "";
            stableSince = 0L;
            lastProactiveEventRevision = -1;
            lastProactiveEventAt = -1;
            if (voice != null) voice.setPaused(ttsSpeaking || !screenInteractive);
            if (screenInteractive) {
                uiState = UI_LISTENING;
                statusDetail = "实时接管已恢复 · 听你说";
                LiveAnnotationOverlay.setVisible(annotationsEnabled);
                lastTurnEndAt = System.currentTimeMillis();
            }
            notifyState();
        }
    }

    static void setOwnUiForeground(boolean own) {
        LiveAgentSession s = current;
        if (s != null) s.main.post(() -> s.applyOwnUiForeground(own));
    }

    private void setScreenInteractive(boolean interactive) {
        screenInteractive = interactive;
        if (!active) return;
        updateCapturePolicy();
        if (!interactive) {
            if (tts != null) tts.stop();
            if (voice != null) voice.setPaused(true);
            if (turnActive || approvalPending) interruptTurnInternal("screen_off", false);
            uiState = UI_PAUSED;
            statusDetail = "屏幕已锁定 · 实时接管暂停";
            lastTurnEndAt = System.currentTimeMillis();
            LiveSessionService.updateStatus(statusLabel());
        } else {
            stableSig = "";
            stableSince = 0L;
            lastProactiveEventRevision = -1;
            lastProactiveEventAt = -1;
            if (voice != null) voice.setPaused(ttsSpeaking || ownUiForeground);
            if (!ownUiForeground) {
                uiState = UI_LISTENING;
                statusDetail = "实时接管已恢复 · 听你说";
                lastTurnEndAt = System.currentTimeMillis();
                notifyState();
            }
        }
    }

    private void handleHumanTouch(String pkg) {
        if (!active || ownUiForeground) return;
        if (SystemClock.uptimeMillis() < suppressHumanTouchUntil) return;
        // While the HUD panel is open the user is interacting with our own controls
        // (approval buttons, input, chips); don't misread those touches as taking over.
        if (LiveHudOverlay.isPanelExpanded()) return;
        if (!turnActive && !approvalPending) return;
        interruptTurnInternal("human_touch", true);
        companionText = "你接管了，我先停下。";
        statusDetail = "你接管了 · 继续用语音告诉我";
        remember("棱跃: 你接管了，我先停下。");
        if (mirror != null) mirror.appendLiveCompanion(companionText);
        notifyState();
    }

    // ------------------------------------------------------------------ voice / TTS callbacks

    private final LiveVoiceEngine.Callback voiceCallback = new LiveVoiceEngine.Callback() {
        @Override
        public void onVoiceState(boolean listening, String label) {
            main.post(() -> {
                if (!active) return;
                if (label != null && (label.contains("暂停") || label.contains("未授权"))) {
                    statusDetail = label;
                }
                notifyHudOnly();
            });
        }

        @Override
        public void onPartial(String text) {
            main.post(() -> {
                if (!active) return;
                partialText = text == null ? "" : text.trim();
                if (partialText.isEmpty()) {
                    notifyHudOnly();
                    return;
                }
                main.removeCallbacks(bargeResetRunnable);
                main.postDelayed(bargeResetRunnable, 3200L);
                if (turnActive && !bargeInTriggered && !ownUiForeground) {
                    String norm = LiveSafety.normalizePhrase(partialText);
                    boolean stop = LiveSafety.isStopWord(partialText);
                    boolean commit = stop;
                    long now = SystemClock.uptimeMillis();
                    if (!stop && norm.length() >= 2) {
                        if (bargeCandidateNorm.isEmpty()) {
                            bargeCandidateNorm = norm;
                            bargeCandidateAt = now;
                        } else if (!norm.equals(bargeCandidateNorm)) {
                            long elapsed = now - bargeCandidateAt;
                            boolean consistent = norm.startsWith(bargeCandidateNorm)
                                    || bargeCandidateNorm.startsWith(norm)
                                    || commonPrefixLength(norm, bargeCandidateNorm) >= 2;
                            // Require two consistent partial updates (or a stop
                            // word) so a single spurious background partial does
                            // not cancel an in-flight turn.
                            if (consistent && elapsed >= 90L && norm.length() >= 2) {
                                commit = true;
                            } else if (!consistent) {
                                bargeCandidateNorm = norm;
                                bargeCandidateAt = now;
                            }
                        }
                    } else if (norm.isEmpty()) {
                        resetBargeCandidate();
                    }
                    if (commit) {
                        resetBargeCandidate();
                        bargeInTriggered = true;
                        interruptTurnInternal("voice_barge_in", true);
                        statusDetail = "听到你说话了 · 我在听";
                    }
                }
                notifyHudOnly();
            });
        }

        @Override
        public void onUtterance(String text) {
            main.post(() -> {
                if (!active) return;
                partialText = "";
                bargeInTriggered = false;
                resetBargeCandidate();
                main.removeCallbacks(bargeResetRunnable);
                if (ownUiForeground) return;
                handleUserInput(text, "voice");
            });
        }

        @Override
        public void onVoiceError(String message) {
            main.post(() -> {
                if (!active) return;
                voiceNotice = message == null ? "" : message;
                notifyHudOnly();
            });
        }

        @Override
        public void onFallbackState(boolean recording, boolean transcribing) {
            main.post(() -> {
                if (!active) return;
                if (recording) {
                    partialText = "";
                    if (turnActive || approvalPending) {
                        interruptTurnInternal("voice_barge_in", true);
                    }
                    statusDetail = "正在录音 · 再点一次麦克风结束";
                } else if (transcribing) {
                    statusDetail = "正在识别语音…";
                }
                notifyHudOnly();
            });
        }
    };

    private final LiveTts.Listener ttsCallback = speaking -> main.post(() -> {
        if (!active) return;
        ttsSpeaking = speaking;
        if (voice != null) voice.setPaused(speaking || !screenInteractive || ownUiForeground);
    });

    // ------------------------------------------------------------------ input handling

    private void handleUserInput(String raw, String source) {
        if (!active) return;
        resetBargeCandidate();
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) return;
        // Approval can be answered naturally by voice or text.
        if (approvalPending) {
            if (LiveSafety.isAllowWord(text)) {
                approve(true);
                return;
            }
            if (LiveSafety.isCancelWord(text)) {
                approve(false);
                return;
            }
            // Anything else supersedes the pending approval.
            approve(false);
        }
        if (LiveSafety.isStopWord(text)) {
            boolean did = turnActive || ttsSpeaking;
            if (turnActive || approvalPending) interruptTurnInternal("voice_stop", true);
            if (tts != null) tts.stop();
            companionText = "好，停下了。";
            statusDetail = did ? "已停下 · 听你说" : "我停着，听你说。";
            if (!did) statusDetail = "我停着，听你说。";
            uiState = screenInteractive && !ownUiForeground ? UI_LISTENING : UI_PAUSED;
            remember("棱跃: 好，停下了。");
            if (mirror != null) mirror.appendLiveCompanion(companionText);
            notifyState();
            return;
        }
        voiceNotice = "";
        errorText = "";
        // L0 local commands (back/home/scroll/open app) work even without a model key.
        if (tryLocalCommand(text)) return;
        if (!config.available()) reloadConfig();
        if (!config.available()) {
            userText = text;
            if (!config.hasKey()) {
                errorText = keyMissingMessage();
                statusDetail = keyMissingLabel();
                companionText = "先点「填写 Key」接入 Live Provider，我马上就能开始。";
            } else {
                errorText = noModelMessage();
                statusDetail = "等待选择实时模型";
                companionText = "先点一下顶部的模型名称选一个模型，我马上就能开始。";
            }
            uiState = UI_ERROR;
            notifyState();
            return;
        }

        if (turnActive || approvalPending) interruptTurnInternal("new_request", true);
        addUserUtterance(text);
        turnResultLines.clear();
        stepCount = 0;
        repeatCount = 0;
        lastActionSig = "";
        lastActionScreenHash = "";
        lastTypedEid = "";
        lastTypedSnapshotId = "";
        currentUserUtterance = text;
        turnProactive = false;
        LiveAnnotationOverlay.clear();
        lastProactiveSig = "";
        stableSig = "";
        startModelTurn(false, false, "");
    }

    private void addUserUtterance(String text) {
        userText = text;
        partialText = "";
        voiceNotice = "";
        errorText = "";
        remember("用户: " + clip(text, 90));
        if (mirror != null) {
            mirror.appendLiveUser(text);
            if (!titleFromUser) {
                titleFromUser = true;
                mirror.retitle(HistoryLabels.prefix("【实时】", clip(text.replace('\n', ' '), 28), "实时接管"));
            }
        }
        statusDetail = "正在理解你的请求…";
    }

    private boolean tryLocalCommand(String raw) {
        String text = raw.replaceAll("[。.!！?？~～]+$", "").trim();
        String compact = text.replace(" ", "");
        String normalized = compact.toLowerCase(Locale.ROOT);
        String key = null;
        String dir = null;
        if (normalized.matches("返回|后退|返回上一页|back")) {
            key = "back";
        } else if (normalized.matches("回桌面|回到桌面|主页|桌面|home")) {
            key = "home";
        } else if (normalized.matches("最近任务|多任务|任务视图|recents")) {
            key = "recents";
        } else if (normalized.matches("通知栏|下拉通知栏|打开通知栏|通知|notifications")) {
            key = "notifications";
        } else if (normalized.matches("下一页|往下翻|往下翻页|下翻|上滑|往上滑")) {
            dir = "down";
        } else if (normalized.matches("上一页|往上翻|往上翻页|上翻|下滑|往下滑")) {
            dir = "up";
        }
        if (key != null || dir != null) {
            if (turnActive || approvalPending) interruptTurnInternal("local_command", true);
            addUserUtterance(text);
            final String pk = key;
            final String pd = dir;
            CreamAccessibilityService svc = CreamAccessibilityService.get();
            boolean ok = false;
            String summary;
            if (svc != null) {
                suppressHumanTouchUntil = SystemClock.uptimeMillis() + 1100L;
                try {
                    if (pk != null) {
                        ok = svc.callOnMain(() -> svc.pressKey(pk), 2500);
                        summary = ok ? keyLabel(pk) : "无法" + keyLabel(pk);
                    } else {
                        ok = svc.callOnMain(() -> svc.scroll(pd, ""), 2500);
                        summary = ok ? ("down".equals(pd) ? "向下滚动" : "向上滚动") : "无法滚动";
                    }
                } catch (Throwable error) {
                    ok = false;
                    summary = "操作失败";
                }
            } else {
                summary = "无障碍服务未连接";
            }
            statusDetail = summary + " · 本地即时执行";
            companionText = summary + "。";
            remember("动作: " + summary);
            remember("棱跃: " + companionText);
            if (mirror != null) {
                mirror.appendLiveAction(pk != null ? "press_key" : "scroll",
                        "{\"local\":true}", "{\"ok\":" + ok + "}", summary, !ok);
                mirror.appendLiveCompanion(companionText);
            }
            uiState = config.available() ? UI_LISTENING : UI_ERROR;
            lastTurnEndAt = System.currentTimeMillis();
            lastProactiveAt = lastTurnEndAt;
            lastProactiveSig = "";
            stableSig = "";
            notifyState();
            return true;
        }
        if (compact.matches("打开.+") || compact.matches("启动.+")) {
            String query = compact.startsWith("打开") ? compact.substring(2) : compact.substring(2);
            if (query.isEmpty() || query.length() > 24) return false;
            LaunchOutcome outcome = launchAppByNameOrPackage(query);
            if (outcome == null) return false;
            if (turnActive || approvalPending) interruptTurnInternal("local_command", true);
            addUserUtterance(text);
            statusDetail = "已打开 " + outcome.label + " · 本地即时执行";
            companionText = "打开了" + outcome.label + "。";
            remember("动作: 打开 " + outcome.label);
            remember("棱跃: " + companionText);
            if (mirror != null) {
                mirror.appendLiveAction("open", "{\"local\":true,\"app\":\"" + escape(outcome.label) + "\"}",
                        "{\"ok\":true}", "已打开 " + outcome.label, false);
                mirror.appendLiveCompanion(companionText);
            }
            if (screen != null) screen.invalidateFence();
            lastFencePackage = "";
            foregroundPackage = outcome.packageName == null ? foregroundPackage : outcome.packageName;
            lastPackageChangeAt = System.currentTimeMillis();
            LiveAnnotationOverlay.clear();
            uiState = config.available() ? UI_LISTENING : UI_ERROR;
            lastTurnEndAt = System.currentTimeMillis();
            lastProactiveAt = lastTurnEndAt;
            lastProactiveSig = "";
            stableSig = "";
            notifyState();
            return true;
        }
        return false;
    }

    private static String keyLabel(String key) {
        switch (key) {
            case "back": return "返回上一页";
            case "home": return "回到桌面";
            case "recents": return "打开最近任务";
            case "notifications": return "打开通知栏";
            default: return key;
        }
    }

    // ------------------------------------------------------------------ model turn lifecycle

    private void startModelTurn(boolean proactive, boolean continuation, String continuationSummary) {
        if (!active || ownUiForeground || !screenInteractive) {
            uiState = ownUiForeground || !screenInteractive ? UI_PAUSED : UI_ERROR;
            notifyState();
            return;
        }
        reloadConfig();
        if (!config.available()) {
            uiState = UI_ERROR;
            errorText = !config.hasKey() ? keyMissingMessage() : noModelMessage();
            statusDetail = !config.hasKey() ? keyMissingLabel() : "等待选择实时模型";
            notifyState();
            return;
        }
        if (turnActive) {
            turnGen++;
            turnActive = false;
        }
        if (!proactive) {
            // Keep the agent's view of the app clear: when a turn starts from the
            // expanded HUD panel, collapse it and wait for a panel-free frame.
            LiveHudOverlay.collapsePanelForTurn();
        }
        boolean askThinking = thinkingEnabled && !proactive;
        turnThinkingRequested = askThinking;
        LiveThoughtOverlay.beginTurn(askThinking);
        int gen = ++turnGen;
        turnActive = true;
        turnTerminal = false;
        turnDraining = false;
        turnProactive = proactive;
        turnContinuation = continuation;
        turnDone = false;
        turnAsked = false;
        turnSilent = false;
        turnCanceled = false;
        actionsAttempted = false;
        sawAnyLine = false;
        pendingTasks = 0;
        batchActionCount = 0;
        lastSayText = "";
        guideNoticeShown = false;
        sensitiveNoticeShown = false;
        openIssuedThisTurn = false;
        pendingContextGen = -1;
        pendingContextRetry = 0;
        main.removeCallbacks(contextRetryRunnable);
        turnStartedAt = SystemClock.uptimeMillis();
        contextSnapshotMs = 0L;
        turnContextPreparedAt = 0L;
        turnContinuationSummary = continuationSummary == null ? "" : continuationSummary;
        if (!continuation) turnResultLines.clear();
        if (proactive) {
            lastProactiveAt = System.currentTimeMillis();
            lastProactiveSig = stableSig;
            uiState = UI_OBSERVING;
            statusDetail = "陪伴观察中…";
        } else {
            uiState = UI_THINKING;
            statusDetail = continuation ? "查看操作结果…" : "正在理解你的请求…";
        }
        lastTransport = "";
        lastTtftMs = -1L;
        updateCapturePolicy();
        Log.i(TAG, "turn gen=" + gen + " proactive=" + proactive + " continuation=" + continuation
                + " thinking=" + askThinking + " mode=" + mode);
        notifyState();
        sendTurnContext(gen, 0);
    }

    private void sendTurnContext(int gen, int frameRetry) {
        if (!active || gen != turnGen || !turnActive) return;
        if (contextInFlightGen == gen) return;
        CreamAccessibilityService svc = CreamAccessibilityService.get();
        if (svc == null) {
            failTurn(gen, "无障碍服务未连接，无法读取屏幕。");
            return;
        }
        final long cleanAfter = cleanFrameAfter;
        LiveScreenSource.Frame frame = screen == null ? null : screen.latest();
        int screenGen = screen == null ? 0 : screen.generation();
        long changedAt = lastPackageChangeAt;
        boolean frameFreshAfterChange = frame != null
                && (changedAt == 0L || frame.capturedAt >= changedAt - 80L);
        // If the HUD panel was open just before this turn, prefer waiting a few
        // hundred ms for a panel-free frame so the model sees the real app.
        boolean cleanPending = cleanAfter > 0L && (frame == null || frame.capturedAt < cleanAfter - 15L);
        boolean framePending = screen != null
                && (frame == null || (frame.generation != screenGen && !frameFreshAfterChange) || cleanPending);
        int maxFrameRetries = screen != null && screen.isAccessibilityMode() ? MAX_CONTEXT_RETRIES : 8;
        if (framePending && frameRetry < maxFrameRetries) {
            pendingContextGen = gen;
            pendingContextRetry = frameRetry;
            if (screen != null) screen.requestCaptureNow(true);
            main.removeCallbacks(contextRetryRunnable);
            main.postDelayed(contextRetryRunnable, 230L);
            return;
        }
        pendingContextGen = -1;
        main.removeCallbacks(contextRetryRunnable);
        cleanFrameAfter = 0L;
        final CreamAccessibilityService serviceRef = svc;
        final int maxNodes = turnProactive ? 64 : 120;
        final long submitAt = SystemClock.uptimeMillis();
        contextInFlightGen = gen;
        ExecutorService executor = contextExecutor;
        if (executor == null) return;
        try {
            executor.execute(() -> {
                CreamAccessibilityService.Snapshot snapshot = null;
                Throwable failure = null;
                try {
                    snapshot = serviceRef.snapshot(maxNodes);
                } catch (Throwable error) {
                    failure = error;
                }
                final CreamAccessibilityService.Snapshot built = snapshot;
                final Throwable snapshotFailure = failure;
                final long elapsed = SystemClock.uptimeMillis() - submitAt;
                main.post(() -> {
                    if (contextInFlightGen == gen) contextInFlightGen = -1;
                    if (!active || gen != turnGen || !turnActive) return;
                    if (snapshotFailure != null) {
                        failTurn(gen, "读取屏幕失败：" + shortMessage(snapshotFailure));
                        return;
                    }
                    contextSnapshotMs = elapsed;
                    onTurnSnapshotReady(gen, built);
                });
            });
        } catch (Throwable error) {
            if (contextInFlightGen == gen) contextInFlightGen = -1;
            failTurn(gen, "无法准备屏幕上下文");
        }
    }

    private void onTurnSnapshotReady(int gen,
                                     @Nullable CreamAccessibilityService.Snapshot snapshot) {
        if (!active || gen != turnGen || !turnActive) return;
        if (snapshot == null || snapshot.hidden) {
            failTurn(gen, "当前没有可读取的窗口。");
            return;
        }
        String pkg = snapshot.packageName == null ? "" : snapshot.packageName;
        if (pkg.equals(app.getPackageName())) {
            // User returned to PRISM DIVE: pause rather than act on our own UI.
            interruptTurnInternal("own_ui", false);
            uiState = UI_PAUSED;
            statusDetail = "已暂停 · 回到其他应用后继续";
            notifyState();
            return;
        }
        if ("com.android.systemui".equals(pkg) || "android".equals(pkg)) {
            failTurn(gen, "当前是系统界面，先等你回到应用。");
            return;
        }
        if (LiveAgentSession.current() == null) return; // session ended while capturing
        long changedAt = lastPackageChangeAt;
        turnSnapshotId = snapshot.id;
        turnPackage = pkg;
        turnAppLabel = snapshot.appLabel == null || snapshot.appLabel.isEmpty() ? pkg : snapshot.appLabel;
        foregroundPackage = pkg;
        lastContextPackage = pkg;
        lastContextApp = turnAppLabel;
        lastContextNodes = snapshot.nodesUseful;
        // Foreground package-change events already advanced the fence; only record
        // the package here so a static first frame is not invalidated needlessly.
        if (!pkg.isEmpty()) lastFencePackage = pkg;
        LiveScreenSource.Frame usableFrame = screen == null ? null : screen.latest();
        int genFence = screen == null ? 0 : screen.generation();
        turnFrameGen = genFence;
        turnScreenHash = snapshot.outlineHash + "|" + genFence + "|" + (turnProactive ? "p" : "u");
        boolean allowControl = mode == LiveAgentConfig.MODE_DRIVE && !turnProactive
                && !LiveSafety.isSensitivePackage(pkg) && screenInteractive;
        byte[] jpeg = null;
        String frameNote = "";
        if (usableFrame != null) {
            boolean freshAfterChange = changedAt == 0L || usableFrame.capturedAt >= changedAt - 80L;
            if ((usableFrame.generation == genFence || freshAfterChange) && !usableFrame.dark) {
                jpeg = usableFrame.jpeg;
            } else if (usableFrame.dark) {
                frameNote = "画面不可用（可能是 FLAG_SECURE 或刚切屏），请优先参考无障碍树并使用 eid 操作。";
            } else {
                frameNote = "画面正在更新，以无障碍树为准。";
            }
        } else {
            frameNote = "暂时没有屏幕画面，只有无障碍树。";
        }
        String prompt = buildPrompt(snapshot, allowControl, frameNote);
        turnContextPreparedAt = SystemClock.uptimeMillis();
        Log.i(TAG, "context gen=" + gen + " snapshotMs=" + contextSnapshotMs
                + " prepMs=" + Math.max(0L, turnContextPreparedAt - turnStartedAt - contextSnapshotMs)
                + " frameAgeMs=" + (usableFrame == null ? -1L : usableFrame.ageMs())
                + " jpegBytes=" + (jpeg == null ? 0 : jpeg.length)
                + " nodes=" + snapshot.nodesUseful + " promptChars=" + prompt.length());
        final boolean capturedThinking = turnThinkingRequested;
        int maxTokens = turnProactive ? 180 : (capturedThinking ? 4096 : 900);
        final int capturedGen = gen;
        final boolean capturedProactive = turnProactive;
        final boolean capturedContinuation = turnContinuation;
        final String instructions = buildLiveInstructions();
        LiveAgentConfig.Config cfg = config;
        if (uiState == UI_OBSERVING) statusDetail = "陪伴观察中…";
        else if (capturedThinking) {
            statusDetail = "正在思考（实时打在屏幕上）…";
        } else {
            statusDetail = capturedContinuation ? "查看操作结果…" : "正在理解你的请求…";
        }
        modelClient.startTurn(cfg, instructions, prompt, jpeg, maxTokens, capturedThinking,
                new LiveModelClient.Callback() {
            @Override
            public void onLine(String line) {
                main.post(() -> {
                    if (!active || capturedGen != turnGen || !turnActive) return;
                    handleModelLine(capturedGen, line, capturedProactive, capturedContinuation);
                });
            }

            @Override
            public void onThought(String delta) {
                main.post(() -> {
                    if (!active || capturedGen != turnGen || !turnActive) return;
                    LiveThoughtOverlay.appendThought(delta);
                });
            }

            @Override
            public void onFirstToken(long ttftMs, String transport) {
                main.post(() -> {
                    if (!active || capturedGen != turnGen || !turnActive) return;
                    lastTtftMs = ttftMs;
                    lastTransport = transport == null ? "" : transport;
                    latencyLabel = latencyLabel();
                    statusDetail = capturedProactive ? "陪伴观察中…"
                            : (capturedContinuation ? "正在继续操作…" : "正在组织回应…");
                    Log.i(TAG, "latency gen=" + capturedGen + " ttftMs=" + ttftMs
                            + " turnToFirstTokenMs=" + (SystemClock.uptimeMillis() - turnStartedAt)
                            + " contextMs=" + contextSnapshotMs);
                    notifyHudOnly();
                });
            }

            @Override
            public void onTerminal(boolean ok, boolean interrupted, String error, String transport, long ttftMs) {
                main.post(() -> {
                    if (!active || capturedGen != turnGen) return;
                    onModelTerminal(capturedGen, ok, interrupted, error, transport, ttftMs);
                });
            }
        });
    }

    private String buildPrompt(CreamAccessibilityService.Snapshot snapshot, boolean allowControl, String frameNote) {
        StringBuilder sb = new StringBuilder();
        sb.append("【屏幕】").append(turnAppLabel).append(" (").append(turnPackage).append(") · ")
                .append(snapshot.width).append("x").append(snapshot.height)
                .append(" · 模式=").append(turnProactive ? "主动观察（禁止操控）"
                        : (mode == LiveAgentConfig.MODE_GUIDE ? "讲解（禁止操控）" : "直接操控+陪伴注释"))
                .append(allowControl ? "" : " · 控制已禁用").append("\n");
        boolean sensitive = LiveSafety.isSensitivePackage(turnPackage);
        if (sensitive) sb.append("【敏感界面】这是银行/支付/密码类敏感界面，禁止任何控制命令，只允许 say 与标注。\n");
        if (!frameNote.isEmpty()) sb.append("【画面说明】").append(frameNote).append("\n");
        sb.append("【无障碍树（eid 仅本轮有效）】\n");
        String outline = snapshot.outline == null ? "" : snapshot.outline;
        int maxOutline = turnProactive ? 2800 : (turnContinuation ? 3600 : 4800);
        if (outline.length() > maxOutline) outline = outline.substring(0, maxOutline) + "\n…(已截断)";
        sb.append(outline).append("\n");
        if (!history.isEmpty()) {
            sb.append("【最近脉络】\n");
            int historyLimit = turnContinuation ? 4 : 8;
            int count = 0;
            int total = history.size();
            for (String line : history) {
                if (count++ < Math.max(0, total - historyLimit)) continue;
                sb.append(line).append("\n");
            }
        }
        if (turnProactive) {
            sb.append("【主动观察】用户停在这个界面，没有发出请求。只在确实能帮上忙时，输出一句很短的 say + 1–2 个标注；禁止任何控制命令；如果只是普通切换或没有值得提示的，只输出 silent。\n");
        } else if (turnContinuation) {
            if (currentUserUtterance != null && !currentUserUtterance.isEmpty()) {
                sb.append("【原始请求】").append(currentUserUtterance).append("\n");
            }
            sb.append("【系统续行】上一轮命令与结果：\n");
            String summary = turnContinuationSummary == null || turnContinuationSummary.isEmpty()
                    ? "（无）" : turnContinuationSummary;
            if (summary.length() > 1200) summary = summary.substring(0, 1200) + "…";
            sb.append(summary).append("\n");
            sb.append("请基于刷新后的最新画面判断下一步；若已完成，输出 say（可选）+ done。不要重复刚才已成功的动作。\n");
        } else {
            sb.append("【用户请求】").append(currentUserUtterance == null ? "" : currentUserUtterance).append("\n");
        }
        return sb.toString();
    }

    private void failTurn(int gen, String message) {
        if (gen != turnGen) return;
        errorText = message;
        statusDetail = message;
        uiState = UI_ERROR;
        turnActive = false;
        turnTerminal = true;
        pendingContextGen = -1;
        main.removeCallbacks(contextRetryRunnable);
        LiveThoughtOverlay.finishTurn();
        lastTurnEndAt = System.currentTimeMillis();
        updateCapturePolicy();
        notifyState();
        main.postDelayed(() -> {
            if (active && !turnActive && uiState == UI_ERROR && !needsConfig()) {
                uiState = UI_LISTENING;
                notifyState();
            }
        }, 3600L);
    }

    // ------------------------------------------------------------------ model line handling

    private void handleModelLine(int gen, String line, boolean proactive, boolean continuation) {
        if (gen != turnGen || !turnActive) return;
        LiveDsl.Action action = LiveDsl.parseLine(line);
        if (action == null) return;
        sawAnyLine = true;
        switch (action.kind) {
            case LiveDsl.SAY:
                applyCompanionSay(gen, action.text, false);
                break;
            case LiveDsl.DONE:
                turnDone = true;
                if (action.text != null && !action.text.trim().isEmpty()) {
                    applyCompanionSay(gen, action.text, true);
                }
                break;
            case LiveDsl.ASK:
                turnAsked = true;
                if (action.text != null && !action.text.trim().isEmpty()) {
                    applyCompanionSay(gen, action.text, true);
                }
                statusDetail = "等你回答…";
                break;
            case LiveDsl.SILENT:
                turnSilent = true;
                turnDone = true;
                break;
            case LiveDsl.MODE:
                if (!proactive && action.text != null) {
                    int next = "guide".equals(action.text) ? LiveAgentConfig.MODE_GUIDE : LiveAgentConfig.MODE_DRIVE;
                    if (next != mode) setMode(next);
                }
                break;
            case LiveDsl.CIRCLE:
            case LiveDsl.HIGHLIGHT:
            case LiveDsl.ARROW:
            case LiveDsl.LINE:
            case LiveDsl.LABEL:
            case LiveDsl.TAPMARK:
                if (annotationsEnabled) LiveAnnotationOverlay.show(action);
                break;
            case LiveDsl.CLEAR:
                LiveAnnotationOverlay.clear();
                break;
            case LiveDsl.NOOP:
                break;
            case LiveDsl.INVALID:
                statusDetail = "忽略无法解析的命令：" + clip(action.text, 42);
                notifyHudOnly();
                break;
            case LiveDsl.CONFIRM:
                if (proactive) break;
                if (openIssuedThisTurn) {
                    statusDetail = "已发出打开指令，等待新画面";
                    notifyHudOnly();
                    break;
                }
                if (mode != LiveAgentConfig.MODE_DRIVE) {
                    applyModeBlockedNote("confirm");
                    break;
                }
                actionsAttempted = true;
                if (!allowBatchAction()) break;
                enqueueAction(gen, action);
                break;
            case LiveDsl.TAP:
            case LiveDsl.LONG_PRESS:
            case LiveDsl.TYPE:
            case LiveDsl.ENTER:
            case LiveDsl.SCROLL:
            case LiveDsl.SWIPE:
            case LiveDsl.PRESS_KEY:
                if (proactive) {
                    statusDetail = "主动陪伴只观察，已忽略操作命令";
                    notifyHudOnly();
                    break;
                }
                if (openIssuedThisTurn) {
                    statusDetail = "已发出打开指令，等待新画面";
                    notifyHudOnly();
                    break;
                }
                if (mode != LiveAgentConfig.MODE_DRIVE) {
                    applyModeBlockedNote(action.targetSummary());
                    break;
                }
                if (LiveSafety.isSensitivePackage(turnPackage)) {
                    applySensitiveBlockedNote();
                    break;
                }
                actionsAttempted = true;
                if (!allowBatchAction()) break;
                enqueueAction(gen, action);
                break;
            case LiveDsl.OPEN:
                if (proactive) {
                    statusDetail = "主动陪伴只观察，已忽略操作命令";
                    notifyHudOnly();
                    break;
                }
                if (openIssuedThisTurn) {
                    statusDetail = "已发出打开指令，等待新画面";
                    notifyHudOnly();
                    break;
                }
                if (mode != LiveAgentConfig.MODE_DRIVE) {
                    applyModeBlockedNote(action.targetSummary());
                    break;
                }
                if (LiveSafety.isSensitivePackage(turnPackage)) {
                    applySensitiveBlockedNote();
                    break;
                }
                actionsAttempted = true;
                if (!allowBatchAction()) break;
                openIssuedThisTurn = true;
                enqueueAction(gen, action);
                break;
            case LiveDsl.WAIT:
                if (proactive || openIssuedThisTurn) break;
                enqueueAction(gen, action);
                break;
            default:
                break;
        }
    }

    private boolean guideNoticeShown;
    private boolean sensitiveNoticeShown;

    private void applyModeBlockedNote(String what) {
        statusDetail = "讲解模式不执行操作：已忽略 " + what;
        if (!guideNoticeShown) {
            guideNoticeShown = true;
            String note = "现在是讲解模式，我只标注、不直接操作。";
            if (companionText == null || companionText.isEmpty()) applyCompanionSay(turnGen, note, false);
            else statusDetail = statusDetail + " · " + note;
        }
        notifyHudOnly();
    }

    private void applySensitiveBlockedNote() {
        statusDetail = "敏感界面 · 已忽略控制命令";
        if (!sensitiveNoticeShown) {
            sensitiveNoticeShown = true;
            applyCompanionSay(turnGen, "这个界面比较敏感，我只讲解，不替你操作。", false);
        } else {
            notifyHudOnly();
        }
    }

    private boolean allowBatchAction() {
        if (batchActionCount >= 3) {
            statusDetail = "单批最多连续 3 个动作，等新画面继续";
            notifyHudOnly();
            return false;
        }
        batchActionCount++;
        return true;
    }

    private void enqueueAction(int gen, LiveDsl.Action action) {
        if (actionExecutor == null || !active) return;
        ActionTask task = new ActionTask();
        task.gen = gen;
        task.action = action;
        task.snapshotId = turnSnapshotId;
        task.frameGen = turnFrameGen;
        task.pkg = turnPackage;
        task.screenHash = turnScreenHash;
        pendingTasks++;
        try {
            actionExecutor.execute(() -> runActionTask(task));
        } catch (Throwable error) {
            pendingTasks = Math.max(0, pendingTasks - 1);
            Log.w(TAG, "Unable to enqueue action", error);
        }
    }

    private void applyCompanionSay(int gen, String rawText, boolean fromDone) {
        if (gen != turnGen) return;
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) return;
        if (text.equals(lastSayText)) return;
        lastSayText = text;
        companionText = text;
        statusDetail = turnProactive ? "陪伴提示" : (fromDone ? "完成" : "棱跃");
        if (!turnProactive) remember("棱跃: " + clip(text, 100));
        if (mirror != null) mirror.appendLiveCompanion(text);
        if (ttsEnabled && tts != null && tts.isReady()) tts.speak(text);
        notifyState();
    }

    // ------------------------------------------------------------------ model terminal / continuation

    private void onModelTerminal(int gen, boolean ok, boolean interrupted, String error, String transport, long ttft) {
        if (gen != turnGen || !turnActive) return;
        Log.i(TAG, "model terminal gen=" + gen + " ok=" + ok + " interrupted=" + interrupted + " transport=" + transport
                + " ttft=" + ttft + " turnMs=" + (SystemClock.uptimeMillis() - turnStartedAt)
                + " contextMs=" + contextSnapshotMs
                + (error == null ? "" : " error=" + clip(error, 120)));
        LiveThoughtOverlay.finishTurn();
        if (transport != null && !transport.isEmpty()) lastTransport = transport;
        if (ttft >= 0L) lastTtftMs = ttft;
        if (interrupted) {
            turnGen++;
            turnActive = false;
            turnTerminal = true;
            turnDone = true;
            pendingTasks = 0;
            pendingContextGen = -1;
            main.removeCallbacks(contextRetryRunnable);
            uiState = screenInteractive && !ownUiForeground ? UI_LISTENING : UI_PAUSED;
            statusDetail = "已打断 · 听你说";
            lastTurnEndAt = System.currentTimeMillis();
            updateCapturePolicy();
            notifyState();
            return;
        }
        if (!ok) {
            if (turnProactive) {
                // Advisory passes stay quiet on network errors; don't flash an error
                // banner for a turn the user never asked for.
                turnGen++;
                turnActive = false;
                turnTerminal = true;
                turnDone = true;
                pendingTasks = 0;
                uiState = screenInteractive && !ownUiForeground ? UI_LISTENING : UI_PAUSED;
                statusDetail = "陪伴观察暂时不可用 · 待命";
                lastTurnEndAt = System.currentTimeMillis();
                updateCapturePolicy();
                notifyState();
                return;
            }
            String message = error == null || error.trim().isEmpty() ? "模型请求失败，请稍后重试。" : error.trim();
            boolean hadActions = actionsAttempted;
            errorText = message;
            statusDetail = "模型请求失败";
            if (!hadActions) {
                if (companionText == null || companionText.isEmpty()) companionText = "刚才没连上模型，可以再试一次。";
            }
            // Invalidate any actions still queued for this failed turn.
            turnGen++;
            turnActive = false;
            turnTerminal = true;
            turnDone = true;
            pendingTasks = 0;
            uiState = UI_ERROR;
            lastTurnEndAt = System.currentTimeMillis();
            updateCapturePolicy();
            notifyState();
            main.postDelayed(() -> {
                if (active && !turnActive && uiState == UI_ERROR && !needsConfig()) {
                    uiState = screenInteractive && !ownUiForeground ? UI_LISTENING : UI_PAUSED;
                    notifyState();
                }
            }, 4200L);
            return;
        }
        errorText = "";
        if (!sawAnyLine) {
            if (turnProactive) {
                turnDone = true;
                turnSilent = true;
            } else if (!turnContinuation) {
                applyCompanionSay(gen, "这次没有返回可执行内容，再说一次试试。", false);
                turnDone = true;
            } else {
                turnDone = true;
            }
        }
        turnTerminal = true;
        maybeFinalizeTurn(gen);
    }

    private void maybeFinalizeTurn(int gen) {
        if (!active || gen != turnGen || !turnActive || !turnTerminal || pendingTasks > 0 || turnDraining) return;
        finalizeTurn(gen);
    }

    private void finalizeTurn(int gen) {
        if (gen != turnGen || !turnActive) return;
        turnDraining = true;
        boolean wasProactive = turnProactive;
        boolean wasContinuation = turnContinuation;
        boolean hadActions = actionsAttempted;
        String results = formatTurnResults();
        boolean canceled = turnCanceled;
        boolean stop = turnDone || turnAsked || turnSilent || canceled;
        lastTurnEndAt = System.currentTimeMillis();
        main.removeCallbacks(bargeResetRunnable);
        if (stop) {
            finishTurnToIdle();
            return;
        }
        if (wasProactive || mode != LiveAgentConfig.MODE_DRIVE) {
            finishTurnToIdle();
            return;
        }
        if (!hadActions) {
            // A pure explanation/annotation turn: no need to keep looping.
            finishTurnToIdle();
            return;
        }
        if (stepCount >= MAX_AUTO_STEPS - 1) {
            turnActive = false;
            turnDone = true;
            companionText = "这一轮先到这里，需要继续就告诉我。";
            remember("棱跃: " + companionText);
            if (mirror != null) mirror.appendLiveCompanion(companionText);
            uiState = UI_LISTENING;
            statusDetail = "已到单轮步数上限 · 听你继续安排";
            updateCapturePolicy();
            notifyState();
            return;
        }
        if (repeatCount >= 2) {
            turnActive = false;
            turnDone = true;
            companionText = "画面好像没有变化，我先停一下。你可以直接告诉我下一步。";
            remember("棱跃: " + companionText);
            if (mirror != null) mirror.appendLiveCompanion(companionText);
            uiState = UI_LISTENING;
            statusDetail = "检测到重复动作 · 已暂停自动继续";
            updateCapturePolicy();
            notifyState();
            return;
        }
        // Complete the visible turn, force a fresh post-action frame, and start the
        // continuation immediately (no fixed 300ms sleep; sendTurnContext waits for
        // the newly captured generation via the frame callback).
        turnActive = false;
        turnTerminal = false;
        turnDraining = false;
        stepCount++;
        final int genForNext = gen;
        final String carried = results;
        final boolean wasCont = wasContinuation;
        final long nextAt = SystemClock.uptimeMillis();
        if (screen != null) {
            screen.invalidateFence();
            screen.requestCaptureNow(true);
        }
        updateCapturePolicy();
        uiState = UI_OBSERVING;
        statusDetail = "正在查看操作后的画面…";
        Log.i(TAG, "continuation scheduled gen=" + gen + " step=" + stepCount
                + " afterActionTurnMs=" + (nextAt - turnStartedAt)
                + " continuation=" + wasCont);
        notifyState();
        main.post(() -> {
            if (!active || ownUiForeground || !screenInteractive) return;
            if (turnActive || genForNext != turnGen) return;
            if (mode != LiveAgentConfig.MODE_DRIVE) return;
            Log.i(TAG, "continuation start gen=" + genForNext + " gapMs="
                    + (SystemClock.uptimeMillis() - nextAt));
            startModelTurn(false, true, carried);
        });
    }

    private void finishTurnToIdle() {
        turnActive = false;
        turnTerminal = false;
        turnDraining = false;
        if (turnAsked) {
            statusDetail = "等你回答…";
        } else if (turnCanceled) {
            // Companion text already explains the cancellation.
            statusDetail = "已取消 · 听你说";
        } else if (turnProactive) {
            statusDetail = "陪伴观察完毕 · 待命";
        } else {
            statusDetail = companionText == null || companionText.isEmpty()
                    ? "待命中" : "完成 · 随时继续说";
            // Keep proactive companionship helpful, not chatty: wait out a cooldown
            // after each user-driven turn before volunteering an observation.
            lastProactiveAt = System.currentTimeMillis();
        }
        if (uiState != UI_ERROR || config.available()) {
            uiState = screenInteractive && !ownUiForeground ? UI_LISTENING : UI_PAUSED;
        }
        updateCapturePolicy();
        notifyState();
    }

    private String formatTurnResults() {
        if (turnResultLines.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int start = Math.max(0, turnResultLines.size() - 6);
        for (int i = start; i < turnResultLines.size(); i++) {
            sb.append("- ").append(turnResultLines.get(i)).append("\n");
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ action worker

    private static final class ActionTask {
        int gen;
        LiveDsl.Action action;
        String snapshotId;
        int frameGen;
        String pkg;
        String screenHash;
    }

    private static final class ActionResult {
        boolean ok;
        String summary = "";
        String detail = "{}";
        boolean canceled;
        boolean fence;
        boolean blocked;
        boolean guideBlocked;
        boolean sensitiveBlocked;
        boolean timeout;
        boolean noop;
        String openedPackage = "";
        String openedLabel = "";
        long elapsedMs;
    }

    private void runActionTask(ActionTask task) {
        ActionResult result;
        try {
            result = performAction(task);
        } catch (Throwable error) {
            Log.w(TAG, "Action worker failed", error);
            result = new ActionResult();
            result.ok = false;
            result.summary = "执行出错：" + clip(shortMessage(error), 60);
            result.detail = "{\"ok\":false,\"error\":\"" + escape(shortMessage(error)) + "\"}";
        }
        final ActionResult finalResult = result;
        main.post(() -> onActionFinished(task, finalResult));
    }

    private ActionResult performAction(ActionTask task) {
        LiveDsl.Action action = task.action;
        long actionStartedAt = SystemClock.uptimeMillis();
        ActionResult result = new ActionResult();
        if (!active || task.gen != turnGen) {
            result.canceled = true;
            result.summary = "已打断";
            return result;
        }
        if (LiveDsl.WAIT.equals(action.kind)) {
            sleepInterruptible(action.ms > 0 ? action.ms : 250, task.gen);
            result.noop = true;
            result.ok = true;
            return result;
        }
        if (LiveDsl.CONFIRM.equals(action.kind)) {
            ApprovalDecision decision = awaitApproval(task, action.text);
            if (!decision.allowed || task.gen != turnGen) {
                result.canceled = true;
                result.timeout = decision.timeout;
                result.summary = decision.timeout ? "确认超时，已取消" : "已取消";
                return result;
            }
            result.ok = true;
            result.summary = "你已确认继续";
            return result;
        }
        if (turnProactive || task.gen != turnGen) {
            result.canceled = true;
            result.summary = "已打断";
            return result;
        }
        if (mode != LiveAgentConfig.MODE_DRIVE) {
            result.blocked = true;
            result.guideBlocked = true;
            result.summary = "讲解模式不执行操作";
            return result;
        }
        CreamAccessibilityService service = CreamAccessibilityService.get();
        if (service == null) {
            result.ok = false;
            result.summary = "无障碍服务未连接";
            result.detail = "{\"ok\":false,\"error\":\"accessibility_unavailable\"}";
            return result;
        }
        final String currentPkg;
        try {
            currentPkg = service.callOnMain(service::activePackage, 1800);
        } catch (Throwable error) {
            result.ok = false;
            result.summary = "读取前台应用失败";
            return result;
        }
        String pkgNow = currentPkg == null ? "" : currentPkg;
        if (LiveSafety.isSensitivePackage(task.pkg) || LiveSafety.isSensitivePackage(pkgNow)) {
            result.blocked = true;
            result.sensitiveBlocked = true;
            result.summary = "敏感界面 · 仅陪伴不操作";
            return result;
        }
        // Frame fence: reject plans computed for another app/display generation.
        if (!task.pkg.isEmpty() && !pkgNow.isEmpty() && !task.pkg.equals(pkgNow)
                && !LiveDsl.OPEN.equals(action.kind)) {
            result.fence = true;
            result.summary = "界面已切换，重新观察后再继续";
            return result;
        }
        boolean usesEid = (LiveDsl.TAP.equals(action.kind) || LiveDsl.LONG_PRESS.equals(action.kind)
                || LiveDsl.TYPE.equals(action.kind) || LiveDsl.ENTER.equals(action.kind)
                || (LiveDsl.SCROLL.equals(action.kind) && !action.eid.isEmpty()));
        boolean usesCoords = action.hasPoint || LiveDsl.SWIPE.equals(action.kind);
        if (usesEid) {
            CreamAccessibilityService.Snapshot snap = service.getLastSnapshot();
            if (snap == null || task.snapshotId == null || !task.snapshotId.equals(snap.id)) {
                result.fence = true;
                result.summary = "画面信息已更新，重新观察后再继续";
                return result;
            }
        } else if (usesCoords) {
            if (screen != null && screen.generation() != task.frameGen) {
                result.fence = true;
                result.summary = "画面已变化，重新观察后再继续";
                return result;
            }
        }
        // Safety gate: irreversible / risky taps, submits and confirms pause for the user.
        CreamAccessibilityService.Snapshot snapshot = service.getLastSnapshot();
        String risk = LiveSafety.riskReason(action, snapshot);
        if (risk != null) {
            ApprovalDecision decision = awaitApproval(task, risk);
            if (!decision.allowed || task.gen != turnGen || !active) {
                result.canceled = true;
                result.timeout = decision.timeout;
                result.summary = decision.timeout ? "确认超时，已取消" : "已取消（未执行）";
                return result;
            }
        }
        // Re-check after a potentially long approval wait.
        if (!active || task.gen != turnGen) {
            result.canceled = true;
            result.summary = "已打断";
            return result;
        }
        if (screen != null && usesCoords && screen.generation() != task.frameGen) {
            result.fence = true;
            result.summary = "等待确认时画面已变化，重新观察后再继续";
            return result;
        }
        if (usesEid) {
            CreamAccessibilityService.Snapshot snapNow = service.getLastSnapshot();
            if (snapNow == null || !task.snapshotId.equals(snapNow.id)) {
                result.fence = true;
                result.summary = "等待确认时画面已更新，重新观察后再继续";
                return result;
            }
        }
        long hold = 700L + Math.max(0, action.ms > 0 ? action.ms : (LiveDsl.TYPE.equals(action.kind) ? 350 : 160));
        suppressHumanTouchUntil = Math.max(suppressHumanTouchUntil, SystemClock.uptimeMillis() + hold);
        long settleMs = 300L;
        // Gestures injected by the accessibility service can land under our HUD;
        // make the HUD touch-through for the duration of the action.
        LiveHudOverlay.setGesturePassThrough(true);
        try {
        switch (action.kind) {
            case LiveDsl.TAP: {
                boolean ok;
                if (!action.eid.isEmpty()) {
                    final String eid = action.eid;
                    ok = service.callOnMain(() -> service.tapElement(eid, false), 3500);
                    result.summary = ok ? "已点击 " + eid + nodeHint(snapshot, eid) : "没点到 " + eid;
                } else {
                    ok = service.callOnMain(() -> service.tapPoint(action.x, action.y), 3500);
                    result.summary = ok ? "已点击 " + action.x + "," + action.y + pointHint(snapshot, action.x, action.y)
                            : "点击失败";
                }
                result.ok = ok;
                settleMs = 380L;
                break;
            }
            case LiveDsl.LONG_PRESS: {
                boolean ok;
                if (!action.eid.isEmpty()) {
                    final String eid = action.eid;
                    ok = service.callOnMain(() -> service.tapElement(eid, true), 3800);
                    result.summary = ok ? "已长按 " + eid + nodeHint(snapshot, eid) : "长按失败 " + eid;
                } else {
                    ok = service.callOnMain(() -> service.longPressPoint(action.x, action.y), 3800);
                    result.summary = ok ? "已长按 " + action.x + "," + action.y : "长按失败";
                }
                result.ok = ok;
                settleMs = 380L;
                break;
            }
            case LiveDsl.TYPE: {
                final String eid = action.eid;
                final String text = action.text == null ? "" : action.text;
                final boolean submit = action.submit;
                String error = service.callOnMain(() -> service.typeText(eid, text, submit), 3800);
                if (error == null) {
                    lastTypedEid = eid;
                    lastTypedSnapshotId = task.snapshotId == null ? "" : task.snapshotId;
                    result.ok = true;
                    result.summary = (submit ? "已输入并提交：" : "已输入：") + clip(text, 28) + nodeHint(snapshot, eid);
                } else {
                    result.ok = false;
                    result.summary = "输入失败：" + error;
                }
                settleMs = 360L;
                break;
            }
            case LiveDsl.ENTER: {
                final String eid = lastTypedEid;
                final boolean sameSnapshot = eid != null && !eid.isEmpty() && task.snapshotId != null
                        && task.snapshotId.equals(lastTypedSnapshotId);
                String error = sameSnapshot
                        ? service.callOnMain(() -> service.pressEnter(eid), 3000)
                        : service.callOnMain(service::pressEnterFocused, 3000);
                result.ok = error == null;
                result.summary = error == null ? "已按下回车" : "回车失败：" + error;
                settleMs = 360L;
                break;
            }
            case LiveDsl.SCROLL: {
                final String direction = action.direction;
                final String eid = action.eid;
                boolean ok = service.callOnMain(() -> service.scroll(direction, eid), 3500);
                result.ok = ok;
                result.summary = ok ? ("down".equals(direction) ? "向下滚动" : "up".equals(direction) ? "向上滚动"
                        : "left".equals(direction) ? "向左滑动" : "向右滑动") : "滚动失败";
                settleMs = 380L;
                break;
            }
            case LiveDsl.SWIPE: {
                final int x1 = action.x, y1 = action.y, x2 = action.x2, y2 = action.y2;
                final long ms = action.ms > 0 ? action.ms : 300L;
                boolean ok = service.callOnMain(() -> service.swipePoint(x1, y1, x2, y2, ms), 4200);
                result.ok = ok;
                result.summary = ok ? "已划动 " + x1 + "," + y1 + " → " + x2 + "," + y2 : "划动失败";
                settleMs = 420L;
                break;
            }
            case LiveDsl.PRESS_KEY: {
                final String key = action.text;
                boolean ok = service.callOnMain(() -> service.pressKey(key), 3000);
                result.ok = ok;
                result.summary = ok ? keyLabel(key) : "按键失败：" + key;
                settleMs = 360L;
                break;
            }
            case LiveDsl.OPEN: {
                LaunchOutcome outcome = launchAppByNameOrPackage(action.text);
                if (outcome == null) {
                    result.ok = false;
                    result.summary = "找不到应用：" + clip(action.text, 24);
                } else {
                    result.ok = true;
                    result.openedPackage = outcome.packageName == null ? "" : outcome.packageName;
                    result.openedLabel = outcome.label == null ? "" : outcome.label;
                    result.summary = "已打开 " + outcome.label;
                    if (screen != null) screen.invalidateFence();
                    settleMs = 900L;
                }
                break;
            }
            default:
                result.ok = false;
                result.summary = "不支持的动作：" + action.kind;
                break;
        }
        result.detail = "{\"ok\":" + result.ok + ",\"summary\":\"" + escape(result.summary) + "\"}";
        settleAfterAction(settleMs, task.gen,
                LiveDsl.OPEN.equals(action.kind) && result.ok ? result.openedPackage : null);
        result.elapsedMs = SystemClock.uptimeMillis() - actionStartedAt;
        return result;
        } finally {
            LiveHudOverlay.setGesturePassThrough(false);
        }
    }

    /**
     * Event-driven replacement for fixed post-action sleeps: leave a short
     * minimum gap, then proceed as soon as accessibility UI events have been
     * quiet for ~110ms (or the max budget is reached). For `open`, first wait
     * for the target package to actually take the foreground.
     */
    private void settleAfterAction(long maxMs, int gen, @Nullable String expectedPackage) {
        CreamAccessibilityService svc = CreamAccessibilityService.get();
        long start = SystemClock.uptimeMillis();
        long baselineEvent = svc == null ? 0L : svc.lastUiEventAt();
        boolean expectPackage = expectedPackage != null && !expectedPackage.isEmpty();
        boolean reached = !expectPackage;
        long reachedAt = 0L;
        sleepInterruptible(55L, gen);
        int poll = 0;
        while (active && gen == turnGen) {
            long now = SystemClock.uptimeMillis();
            long lastEvent = svc == null ? baselineEvent : Math.max(baselineEvent, svc.lastUiEventAt());
            if (!reached && svc != null && (poll++ & 1) == 0) {
                try {
                    String current = svc.callOnMain(svc::activePackage, 900);
                    if (expectedPackage.equals(current)) {
                        reached = true;
                        reachedAt = now;
                        lastEvent = now;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (reached) {
                long anchor = Math.max(Math.max(lastEvent, start), reachedAt);
                if (now - anchor >= 110L && now - start >= 140L) break;
            }
            if (now - start >= maxMs) break;
            sleepInterruptible(24L, gen);
        }
        if (nowElapsed(start) >= 250L) {
            Log.i(TAG, "settle gen=" + gen + " maxMs=" + maxMs
                    + " elapsedMs=" + nowElapsed(start) + " reached=" + reached);
        }
    }

    private static long nowElapsed(long start) {
        return SystemClock.uptimeMillis() - start;
    }

    private static final class ApprovalDecision {
        boolean allowed;
        boolean timeout;
    }

    private ApprovalDecision awaitApproval(ActionTask task, String text) {
        ApprovalDecision decision = new ApprovalDecision();
        if (!active || task.gen != turnGen) return decision;
        final CountDownLatch latch = new CountDownLatch(1);
        pendingApprovalLatch = latch;
        approvalDecision = false;
        final int gen = task.gen;
        final String reason = text == null || text.trim().isEmpty() ? "这个动作可能无法撤销，要继续吗？" : text.trim();
        main.post(() -> showApprovalOnMain(gen, reason, latch));
        try {
            boolean signaled = latch.await(APPROVAL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!signaled) decision.timeout = true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (pendingApprovalLatch == latch) pendingApprovalLatch = null;
        main.post(() -> hideApprovalOnMain(gen, latch));
        decision.allowed = !decision.timeout && approvalDecision && active && gen == turnGen;
        return decision;
    }

    private void showApprovalOnMain(int gen, String reason, CountDownLatch latch) {
        if (!active || gen != turnGen || latch != pendingApprovalLatch) {
            latch.countDown();
            return;
        }
        Log.i(TAG, "approval requested: " + clip(reason, 100));
        if (ttsEnabled && tts != null && tts.isReady()) tts.speak("需要你确认一下。");
        approvalPending = true;
        approvalText = reason;
        uiState = UI_APPROVAL;
        statusDetail = "等待你确认…";
        notifyState();
    }

    private void hideApprovalOnMain(int gen, CountDownLatch latch) {
        if (pendingApprovalLatch != null && pendingApprovalLatch != latch) return;
        approvalPending = false;
        approvalText = "";
        if (active && gen == turnGen && uiState == UI_APPROVAL) {
            uiState = UI_ACTING;
            statusDetail = "继续执行…";
        }
        notifyHudOnly();
    }

    private void resolveApprovalInternal(boolean allow) {
        approvalDecision = allow;
        CountDownLatch latch = pendingApprovalLatch;
        if (latch != null) latch.countDown();
    }

    private void interruptTurnInternal(String reason, boolean notify) {
        boolean hadSomething = turnActive || approvalPending;
        turnGen++;
        turnActive = false;
        turnTerminal = true;
        turnDone = true;
        turnDraining = false;
        pendingTasks = 0;
        pendingContextGen = -1;
        main.removeCallbacks(contextRetryRunnable);
        approvalPending = false;
        approvalText = "";
        resolveApprovalInternal(false);
        if (modelClient != null) {
            try {
                modelClient.interrupt();
            } catch (Throwable ignored) {
            }
        }
        if (tts != null) tts.stop();
        LiveThoughtOverlay.finishTurn();
        lastTurnEndAt = System.currentTimeMillis();
        lastProactiveSig = stableSig;
        stableSig = "";
        uiState = screenInteractive && !ownUiForeground ? UI_LISTENING : UI_PAUSED;
        updateCapturePolicy();
        if (notify && hadSomething) {
            notifyState();
        }
    }

    private void onActionFinished(ActionTask task, ActionResult result) {
        if (!active || task.gen != turnGen || !turnActive) return;
        if (result.noop) {
            if (pendingTasks > 0) pendingTasks--;
            maybeFinalizeTurn(task.gen);
            return;
        }
        pendingTasks = Math.max(0, pendingTasks - 1);
        LiveDsl.Action action = task.action;
        Log.i(TAG, "action " + action.raw + " -> ok=" + result.ok + " " + result.summary
                + " elapsedMs=" + result.elapsedMs);
        // Mirror every attempted screen action into history.
        remember("动作: " + action.targetSummary() + " → " + result.summary);
        turnResultLines.add(action.targetSummary() + " → " + result.summary);
        if (turnResultLines.size() > 12) turnResultLines.remove(0);
        if (mirror != null) {
            try {
                JSONObject args = new JSONObject();
                args.put("line", action.raw);
                args.put("pkg", task.pkg == null ? "" : task.pkg);
                mirror.appendLiveAction(action.kind, args.toString(), result.detail, result.summary, !result.ok);
            } catch (Throwable ignored) {
            }
        }
        if (result.blocked) {
            if (result.sensitiveBlocked) {
                applySensitiveBlockedNote();
                turnCanceled = true;
            } else if (result.guideBlocked) {
                applyModeBlockedNote(action.targetSummary());
                turnCanceled = true;
            }
            statusDetail = result.summary;
        } else if (result.canceled) {
            turnCanceled = true;
            turnDone = true;
            if (approvalPending) {
                approvalPending = false;
                approvalText = "";
            }
            if (result.timeout) {
                companionText = "等了一会儿没收到确认，我先取消这一步。";
            } else {
                companionText = "好，已取消这一步。";
            }
            remember("棱跃: " + companionText);
            if (mirror != null) mirror.appendLiveCompanion(companionText);
            if (ttsEnabled && tts != null && tts.isReady()) tts.speak(companionText);
            statusDetail = result.summary;
            LiveAnnotationOverlay.clear();
        } else {
            if (LiveDsl.OPEN.equals(action.kind) && result.ok) {
                lastFencePackage = "";
                if (result.openedPackage != null && !result.openedPackage.isEmpty()) {
                    foregroundPackage = result.openedPackage;
                }
                lastPackageChangeAt = System.currentTimeMillis();
                LiveAnnotationOverlay.clear();
                stableSince = 0L;
                lastProactiveEventRevision = -1;
                lastProactiveEventAt = -1;
            }
            if (uiState == UI_APPROVAL) uiState = UI_ACTING;
            uiState = UI_ACTING;
            statusDetail = result.summary;
            // Loop detection: same action on essentially the same screen twice in a row.
            String sig = action.label() + "|" + clip(action.text == null ? "" : action.text, 40)
                    + "|" + action.submit;
            if (result.fence) {
                repeatCount = 0;
                lastActionSig = "";
                lastActionScreenHash = "";
            } else if (sig.equals(lastActionSig) && task.screenHash.equals(lastActionScreenHash)) {
                repeatCount++;
            } else {
                repeatCount = 0;
                lastActionSig = sig;
                lastActionScreenHash = task.screenHash == null ? "" : task.screenHash;
            }
        }
        if (uiState == UI_APPROVAL && !approvalPending) uiState = UI_ACTING;
        notifyState();
        maybeFinalizeTurn(task.gen);
    }

    private void sleepInterruptible(long ms, int gen) {
        long end = SystemClock.uptimeMillis() + Math.max(0L, ms);
        while (SystemClock.uptimeMillis() < end) {
            if (!active || gen != turnGen) return;
            long remain = end - SystemClock.uptimeMillis();
            try {
                Thread.sleep(Math.min(60L, Math.max(10L, remain)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // ------------------------------------------------------------------ proactive companion

    private void observationTick() {
        if (!active || ownUiForeground || !screenInteractive || turnActive || approvalPending
                || !proactiveEnabled || !config.available() || modelClient == null) return;
        // Don't run advisory passes while the user is reading or typing in the HUD panel.
        if (LiveHudOverlay.isPanelExpanded()) return;
        if (voice != null && (voice.isFallbackRecording() || voice.isFallbackTranscribing())) return;
        if (!partialText.isEmpty()) return;
        CreamAccessibilityService service = CreamAccessibilityService.get();
        if (service == null) return;
        // Event-driven idle detection: while the screen mutates we never walk the
        // accessibility tree; only after the UI has been quiet for PROACTIVE_STABLE_MS
        // do we take one snapshot to decide whether an advisory pass is useful.
        long uiSeq = service.uiEventSeq();
        long eventAt = service.lastUiEventAt();
        if (uiSeq != lastProactiveEventRevision) {
            lastProactiveEventRevision = uiSeq;
            lastProactiveEventAt = eventAt;
            stableSig = "";
            stableSince = SystemClock.uptimeMillis();
            return;
        }
        long nowUptime = SystemClock.uptimeMillis();
        if (stableSince == 0L) {
            stableSince = nowUptime;
            return;
        }
        if (nowUptime - stableSince < PROACTIVE_STABLE_MS) return;
        long now = System.currentTimeMillis();
        if (now - lastProactiveAt < PROACTIVE_COOLDOWN_MS) return;
        if (now - lastTurnEndAt < USER_SETTLE_MS) return;
        CreamAccessibilityService.Snapshot snapshot;
        try {
            snapshot = service.peekSnapshot(72);
        } catch (Throwable error) {
            return;
        }
        if (snapshot == null || snapshot.hidden) {
            stableSig = "";
            stableSince = nowUptime;
            return;
        }
        String pkg = snapshot.packageName == null ? "" : snapshot.packageName;
        if (pkg.isEmpty() || pkg.equals(app.getPackageName()) || "com.android.systemui".equals(pkg)
                || "android".equals(pkg)) {
            stableSig = "";
            stableSince = nowUptime;
            return;
        }
        if (LiveSafety.isSensitivePackage(pkg)) {
            stableSig = "";
            lastProactiveSig = "sensitive:" + pkg + ":" + snapshot.outlineHash;
            stableSince = nowUptime;
            return;
        }
        String sig = pkg + "|" + snapshot.outlineHash;
        if (sig.equals(lastProactiveSig)) {
            // Already advised on this exact screen; wait another quiet window
            // before looking again instead of peeking every tick.
            stableSig = sig;
            stableSince = nowUptime;
            return;
        }
        stableSig = sig;
        lastProactiveSig = sig;
        // Trigger an advisory-only companion pass.
        startModelTurn(true, false, "");
    }

    // ------------------------------------------------------------------ local helpers

    private static final class LaunchOutcome {
        String label;
        String packageName;
    }

    /**
     * Lightweight app launcher used by both the local-command fast path and the
     * OPEN DSL action. It intentionally avoids loading every app icon (which
     * AppRepository does for the launcher grid); only text labels are compared.
     */
    private LaunchOutcome launchAppByNameOrPackage(String rawQuery) {
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) return null;
        PackageManager pm = app.getPackageManager();
        try {
            if (query.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) {
                Intent launch = pm.getLaunchIntentForPackage(query);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(launch);
                    LaunchOutcome out = new LaunchOutcome();
                    out.packageName = query;
                    CharSequence label = null;
                    try {
                        label = pm.getApplicationLabel(pm.getApplicationInfo(query, 0));
                    } catch (Throwable ignored) {
                    }
                    out.label = label == null || label.length() == 0 ? query : label.toString();
                    return out;
                }
            }
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> resolved = pm.queryIntentActivities(launcher, 0);
            String needle = compactLabel(query);
            android.content.pm.ResolveInfo exact = null;
            android.content.pm.ResolveInfo prefix = null;
            android.content.pm.ResolveInfo contains = null;
            String exactLabel = "";
            String prefixLabel = "";
            String containsLabel = "";
            for (android.content.pm.ResolveInfo info : resolved) {
                if (info == null || info.activityInfo == null) continue;
                CharSequence raw = null;
                try {
                    raw = info.loadLabel(pm);
                } catch (Throwable ignored) {
                }
                String label = raw == null ? info.activityInfo.packageName : raw.toString().trim();
                if (label.isEmpty()) continue;
                String compact = compactLabel(label);
                if (compact.equals(needle)) {
                    exact = info;
                    exactLabel = label;
                    break;
                }
                if (prefix == null && compact.startsWith(needle)) {
                    prefix = info;
                    prefixLabel = label;
                } else if (contains == null && compact.contains(needle)) {
                    contains = info;
                    containsLabel = label;
                }
            }
            android.content.pm.ResolveInfo chosen = exact != null ? exact : (prefix != null ? prefix : contains);
            String chosenLabel = exact != null ? exactLabel : (prefix != null ? prefixLabel : containsLabel);
            if (chosen == null || chosen.activityInfo == null) return null;
            android.content.ComponentName component = new android.content.ComponentName(
                    chosen.activityInfo.packageName, chosen.activityInfo.name);
            Intent intent = new Intent().setComponent(component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            app.startActivity(intent);
            LaunchOutcome out = new LaunchOutcome();
            out.label = chosenLabel;
            out.packageName = chosen.activityInfo.packageName;
            return out;
        } catch (Throwable error) {
            Log.w(TAG, "Unable to launch app: " + query, error);
            return null;
        }
    }

    private static String compactLabel(String value) {
        if (value == null) return "";
        return value.toLowerCase(Locale.ROOT).replaceAll("[\\s·•\\-_]+", "").trim();
    }

    private void remember(String line) {
        if (line == null) return;
        String clean = line.trim();
        if (clean.isEmpty()) return;
        history.addLast(clean);
        while (history.size() > 14) history.removeFirst();
    }

    private void notifyState() {
        LiveHudOverlay.notifySessionChanged();
        LiveSessionService.updateStatus(statusLabel());
    }

    private void notifyHudOnly() {
        LiveHudOverlay.notifySessionChanged();
    }

    // Screen frame callbacks from service

    void onScreenFrame(LiveScreenSource.Frame frame, boolean first) {
        main.post(() -> {
            if (!active || frame == null) return;
            if (pendingContextGen == turnGen && turnActive && contextInFlightGen != turnGen) {
                int gen = pendingContextGen;
                int retry = pendingContextRetry;
                main.removeCallbacks(contextRetryRunnable);
                sendTurnContext(gen, retry);
            }
            long wall = System.currentTimeMillis();
            if (first) {
                LiveAnnotationOverlay.setVisible(annotationsEnabled && !ownUiForeground && screenInteractive);
            }
            if (first || wall - lastFrameUiNotifyAt > 700L) {
                lastFrameUiNotifyAt = wall;
                notifyHudOnly();
            }
        });
    }

    void onDisplayFormatChanged() {
        main.post(() -> {
            if (!active) return;
            LiveAnnotationOverlay.clear();
            // LiveScreenSource.rebuild() already advanced its generation fence.
            lastFencePackage = "";
            stableSig = "";
            notifyHudOnly();
        });
    }

    void onScreenStopped(String reason) {
        main.post(() -> {
            if (!active) return;
            stopInternal("screen_" + (reason == null ? "stopped" : reason), true, true);
        });
    }

    private static String pointHint(CreamAccessibilityService.Snapshot snapshot, int x, int y) {
        if (snapshot == null || snapshot.width <= 0 || snapshot.height <= 0) return "";
        int px = Math.round(x * snapshot.width / 1000f);
        int py = Math.round(y * snapshot.height / 1000f);
        CreamAccessibilityService.Node best = null;
        long bestArea = Long.MAX_VALUE;
        for (CreamAccessibilityService.Node node : snapshot.nodes.values()) {
            if (node == null || node.label == null || node.label.trim().isEmpty()) continue;
            Rect rect = new Rect(node.left, node.top, node.right, node.bottom);
            if (!rect.contains(px, py)) continue;
            long area = Math.max(1, rect.width()) * (long) Math.max(1, rect.height());
            if (area < bestArea) {
                bestArea = area;
                best = node;
            }
        }
        return best == null ? "" : "「" + clip(best.label, 18) + "」";
    }

    private static String nodeHint(CreamAccessibilityService.Snapshot snapshot, String eid) {
        if (snapshot == null || eid == null) return "";
        CreamAccessibilityService.Node node = snapshot.nodes.get(eid);
        if (node == null || node.label == null || node.label.isEmpty()) return "";
        return "「" + clip(node.label, 18) + "」";
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String v = value.replace('\n', ' ').trim();
        return v.length() <= max ? v : v.substring(0, max) + "…";
    }

    private static String escape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "");
    }

    private static String shortMessage(Throwable error) {
        if (error == null) return "unknown";
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        return message.length() > 100 ? message.substring(0, 100) : message;
    }

    // ------------------------------------------------------------------ system instruction

    private String buildLiveInstructions() {
        String provider = config == null || config.providerLabel == null || config.providerLabel.isEmpty()
                ? "Live Provider" : config.providerLabel;
        String model = config == null || !config.hasModel()
                ? "实时视觉模型" : (config.modelLabel + "（" + config.modelId + "）");
        return "你是「棱跃」（PRISM DIVE），运行在 Android 手机上的实时屏幕伙伴，当前接入 " + provider + " 的 "
                + model + "。\n" + LIVE_INSTRUCTIONS_BODY;
    }

    private static final String LIVE_INSTRUCTIONS_BODY =
            "你会连续收到最新屏幕截图（0–1000 坐标）与无障碍树；你说的每一行都会被打字机式即时解析并执行，不等整段说完。\n"
            + "只输出紧凑命令，每行一条。不要 Markdown、代码围栏、编号、解释、JSON 或思考过程。\n"
            + "\n"
            + "【命令】\n"
            + "说话：say 文本（给用户看的一句简短陪伴说明）；done [文本]（任务完成，结束本轮）；ask 文本（需要用户回答，暂停续行）；silent（主动观察时无值得说的，只输出这个）\n"
            + "标注：circle x y r [标签]；highlight x1 y1 x2 y2 [标签]；arrow x1 y1 x2 y2 [标签]；line x1 y1 x2 y2 [标签]；label x y 文本；tapmark x y [标签]；clear\n"
            + "控制：tap e12 或 tap x y；longpress e12 或 longpress x y；type e12 文本（追加 | submit 可输入后提交）；enter；scroll up|down|left|right [eid]；swipe x1 y1 x2 y2 [毫秒]；back；home；recents；notifications；open 应用名或包名；wait 毫秒\n"
            + "其他：confirm 文本（弹给用户确认后继续）；mode drive|guide\n"
            + "\n"
            + "【规则】\n"
            + "1. 所有坐标与无障碍节点坐标都是 0–1000 归一化坐标，左上角为原点。eid（如 e12）只对本次提供的无障碍树有效。\n"
            + "2. 默认是「直接操控 + 随时陪伴注释」。操控时直接用 circle/highlight/arrow/label 标出关键位置（通常 1–2 个，不要刷屏），尽量带上控件文字作标签（如 circle 280 420 70 设置），系统会把标注绑定到对应控件并在滚动/拖动时跟随它；如果控件消失标注也会一起消失。再给动作。默认不要输出「我先看看 / 好，往下滑」这类过程旁白或内心思考：中间步骤只保留标注和动作，一轮任务结束时用一句简短的 say 汇总结果再 done；只有需要提醒风险、向用户提问或知识讲解时才用 say。\n"
            + "3. 同一界面内的连续低风险动作可以一次输出最多 3 条控制命令（例如 tap e12 聚焦输入框 → type e12 内容 | submit，或 type e12 内容 → enter），系统会按顺序执行后再把刷新后的画面和结果发给你继续。open、页面跳转、滚动后内容变化、需要确认的动作仍然只做一步，等新画面再继续。完成时输出 done（可带一句简短结果），不要一口气输出整段长计划。\n"
            + "4. 优先用 eid 操作（tap e12、type e12、scroll down e10）；只有元素树不可靠、游戏/画布或没有合适 eid 时才用坐标。\n"
            + "5. 讲解模式（guide）和【主动观察】只允许 say、标注、ask、done/silent，禁止任何控制命令。\n"
            + "6. 银行、支付、密码管理器等敏感界面只讲解和标注，绝不操控。发送消息、付款、删除、卸载、发布、授权等不可逆动作会由系统弹出确认，不要试图绕过或重复刷命令。\n"
            + "7. 只是知识问答、讲解或闲聊时，输出最终 say + 合适的标注 + done，不要操控屏幕，也不要复述过程。\n"
            + "8. 【主动观察】时最多一句很短的 say + 1–2 个有帮助的标注；没有真正有价值的内容就只输出 silent，不要为了说话而说话。\n"
            + "9. 截图里若出现「棱跃」小胶囊、顶部圆角面板、底部「棱跃 · 思考」打字字幕或你之前画出的彩色圆圈/方框/箭头/标签，那些是棱跃自己的 HUD 与标注，不是目标 App 内容，请忽略它们并以无障碍树与实际 UI 为准。截图看不清、黑屏、界面正在变化或没有对应 eid 时，先如实说明或滚动/等待观察，绝不编造屏幕内容。不要重复无效动作。\n"
            + "10. 陪伴语气：简洁、自然、具体，像坐在旁边的搭档；每句不超过 40 字，不要客服腔，不复述用户原话。零散地使用一点温度即可，不要中二。\n"
            + "11. 示例：\n"
            + "circle 280 420 70 设置\n"
            + "tap e3\n"
            + "（系统执行后附上新画面，下一轮继续；完成时：）\n"
            + "say 已经打开蓝牙设置。\n"
            + "done\n"
            + "12. 不要输出内部思考、推理过程或「让我想想」之类内容；如果用户开启了思考展示，系统会单独流式打字显示，不需要写进 say。\n"
            + "13. 只有真的需要用户选择或补充信息时才用 ask；能用默认合理操作完成就别问。";
}
