package com.cream.launcher;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One conversation's generative run. It owns the HTTP/tool loop, messages,
 * trace events, retries and interruption recovery. Nothing here touches UI
 * views; viewers subscribe and replay events.
 */
public final class AgentRun {
    private static final String TAG = "CreamRun";
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    /** Trace cards are previews only; model output and messages stay unlimited. */
    private static final int UI_EVENT_LIMIT = 4_000;

    public static final int STATE_IDLE = 0;
    public static final int STATE_MODEL = 1;
    public static final int STATE_TOOLS = 2;
    public static final int STATE_DONE = 3;
    public static final int STATE_ERROR = 4;
    public static final int STATE_STOPPED = 5;
    public static final int STATE_WAITING = 6;
    public static final int STATE_PAUSED = 7;
    public static final int STATE_RETRY_WAIT = 8;
    private static final int MAX_LLM_ATTEMPTS = 12;
    private static final long LLM_RETRY_DELAY_MS = 1200L;
    private static final long MAX_RETRY_DELAY_MS = 60_000L;

    public interface Listener {
        void onRunEvent(JSONObject event);

        void onRunStateChanged();
    }

    private final AgentRuntime runtime;
    private final Context context;
    private final SharedPreferences preferences;
    private final AgentSurfaceStore surfaceStore;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService httpExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService toolExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor();
    private final Object messageLock = new Object();
    private final Object connectionLock = new Object();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private final String taskId;
    private String title;
    private String excerpt = "";
    private String markdown = "";
    private long createdAt = System.currentTimeMillis();
    private long updatedAt = System.currentTimeMillis();
    private final JSONArray messages = new JSONArray();
    private final JSONArray events = new JSONArray();

    private String apiKey;
    private String sessionId;
    private int round;
    private int llmAttempt = 1;
    private int state = STATE_IDLE;
    private boolean activeRun;
    private volatile boolean stopRequested;
    private int generation;
    private boolean controlInterrupted;
    private String controlInterruptReason = "";
    private boolean screenLockedInterrupt;
    private boolean skipRemainingCalls;
    @Nullable
    private String activeToolCallId;
    @Nullable
    private String activeToolName;
    @Nullable
    private String cancelledToolCallId;
    private volatile ProviderClient.CallHandle activeCall;
    @Nullable
    private String pendingCallId;
    @Nullable
    private String pendingSurfaceId;
    @Nullable
    private String pendingToolName;
    private boolean waitingSurface;
    private boolean turnUsedTools;
    private boolean turnAnswerSurface;
    private final JSONArray pendingSkippedCallIds = new JSONArray();
    private String pendingScreenImage;

    private boolean resumeWanted;
    private boolean stoppedByUser;
    private String pauseReason = "";
    private int autoResumeCount;
    private long autoResumeWindowStart;
    private long controlPausedAt;
    @Nullable
    private Runnable retryRunnable;
    @Nullable
    private Runnable retryNotify;

    private final AgentControlOverlay.InterruptListener controlInterrupt =
            reason -> mainHandler.post(() -> onControlInterrupted(reason));

    AgentRun(AgentRuntime runtime, String taskId, String title) {
        this.runtime = runtime;
        this.taskId = taskId == null ? UUID.randomUUID().toString() : taskId;
        this.title = title == null ? "" : title;
        this.context = runtime.context();
        this.preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.surfaceStore = AgentSurfaceStore.getInstance(context);
        this.apiKey = loadApiKey();
        this.sessionId = UUID.randomUUID().toString();
        resetMessages();
    }

    private void resetMessages() {
        synchronized (messageLock) {
            while (messages.length() > 0) messages.remove(0);
            try {
                JSONObject system = new JSONObject();
                system.put("role", "system");
                system.put("content", SYSTEM_PROMPT);
                messages.put(system);
            } catch (Exception error) {
                Log.e(TAG, "Unable to create system message", error);
            }
        }
    }

    public String getTaskId() {
        return taskId;
    }

    public String getTitle() {
        return title == null ? "" : title;
    }

    public void ensureTitle(String candidate) {
        if ((title == null || title.isEmpty()) && candidate != null && !candidate.isEmpty()) {
            title = candidate;
        }
    }

    public String getExcerpt() {
        return excerpt == null ? "" : excerpt;
    }

    public String getMarkdown() {
        return markdown == null ? "" : markdown;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    void markUpdated() {
        updatedAt = System.currentTimeMillis();
    }

    public String getSessionId() {
        return sessionId;
    }

    public boolean isWorking() {
        return state == STATE_MODEL || state == STATE_TOOLS || state == STATE_RETRY_WAIT;
    }

    public boolean isRetryWaiting() {
        return state == STATE_RETRY_WAIT;
    }

    public boolean isWaitingForUser() {
        return state == STATE_WAITING;
    }

    public boolean isStoppedByUser() {
        return stoppedByUser;
    }

    public int getState() {
        return state;
    }

    public int getLlmAttempt() {
        return llmAttempt;
    }

    public int getMaxLlmAttempts() {
        return MAX_LLM_ATTEMPTS;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyState() {
        runtime.onRunChanged(this);
        for (Listener listener : listeners) {
            try {
                listener.onRunStateChanged();
            } catch (Exception error) {
                Log.w(TAG, "Listener state failed", error);
            }
        }
    }

    private void deliverEvent(JSONObject event) {
        if (event == null) return;
        for (Listener listener : listeners) {
            try {
                listener.onRunEvent(event);
            } catch (Exception error) {
                Log.w(TAG, "Listener event failed", error);
            }
        }
    }

    private void emitEvent(JSONObject event) {
        if (event == null) return;
        sanitizeUiEvent(event);
        synchronized (events) {
            events.put(event);
        }
        deliverEvent(event);
        runtime.onRunChanged(this);
    }

    /**
     * Keeps the persisted/rendered trace light. Only display fields of event
     * copies are capped; the actual model request, tool arguments and results
     * stored in {@code messages} are never trimmed.
     */
    private static boolean sanitizeUiEvent(JSONObject event) {
        if (event == null) return false;
        String type = event.optString("type", "");
        String field = null;
        if ("request".equals(type)) field = "body";
        else if ("tool_call".equals(type)) field = "arguments";
        else if ("tool_result".equals(type)) field = "content";
        else if ("thinking".equals(type)) field = "text";
        if (field == null) return false;
        String value = event.optString(field, "");
        if (value.length() <= UI_EVENT_LIMIT) return false;
        try {
            event.put(field, clip(value, UI_EVENT_LIMIT));
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private JSONObject event(String type) {
        JSONObject object = new JSONObject();
        try {
            object.put("type", type);
        } catch (Exception ignored) {
        }
        return object;
    }

    private void emitNotice(String titleText, String text) {
        JSONObject event = event("notice");
        try {
            event.put("title", titleText == null ? "" : titleText);
            event.put("text", text == null ? "" : text);
        } catch (Exception ignored) {
        }
        emitEvent(event);
    }

    private void emitErrorEvent(String message, boolean resumable) {
        JSONObject event = event("error");
        try {
            event.put("message", message == null ? "" : message);
            event.put("resumable", resumable);
        } catch (Exception ignored) {
        }
        emitEvent(event);
    }

    // ------------------------------------------------------------------
    // Public API used by the foreground viewer / MainActivity
    // ------------------------------------------------------------------

    public void reloadKey() {
        ProviderStore.Config cfg = ProviderStore.active(context);
        apiKey = cfg == null || cfg.apiKey == null ? "" : cfg.apiKey.trim();
    }

    public boolean hasApiKey() {
        ProviderStore.Config cfg = ProviderStore.active(context);
        return cfg != null && cfg.usable();
    }

    /** Cancels the in-flight provider request, if any. */
    private void cancelActiveCall() {
        ProviderClient.CallHandle call = activeCall;
        activeCall = null;
        if (call != null) {
            try {
                call.cancel();
            } catch (Exception ignored) {
            }
        }
    }

    public JSONArray snapshotMessages() {
        final ArrayList<JSONObject> snapshot = new ArrayList<>();
        synchronized (messageLock) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                if ("system".equals(message.optString("role"))) continue;
                try {
                    snapshot.add(new JSONObject(message.toString()));
                } catch (Exception ignored) {
                }
            }
        }
        JSONArray saved = new JSONArray();
        for (JSONObject message : snapshot) saved.put(message);
        return saved;
    }

    /** Cheap presence checks for startup; they avoid deep-copying whole event arrays. */
    public boolean hasEvents() {
        synchronized (events) {
            return events.length() > 0;
        }
    }

    public boolean hasMessages() {
        synchronized (messageLock) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message != null && !"system".equals(message.optString("role"))) return true;
            }
            return false;
        }
    }

    public JSONArray snapshotEvents() {
        synchronized (events) {
            JSONArray copy = new JSONArray();
            for (int i = 0; i < events.length(); i++) {
                JSONObject event = events.optJSONObject(i);
                if (event == null) continue;
                try {
                    copy.put(new JSONObject(event.toString()));
                } catch (Exception ignored) {
                }
            }
            return copy;
        }
    }

    public String imageDataUrl(int messageIndex) {
        synchronized (messageLock) {
            JSONObject message = messages.optJSONObject(messageIndex);
            if (message == null) return "";
            String content = optionalString(message, "content");
            if (!content.isEmpty()) return content;
            JSONArray parts = message.optJSONArray("content");
            if (parts == null) return "";
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null || !"image_url".equals(part.optString("type"))) continue;
                JSONObject image = part.optJSONObject("image_url");
                if (image != null) return image.optString("url", "");
            }
            return "";
        }
    }

    // ------------------------------------------------------------------
    // Live (PRISM DIVE real-time overlay) transcript mirror
    // ------------------------------------------------------------------

    /**
     * Marks this run as the transcript mirror of a live real-time session.
     * Live turns are driven by {@link LiveAgentSession}; the normal model
     * loop stays idle, so chat history remains readable without code paths
     * competing for the microphone or screen.
     */
    public synchronized void beginLiveMirror(String titleText) {
        if (titleText != null && !titleText.trim().isEmpty() && (title == null || title.isEmpty())) {
            title = titleText.trim();
        }
        activeRun = false;
        resumeWanted = false;
        stoppedByUser = false;
        state = STATE_IDLE;
        String liveModel = LiveAgentConfig.resolve(context).displayName();
        emitNotice("LIVE", "实时接管已开始 · " + liveModel);
    }

    public synchronized void retitle(String newTitle) {
        if (newTitle == null || newTitle.trim().isEmpty()) return;
        title = newTitle.trim();
        runtime.onRunChanged(this);
    }

    public synchronized void appendLiveUser(String rawText) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) return;
        synchronized (messageLock) {
            try {
                JSONObject user = new JSONObject();
                user.put("role", "user");
                user.put("content", text);
                user.put("ui_time", System.currentTimeMillis());
                messages.put(user);
            } catch (Exception ignored) {
            }
        }
        excerpt = text;
        JSONObject ev = event("user");
        try {
            ev.put("text", text);
        } catch (Exception ignored) {
        }
        emitEvent(ev);
    }

    public synchronized void appendLiveCompanion(String rawText) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) return;
        synchronized (messageLock) {
            try {
                JSONObject assistant = new JSONObject();
                assistant.put("role", "assistant");
                assistant.put("content", text);
                assistant.put("ui_time", System.currentTimeMillis());
                messages.put(assistant);
            } catch (Exception ignored) {
            }
        }
        markdown = text;
        excerpt = clip(text.replace('\n', ' '), 120);
        JSONObject ev = event("assistant");
        try {
            ev.put("text", text);
        } catch (Exception ignored) {
        }
        emitEvent(ev);
    }

    public synchronized void appendLiveAction(String name, String arguments, String result, String summary, boolean error) {
        JSONObject call = event("tool_call");
        try {
            call.put("name", name == null ? "screen" : name);
            call.put("arguments", arguments == null ? "{}" : arguments);
            call.put("meta", "LIVE");
        } catch (Exception ignored) {
        }
        emitEvent(call);
        JSONObject outcome = event("tool_result");
        try {
            outcome.put("name", name == null ? "screen" : name);
            outcome.put("content", result == null ? "{}" : result);
            outcome.put("summary", summary == null ? "" : summary);
            outcome.put("error", error);
        } catch (Exception ignored) {
        }
        emitEvent(outcome);
    }

    public synchronized void finishLiveMirror(String reason, String summary) {
        activeRun = false;
        resumeWanted = false;
        stoppedByUser = reason != null && !"done".equals(reason);
        pauseReason = reason == null ? "live_end" : reason;
        state = stoppedByUser ? STATE_STOPPED : STATE_DONE;
        if (summary != null && !summary.trim().isEmpty()) {
            excerpt = clip(summary.trim().replace('\n', ' '), 120);
            if (markdown == null || markdown.trim().isEmpty()) markdown = summary.trim();
        }
        String titleText = title == null ? "" : title.trim();
        if (titleText.isEmpty()) {
            title = "实时接管 · " + new java.text.SimpleDateFormat("HH:mm", Locale.CHINA)
                    .format(new java.util.Date());
        }
        emitNotice("LIVE", "实时接管已结束");
        runtime.onRunChanged(this);
    }

    public void submitText(String rawText) {
        if (isWorking()) return;
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) return;
        reloadKey();
        if (!hasApiKey()) {
            emitErrorEvent("API Key 未设置，请长按底栏重新填写。", true);
            return;
        }
        if (waitingSurface) {
            answerWaitingWithText(text);
            return;
        }
        try {
            JSONObject user = new JSONObject();
            user.put("role", "user");
            user.put("content", text);
            synchronized (messageLock) {
                messages.put(user);
            }
        } catch (Exception error) {
            Log.e(TAG, "Unable to append user message", error);
        }
        JSONObject event = event("user");
        try {
            event.put("text", text);
        } catch (Exception ignored) {
        }
        emitEvent(event);
        turnUsedTools = false;
        turnAnswerSurface = false;
        beginRun();
    }

    public void submitImage(byte[] jpeg) {
        submitTextWithImage(null, jpeg);
    }

    public void submitTextWithImage(String rawText, byte[] jpeg) {
        if (isWorking()) return;
        String text = rawText == null ? "" : rawText.trim();
        if (jpeg == null || jpeg.length == 0) {
            if (!text.isEmpty()) submitText(text);
            return;
        }
        reloadKey();
        if (!hasApiKey()) {
            emitErrorEvent("API Key 未设置，请长按底栏重新填写。", true);
            return;
        }
        if (text.isEmpty()) text = "I PERCEIVE.";
        if (waitingSurface) supersedeWaiting("image");
        final String prompt = text;
        final byte[] imageBytes = jpeg;
        setState(STATE_MODEL);
        final int sendGeneration = generation;
        imageExecutor.execute(() -> {
            String dataUrl = null;
            try {
                dataUrl = "data:image/jpeg;base64,"
                        + Base64.encodeToString(imageBytes, Base64.NO_WRAP);
            } catch (Throwable error) {
                Log.e(TAG, "Unable to encode image", error);
            }
            final String url = dataUrl;
            mainHandler.post(() -> {
                if (sendGeneration != generation || stopRequested) return;
                if (url == null) {
                    emitErrorEvent(context.getString(R.string.camera_failed), false);
                    activeRun = false;
                    setState(STATE_ERROR);
                    return;
                }
                appendUserImageMessage(prompt, url);
                int index;
                synchronized (messageLock) {
                    index = messages.length() - 1;
                }
                JSONObject event = event("user_image");
                try {
                    event.put("text", prompt);
                    event.put("msgIndex", index);
                } catch (Exception ignored) {
                }
                emitEvent(event);
                turnUsedTools = false;
                turnAnswerSurface = false;
                beginRun();
            });
        });
    }

    private void appendUserImageMessage(String text, String dataUrl) {
        try {
            JSONObject user = new JSONObject();
            user.put("role", "user");
            JSONArray content = new JSONArray();
            JSONObject textPart = new JSONObject();
            textPart.put("type", "text");
            textPart.put("text", text);
            content.put(textPart);
            JSONObject imagePart = new JSONObject();
            imagePart.put("type", "image_url");
            JSONObject imageUrl = new JSONObject();
            imageUrl.put("url", dataUrl);
            imagePart.put("image_url", imageUrl);
            content.put(imagePart);
            user.put("content", content);
            synchronized (messageLock) {
                messages.put(user);
            }
        } catch (Exception error) {
            Log.e(TAG, "Unable to append image message", error);
        }
    }

    private void beginRun() {
        pendingScreenImage = null;
        round = 0;
        stopRequested = false;
        stoppedByUser = false;
        controlInterrupted = false;
        controlInterruptReason = "";
        skipRemainingCalls = false;
        activeToolCallId = null;
        activeToolName = null;
        cancelledToolCallId = null;
        activeRun = true;
        resumeWanted = false;
        pauseReason = "";
        autoResumeCount = 0;
        cancelRetry();
        generation++;
        requestModel();
    }

    public void resumeSurface(AgentSurface surface, String actionId, String value) {
        if (surface == null) return;
        AgentSurface current = pendingSurfaceId == null
                ? null : surfaceStore.get(pendingSurfaceId);
        if (current == null || !current.id.equals(surface.id)) {
            if (!surface.isWaiting() || !sessionId.equals(surface.conversationId)) return;
            current = surface;
            pendingCallId = surface.callId;
            pendingSurfaceId = surface.id;
            waitingSurface = true;
        }
        if (pendingCallId == null || pendingCallId.isEmpty()) return;

        String label;
        boolean dismissed = "dismiss".equals(actionId);
        if (dismissed) {
            label = "Dismissed";
            surfaceStore.dismiss(current, "user");
        } else {
            switch (current.type) {
                case AgentSurface.TYPE_CONFIRMATION:
                    label = "confirm".equals(actionId) ? "Confirmed" : "Cancelled";
                    break;
                case AgentSurface.TYPE_FORM:
                    label = "Submitted";
                    break;
                case AgentSurface.TYPE_QUESTION:
                default:
                    label = value == null ? "" : value;
                    break;
            }
            surfaceStore.markAnswered(current, actionId, value, label);
        }
        emitSurfaceEvent("refresh", current.id);
        String result = buildSurfaceToolResult(current, actionId, value, dismissed);
        appendToolMessage(pendingCallId, result);
        emitToolResult(current.type, result,
                dismissed ? "CANCELLED" : "ANSWERED", false);
        appendPendingSkippedCalls();
        if (dismissed) {
            emitSurfaceEvent("remove", current.id);
        }
        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        waitingSurface = false;
        turnUsedTools = true;
        setState(STATE_MODEL);
        activeRun = true;
        stopRequested = false;
        beginRun();
    }

    public void dismissSurface(AgentSurface surface) {
        if (surface == null) return;
        if (surface.isWaiting()) {
            resumeSurface(surface, "dismiss", "cancelled");
            return;
        }
        surfaceStore.dismiss(surface, "user");
        emitSurfaceEvent("remove", surface.id);
    }

    public void refreshSurfaceFromStore(String surfaceId) {
        if (surfaceId == null) return;
        AgentSurface latest = surfaceStore.get(surfaceId);
        if (latest == null) {
            emitSurfaceEvent("remove", surfaceId);
        } else {
            emitSurfaceEvent("refresh", surfaceId);
        }
    }

    public void stopByUser(String reason) {
        cancelRetry();
        AgentControlOverlay.disarm(this);
        if (state == STATE_DONE || state == STATE_STOPPED) {
            if (pendingScreenImage != null) {
                pendingScreenImage = null;
                runtime.onRunChanged(this);
            }
            return;
        }
        stopRequested = true;
        activeRun = false;
        stoppedByUser = true;
        resumeWanted = false;
        pendingScreenImage = null;
        pauseReason = reason == null ? "stop" : reason;
        generation++;
        cancelActiveCall();
        activeToolCallId = null;
        activeToolName = null;
        cancelledToolCallId = null;
        waitingSurface = false;
        setState(STATE_STOPPED);
    }

    public void endByUser() {
        if (pendingSurfaceId != null) {
            AgentSurface pending = surfaceStore.get(pendingSurfaceId);
            if (pending != null) {
                surfaceStore.dismiss(pending, "conversation ended");
                emitSurfaceEvent("remove", pending.id);
            }
            pendingSurfaceId = null;
            pendingCallId = null;
            pendingToolName = null;
            waitingSurface = false;
        }
        stopByUser("end");
    }

    public void retryNow() {
        if (state == STATE_WAITING) return;
        cancelRetry();
        stoppedByUser = false;
        stopRequested = false;
        controlInterrupted = false;
        controlInterruptReason = "";
        skipRemainingCalls = false;
        activeToolCallId = null;
        activeToolName = null;
        cancelledToolCallId = null;
        repairMissingToolResults("restart");
        activeRun = true;
        resumeWanted = true;
        pauseReason = "";
        autoResumeCount = 0;
        generation++;
        emitNotice("RESTART", "任务已重新启动。");
        llmAttempt = 1;
        setState(STATE_MODEL);
        requestModel(false);
    }

    public boolean resumePendingIfNeeded() {
        if (stoppedByUser || !resumeWanted) return false;
        if (state == STATE_WAITING || state == STATE_DONE || state == STATE_IDLE
                || state == STATE_MODEL || state == STATE_TOOLS) {
            return false;
        }
        if (state == STATE_RETRY_WAIT) {
            cancelRetry();
            activeRun = true;
            stopRequested = false;
            controlInterrupted = false;
            controlInterruptReason = "";
            skipRemainingCalls = false;
            llmAttempt = 1;
            resumeWanted = false;
            setState(STATE_MODEL);
            requestModel(true);
            return true;
        }
        if (state == STATE_PAUSED || state == STATE_ERROR) {
            if (state == STATE_PAUSED && pauseReason != null
                    && pauseReason.startsWith("control:")
                    && android.os.SystemClock.uptimeMillis() - controlPausedAt < 800L) {
                return false;
            }
            resumeInterrupted();
            return true;
        }
        return false;
    }

    private void maybeAutoResumeIfForeground() {
        if (!resumeWanted || state != STATE_PAUSED) return;
        MainActivity activity = MainActivity.current();
        if (activity == null || !activity.isForegroundAndFocused()) return;
        resumePendingIfNeeded();
    }

    private void resumeInterrupted() {
        cancelRetry();
        repairMissingToolResults(pauseReason == null || pauseReason.isEmpty()
                ? "interrupted" : pauseReason);
        stopRequested = false;
        stoppedByUser = false;
        controlInterrupted = false;
        controlInterruptReason = "";
        skipRemainingCalls = false;
        activeToolCallId = null;
        activeToolName = null;
        cancelledToolCallId = null;
        waitingSurface = false;
        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        activeRun = true;
        resumeWanted = false;
        pauseReason = "";
        generation++;
        emitNotice("AUTO RESUME", "已从中断处自动继续生成。");
        llmAttempt = 1;
        setState(STATE_MODEL);
        requestModel(false);
    }

    boolean pauseForForegroundReturn() {
        return resumePendingIfNeeded();
    }

    public void shutdown() {
        cancelRetry();
        stopRequested = true;
        AgentControlOverlay.disarm(this);
        generation++;
        cancelActiveCall();
        httpExecutor.shutdownNow();
        toolExecutor.shutdownNow();
        imageExecutor.shutdownNow();
        listeners.clear();
    }

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    synchronized JSONObject snapshotJson() throws Exception {
        JSONObject object = new JSONObject();
        object.put("id", taskId);
        object.put("title", title == null ? "" : title);
        object.put("excerpt", excerpt == null ? "" : excerpt);
        object.put("markdown", markdown == null ? "" : markdown);
        object.put("created", createdAt);
        object.put("updated", updatedAt);
        object.put("session", sessionId);
        object.put("state", state);
        object.put("round", round);
        object.put("llmAttempt", llmAttempt);
        object.put("activeRun", activeRun);
        object.put("resumeWanted", resumeWanted);
        object.put("stoppedByUser", stoppedByUser);
        object.put("pauseReason", pauseReason == null ? "" : pauseReason);
        object.put("controlInterrupted", controlInterrupted);
        object.put("controlInterruptReason",
                controlInterruptReason == null ? "" : controlInterruptReason);
        object.put("skipRemainingCalls", skipRemainingCalls);
        object.put("waitingSurface", waitingSurface);
        if (pendingCallId != null) object.put("pendingCallId", pendingCallId);
        if (pendingSurfaceId != null) object.put("pendingSurfaceId", pendingSurfaceId);
        if (pendingToolName != null) object.put("pendingToolName", pendingToolName);
        object.put("turnUsedTools", turnUsedTools);
        object.put("turnAnswerSurface", turnAnswerSurface);
        if (pendingScreenImage != null) object.put("pendingScreenImage", pendingScreenImage);
        object.put("pendingSkippedCallIds", pendingSkippedCallIds);
        JSONArray storedMessages = new JSONArray();
        synchronized (messageLock) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null || "system".equals(message.optString("role"))) continue;
                try {
                    storedMessages.put(new JSONObject(message.toString()));
                } catch (Exception ignored) {
                }
            }
        }
        object.put("messages", storedMessages);
        synchronized (events) {
            object.put("events", new JSONArray(events.toString()));
        }
        return object;
    }

    @Nullable
    static AgentRun fromJson(AgentRuntime runtime, JSONObject json) {
        if (json == null) return null;
        String id = json.optString("id", "");
        if (id.isEmpty()) return null;
        AgentRun run = new AgentRun(runtime, id, json.optString("title", ""));
        run.excerpt = json.optString("excerpt", "");
        run.markdown = json.optString("markdown", "");
        run.updatedAt = json.optLong("updated", System.currentTimeMillis());
        run.createdAt = Math.min(run.updatedAt,
                json.optLong("created", run.updatedAt));
        String savedSession = json.optString("session", "");
        if (!savedSession.isEmpty()) run.sessionId = savedSession;
        run.state = json.optInt("state", STATE_IDLE);
        run.round = json.optInt("round", 0);
        run.llmAttempt = Math.max(1, json.optInt("llmAttempt", 1));
        run.activeRun = json.optBoolean("activeRun", false);
        run.resumeWanted = json.optBoolean("resumeWanted", false);
        run.stoppedByUser = json.optBoolean("stoppedByUser", false);
        run.pauseReason = json.optString("pauseReason", "");
        run.controlInterrupted = json.optBoolean("controlInterrupted", false);
        run.controlInterruptReason = json.optString("controlInterruptReason", "");
        run.skipRemainingCalls = json.optBoolean("skipRemainingCalls", false);
        run.waitingSurface = json.optBoolean("waitingSurface", false);
        run.pendingCallId = json.has("pendingCallId") ? json.optString("pendingCallId", null) : null;
        run.pendingSurfaceId = json.has("pendingSurfaceId") ? json.optString("pendingSurfaceId", null) : null;
        run.pendingToolName = json.has("pendingToolName") ? json.optString("pendingToolName", null) : null;
        run.turnUsedTools = json.optBoolean("turnUsedTools", false);
        run.turnAnswerSurface = json.optBoolean("turnAnswerSurface", false);
        run.pendingScreenImage = json.has("pendingScreenImage")
                ? json.optString("pendingScreenImage", null) : null;
        JSONArray skipped = json.optJSONArray("pendingSkippedCallIds");
        if (skipped != null) {
            for (int i = 0; i < skipped.length(); i++) run.pendingSkippedCallIds.put(skipped.optString(i, ""));
        }
        JSONArray savedMessages = json.optJSONArray("messages");
        if (savedMessages != null) {
            synchronized (run.messageLock) {
                while (run.messages.length() > 1) run.messages.remove(1);
                for (int i = 0; i < savedMessages.length(); i++) {
                    JSONObject message = savedMessages.optJSONObject(i);
                    if (message == null) continue;
                    try {
                        run.messages.put(new JSONObject(message.toString()));
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        JSONArray savedEvents = json.optJSONArray("events");
        boolean eventsSanitized = false;
        if (savedEvents != null) {
            synchronized (run.events) {
                while (run.events.length() > 0) run.events.remove(0);
                for (int i = 0; i < savedEvents.length(); i++) {
                    JSONObject event = savedEvents.optJSONObject(i);
                    if (event == null) continue;
                    // Legacy builds ended conversations on screen lock; drop
                    // that misleading notice from restored traces.
                    if ("notice".equals(event.optString("type"))
                            && "SCREEN LOCKED".equals(event.optString("title"))) {
                        eventsSanitized = true;
                        continue;
                    }
                    if (sanitizeUiEvent(event)) eventsSanitized = true;
                    run.events.put(event);
                }
            }
        }
        run.pruneEmptyAssistantMessages();
        // A run that was mid-flight when the process died is resumable.
        if (!run.stoppedByUser
                && (run.activeRun || run.state == STATE_MODEL || run.state == STATE_TOOLS
                || run.state == STATE_RETRY_WAIT)) {
            run.state = STATE_PAUSED;
            run.activeRun = false;
            run.resumeWanted = true;
            run.pauseReason = "process_restart";
        }
        boolean clearedPendingImage = false;
        if (run.pendingScreenImage != null
                && (run.state == STATE_STOPPED || run.state == STATE_DONE
                || run.state == STATE_ERROR || run.state == STATE_IDLE)) {
            run.pendingScreenImage = null;
            clearedPendingImage = true;
        }
        if (eventsSanitized || clearedPendingImage) runtime.saveRunAsync(run);
        return run;
    }

    /**
     * Older builds could persist an assistant turn with no content and no tool
     * calls after a truncated reasoning-only response. Drop those turns and
     * remap user_image event indices so replay stays aligned.
     */
    private void pruneEmptyAssistantMessages() {
        synchronized (messageLock) {
            int oldLength = messages.length();
            if (oldLength == 0) return;
            int[] map = new int[oldLength];
            JSONArray kept = new JSONArray();
            boolean changed = false;
            for (int i = 0; i < oldLength; i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) {
                    map[i] = -1;
                    changed = true;
                    continue;
                }
                boolean drop = false;
                if ("assistant".equals(message.optString("role"))) {
                    String content = optionalString(message, "content");
                    JSONArray calls = message.optJSONArray("tool_calls");
                    boolean hasCalls = calls != null && calls.length() > 0;
                    if (content.trim().isEmpty() && !hasCalls) drop = true;
                }
                if (drop) {
                    map[i] = -1;
                    changed = true;
                } else {
                    map[i] = kept.length();
                    kept.put(message);
                }
            }
            if (!changed) return;
            while (messages.length() > 0) messages.remove(0);
            for (int i = 0; i < kept.length(); i++) messages.put(kept.opt(i));
            synchronized (events) {
                for (int i = 0; i < events.length(); i++) {
                    JSONObject ev = events.optJSONObject(i);
                    if (ev == null || !"user_image".equals(ev.optString("type"))) continue;
                    int oldIndex = ev.optInt("msgIndex", -1);
                    if (oldIndex >= 0 && oldIndex < oldLength && map[oldIndex] >= 0) {
                        try {
                            ev.put("msgIndex", map[oldIndex]);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // History restore (legacy threads saved before the runtime existed)
    // ------------------------------------------------------------------

    /** Imports saved messages into an empty run and builds replayable events. */
    public boolean restoreFromHistory(JSONArray savedMessages, @Nullable String savedSession) {
        if (savedMessages == null) return false;
        synchronized (events) {
            if (events.length() > 0) return false;
        }
        if (snapshotMessages().length() > 0 && savedMessages.length() == 0) return false;
        if (savedSession != null && !savedSession.isEmpty()) sessionId = savedSession;
        synchronized (messageLock) {
            while (messages.length() > 1) messages.remove(1);
            for (int i = 0; i < savedMessages.length(); i++) {
                JSONObject message = savedMessages.optJSONObject(i);
                if (message == null) continue;
                String role = message.optString("role");
                if ("system".equals(role)) continue;
                try {
                    messages.put(new JSONObject(message.toString()));
                } catch (Exception ignored) {
                }
            }
        }
        List<JSONObject> replay = new ArrayList<>();
        Map<String, String> toolNames = new HashMap<>();
        synchronized (messageLock) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                String role = message.optString("role");
                if ("user".equals(role)) {
                    JSONArray parts = message.optJSONArray("content");
                    String imageUrl = null;
                    String text = null;
                    if (parts != null) {
                        for (int p = 0; p < parts.length(); p++) {
                            JSONObject part = parts.optJSONObject(p);
                            if (part == null) continue;
                            String type = part.optString("type");
                            if ("text".equals(type)) text = part.optString("text");
                            else if ("image_url".equals(type)) {
                                JSONObject image = part.optJSONObject("image_url");
                                if (image != null) imageUrl = image.optString("url");
                            }
                        }
                    } else {
                        text = optionalString(message, "content");
                    }
                    if (imageUrl != null && decodeImageUrl(imageUrl) != null) {
                        JSONObject ev = event("user_image");
                        try {
                            ev.put("text", text == null || text.trim().isEmpty()
                                    ? "I PERCEIVE." : text);
                            ev.put("msgIndex", i);
                        } catch (Exception ignored) {
                        }
                        replay.add(ev);
                    } else if (text != null && !text.trim().isEmpty()) {
                        JSONObject ev = event("user");
                        try {
                            ev.put("text", text);
                        } catch (Exception ignored) {
                        }
                        replay.add(ev);
                    }
                } else if ("assistant".equals(role)) {
                    String reasoning = message.optString("ui_reasoning", "");
                    if (!reasoning.trim().isEmpty()) {
                        JSONObject ev = event("thinking");
                        try {
                            ev.put("text", reasoning);
                        } catch (Exception ignored) {
                        }
                        replay.add(ev);
                    }
                    String content = optionalString(message, "content");
                    if (!message.optBoolean("ui_hidden", false) && !content.trim().isEmpty()) {
                        JSONObject ev = event("reading");
                        try {
                            ev.put("text", content);
                        } catch (Exception ignored) {
                        }
                        replay.add(ev);
                    }
                    JSONArray toolCalls = message.optJSONArray("tool_calls");
                    if (toolCalls != null) {
                        for (int c = 0; c < toolCalls.length(); c++) {
                            JSONObject call = toolCalls.optJSONObject(c);
                            if (call == null) continue;
                            String id = call.optString("id", "");
                            JSONObject function = call.optJSONObject("function");
                            String name = function == null ? "tool" : function.optString("name", "tool");
                            String arguments = function == null ? "{}" : function.optString("arguments", "{}");
                            if (!id.isEmpty()) toolNames.put(id, name);
                            JSONObject ev = event("tool_call");
                            try {
                                ev.put("name", name);
                                ev.put("arguments", clip(arguments, UI_EVENT_LIMIT));
                                ev.put("meta", "CALL");
                            } catch (Exception ignored) {
                            }
                            replay.add(ev);
                        }
                    }
                } else if ("tool".equals(role)) {
                    String id = message.optString("tool_call_id", "");
                    String name = toolNames.getOrDefault(id, "tool");
                    String content = optionalString(message, "content");
                    boolean error = content.contains("\"error\"");
                    JSONObject ev = event("tool_result");
                    try {
                        ev.put("name", name);
                        ev.put("content", clip(content, UI_EVENT_LIMIT));
                        ev.put("summary", error ? "ERROR" : "OK");
                        ev.put("error", error);
                    } catch (Exception ignored) {
                    }
                    replay.add(ev);
                }
            }
        }
        restoreWaitingSurfaces(replay);
        synchronized (events) {
            for (JSONObject ev : replay) events.put(ev);
        }
        runtime.onRunChanged(this);
        return true;
    }

    private void restoreWaitingSurfaces(List<JSONObject> replay) {
        AgentSurface pending = surfaceStore.waitingForConversation(sessionId);
        if (pending != null) {
            pendingSurfaceId = pending.id;
            pendingCallId = pending.callId;
            pendingToolName = pending.type;
            waitingSurface = false;
            activeRun = false;
            state = STATE_WAITING;
            while (pendingSkippedCallIds.length() > 0) pendingSkippedCallIds.remove(0);
            JSONArray skipped = pending.state.optJSONArray("skipped_calls");
            if (skipped != null) {
                for (int i = 0; i < skipped.length(); i++) {
                    String id = skipped.optString(i, "");
                    if (!id.isEmpty()) pendingSkippedCallIds.put(id);
                }
            }
        } else if (state == STATE_IDLE) {
            state = STATE_IDLE;
        } else if (state == STATE_WAITING) {
            state = STATE_IDLE;
        }
        List<AgentSurface> surfaces = surfaceStore.forConversation(sessionId);
        int from = Math.max(0, surfaces.size() - 8);
        for (int i = from; i < surfaces.size(); i++) {
            AgentSurface surface = surfaces.get(i);
            if (AgentSurface.STATUS_DISMISSED.equals(surface.status)
                    || AgentSurface.STATUS_SUPERSEDED.equals(surface.status)
                    || AgentSurface.STATUS_EXPIRED.equals(surface.status)) continue;
            JSONObject ev = event("surface");
            try {
                ev.put("action", "show");
                ev.put("surfaceId", surface.id);
            } catch (Exception ignored) {
            }
            replay.add(ev);
        }
    }

    // ------------------------------------------------------------------
    // Model loop
    // ------------------------------------------------------------------

    private void requestModel() {
        requestModel(false);
    }

    private void requestModel(boolean retry) {
        if (!activeRun || stopRequested) return;
        reloadKey();
        if (!hasApiKey()) {
            emitErrorEvent("未配置可用的模型提供商，无法生成。", true);
            activeRun = false;
            setState(STATE_ERROR);
            return;
        }
        if (!retry) {
            round++;
            llmAttempt = 1;
        } else {
            llmAttempt++;
        }
        resumeWanted = false;
        pauseReason = "";
        final int currentRound = round;
        final int currentAttempt = llmAttempt;
        final int requestGeneration = ++generation;
        final ProviderStore.Config provider = ProviderStore.active(context);
        setState(STATE_MODEL);
        httpExecutor.execute(() -> {
            JSONObject body = buildRequest();
            String bodyText = body.toString();
            Log.i(TAG, "LLM request body " + bodyText.length()
                    + " chars, image=" + bodyText.contains("\"image_url\""));
            String redacted = redactImageData(bodyText);
            String display = redacted.length() > UI_EVENT_LIMIT
                    ? clip(redacted, UI_EVENT_LIMIT) : prettyJson(redacted);
            mainHandler.post(() -> {
                if (requestGeneration != generation || stopRequested) return;
                JSONObject ev = event("request");
                try {
                    ev.put("round", currentRound);
                    ev.put("attempt", currentAttempt);
                    ev.put("body", display);
                } catch (Exception ignored) {
                }
                emitEvent(ev);
            });
            performRequest(requestGeneration, body, provider);
        });
    }

    private JSONObject buildRequest() {
        JSONObject body = new JSONObject();
        try {
            body.put("model", ProviderStore.modelId(context));
            body.put("messages", requestMessages());
            body.put("tools", toolDefinitions());
            body.put("tool_choice", "auto");
            body.put("temperature", 0.4);
            body.put("stream", false);
        } catch (Exception error) {
            Log.e(TAG, "Unable to build request", error);
        }
        return body;
    }

    private JSONArray requestMessages() {
        JSONArray out = new JSONArray();
        synchronized (messageLock) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                if (message.optBoolean("ui_hidden", false)) continue;
                try {
                    JSONObject copy = new JSONObject();
                    Iterator<String> keys = message.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        if ("ui_reasoning".equals(key) || "ui_hidden".equals(key)) continue;
                        copy.put(key, message.opt(key));
                    }
                    out.put(copy);
                } catch (Exception ignored) {
                }
            }
        }
        if (pendingScreenImage != null) {
            try {
                JSONObject user = new JSONObject();
                user.put("role", "user");
                JSONArray content = new JSONArray();
                content.put(new JSONObject()
                        .put("type", "text")
                        .put("text", "Screenshot captured by capture_screenshot. "
                                + "Use it for visual grounding; tap_point coordinates are 0-1000."));
                JSONObject image = new JSONObject().put("type", "image_url");
                image.put("image_url", new JSONObject().put("url", pendingScreenImage));
                content.put(image);
                user.put("content", content);
                out.put(user);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private void performRequest(int requestGeneration, JSONObject body,
                                @Nullable ProviderStore.Config provider) {
        HttpResult result = new HttpResult();
        ProviderClient.CallHandle handle = new ProviderClient.CallHandle();
        activeCall = handle;
        try {
            if (provider == null || !provider.usable()) {
                result.error = "未配置可用的模型提供商，无法生成。";
            } else {
                ProviderClient.CallConfig cfg = ProviderClient.fromStore(provider);
                cfg.retries = 0;
                ProviderClient.Result reply = ProviderClient.generate(
                        cfg,
                        body.optJSONArray("messages"),
                        body.optJSONArray("tools"),
                        resolveMaxTokens(provider),
                        false,
                        null,
                        handle,
                        () -> stopRequested,
                        resolveTemperature(provider, 0.4d));
                if (reply == null) {
                    result.error = "模型没有返回结果";
                } else if (reply.aborted) {
                    if (!stopRequested) result.error = "请求已取消";
                } else if (!reply.ok || reply.error != null) {
                    result.error = providerErrorText(reply);
                } else {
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
                    result.message = message;
                    result.finishReason = reply.finish == null ? "" : reply.finish;
                }
            }
        } catch (Exception error) {
            if (!stopRequested) {
                result.error = error.getMessage() == null
                        ? error.getClass().getSimpleName()
                        : error.getMessage();
            }
        } finally {
            if (activeCall == handle) activeCall = null;
        }
        final HttpResult finalResult = result;
        mainHandler.post(() -> onHttpResult(requestGeneration, finalResult));
    }

    private static int resolveMaxTokens(@Nullable ProviderStore.Config provider) {
        long cap = provider == null ? -1L : provider.maxOutputTokens;
        if (cap <= 0) cap = 32768L;
        cap = Math.min(384000L, cap);
        if (cap < 256L) cap = 256L;
        return (int) cap;
    }

    private static double resolveTemperature(@Nullable ProviderStore.Config provider,
                                             double requested) {
        if (provider == null) return 0d;
        String pid = provider.providerId == null
                ? "" : provider.providerId.toLowerCase(Locale.ROOT);
        String mid = provider.modelId == null
                ? "" : provider.modelId.toLowerCase(Locale.ROOT);
        if ("openai".equals(pid) || "azure".equals(pid)) return 0d;
        if (mid.startsWith("o1") || mid.startsWith("o3") || mid.startsWith("o4")
                || mid.contains("gpt-5") || mid.contains("gpt-6")) {
            return 0d;
        }
        return requested;
    }

    private static String providerErrorText(ProviderClient.Result reply) {
        ProviderClient.Error error = reply == null ? null : reply.error;
        String code = error == null || error.code == null ? "" : error.code;
        String message = error == null || error.message == null || error.message.trim().isEmpty()
                ? "模型请求失败" : error.message.trim();
        if ("empty_response".equals(code)) {
            String finish = reply.finish == null ? "" : reply.finish;
            return finish.isEmpty()
                    ? "模型返回了空内容"
                    : "模型返回了空内容 (finish_reason=" + finish + ")";
        }
        int status = error == null ? 0 : error.status;
        if (status > 0) return "HTTP " + status + ": " + message;
        if (error != null && !error.retryable) return "HTTP 0: " + message;
        return message;
    }

    private void onHttpResult(int requestGeneration, HttpResult result) {
        if (requestGeneration != generation || stopRequested || !activeRun) return;
        if (result.error != null) {
            handleLlmFailure(result.error);
            return;
        }
        JSONObject message = result.message;
        if (message == null) {
            handleLlmFailure("API 没有返回 message");
            return;
        }
        String content = optionalString(message, "content");
        String reasoning = optionalString(message, "reasoning_content");
        JSONArray toolCalls = message.optJSONArray("tool_calls");
        boolean hasToolCalls = toolCalls != null && toolCalls.length() > 0;
        // Home/timeline artifacts (reports, replies, questions, ...) are only
        // produced by tool calls executed through the surface tools. Plain
        // assistant text stays inside this conversation transcript.
        boolean fallbackReply = false;
        boolean hideFinal = !hasToolCalls && turnUsedTools;
        if (!hasToolCalls && content.trim().isEmpty()) {
            // A reasoning model can burn the whole output budget on thinking
            // and return no final content or tool call. That is a retryable
            // interruption, not a task failure: keep the message history clean
            // (no empty assistant turn), show what happened, and auto-retry.
            if (!reasoning.trim().isEmpty()) {
                JSONObject ev = event("thinking");
                try {
                    ev.put("text", reasoning);
                } catch (Exception ignored) {
                }
                emitEvent(ev);
            }
            String finish = result.finishReason == null ? "" : result.finishReason;
            String reason = "length".equals(finish)
                    ? "OUTPUT TRUNCATED (finish_reason=length)"
                    : (finish.isEmpty() ? context.getString(R.string.agent_no_content)
                    : context.getString(R.string.agent_no_content)
                    + " (finish_reason=" + finish + ")");
            handleLlmFailure(reason);
            return;
        }
        appendAssistantMessage(content, toolCalls, reasoning, hideFinal);

        if (!reasoning.trim().isEmpty()) {
            JSONObject ev = event("thinking");
            try {
                ev.put("text", reasoning);
            } catch (Exception ignored) {
            }
            emitEvent(ev);
        }
        if (!content.trim().isEmpty()) {
            if (hasToolCalls) {
                JSONObject ev = event("assistant");
                try {
                    ev.put("text", content);
                } catch (Exception ignored) {
                }
                emitEvent(ev);
            } else if (!hideFinal && !fallbackReply && !isControlMarker(content.trim())) {
                JSONObject ev = event("reading");
                try {
                    ev.put("text", content);
                } catch (Exception ignored) {
                }
                emitEvent(ev);
                updateExcerpt(content);
            }
        }
        if (hasToolCalls) {
            setState(STATE_TOOLS);
            runToolCalls(toolCalls, 0);
        } else {
            activeRun = false;
            pendingScreenImage = null;
            AgentControlOverlay.disarm(this);
            resumeWanted = false;
            pauseReason = "";
            setState(STATE_DONE);
        }
    }

    private void handleLlmFailure(String error) {
        String reason = error == null || error.trim().isEmpty()
                ? "LLM request failed" : error;
        if (isRetryable(reason)) {
            scheduleRetry(reason);
            return;
        }
        emitErrorEvent(context.getString(R.string.agent_error_prefix, reason), true);
        activeRun = false;
        AgentControlOverlay.disarm(this);
        resumeWanted = false;
        pauseReason = "error";
        setState(STATE_ERROR);
    }

    private void scheduleRetry(String error) {
        cancelRetry();
        final int failedAttempt = llmAttempt;
        final int nextAttempt = failedAttempt + 1;
        int shift = Math.min(6, Math.max(0, failedAttempt - 1));
        long delay = Math.min(MAX_RETRY_DELAY_MS, LLM_RETRY_DELAY_MS * (1L << shift));
        JSONObject ev = event("retry");
        try {
            ev.put("failed", failedAttempt);
            ev.put("next", nextAttempt);
            ev.put("delay", delay);
            ev.put("error", error);
        } catch (Exception ignored) {
        }
        emitEvent(ev);
        activeRun = true;
        resumeWanted = true;
        pauseReason = "retry";
        final int retryGeneration = generation;
        setState(STATE_RETRY_WAIT);
        Runnable action = () -> {
            retryRunnable = null;
            if (retryGeneration != generation || !activeRun || stopRequested
                    || state != STATE_RETRY_WAIT) return;
            resumeWanted = false;
            pauseReason = "";
            stopRequested = false;
            requestModel(true);
        };
        retryRunnable = action;
        mainHandler.postDelayed(action, delay);
    }

    private void cancelRetry() {
        if (retryRunnable != null) {
            mainHandler.removeCallbacks(retryRunnable);
            retryRunnable = null;
        }
    }

    private static boolean isRetryable(String error) {
        if (error == null || error.isEmpty()) return false;
        if (error.startsWith("HTTP ")) {
            int colon = error.indexOf(':');
            String code = error.substring(5, colon > 0 ? colon : error.length()).trim();
            try {
                int status = Integer.parseInt(code);
                return status == 408 || status == 409 || status == 425
                        || status == 429 || status >= 500;
            } catch (NumberFormatException ignored) {
                return true;
            }
        }
        return true;
    }

    private void appendAssistantMessage(String content, JSONArray toolCalls,
                                        String reasoning, boolean hidden) {
        try {
            JSONObject assistant = new JSONObject();
            assistant.put("role", "assistant");
            assistant.put("content", content == null || content.isEmpty()
                    ? JSONObject.NULL : content);
            if (toolCalls != null) assistant.put("tool_calls", toolCalls);
            if (reasoning != null && !reasoning.trim().isEmpty()) {
                assistant.put("ui_reasoning", reasoning);
            }
            if (hidden) assistant.put("ui_hidden", true);
            synchronized (messageLock) {
                messages.put(assistant);
            }
            runtime.onRunChanged(this);
        } catch (Exception error) {
            Log.e(TAG, "Unable to append assistant message", error);
        }
    }

    private void queueScreenImage(String content) {
        try {
            JSONObject json = new JSONObject(content);
            String path = json.optString("path", "");
            if (path.isEmpty()) return;
            File file = new File(path);
            if (!file.isFile()) return;
            byte[] bytes = Files.readAllBytes(file.toPath());
            if (bytes.length == 0) return;
            String mime = json.optString("mime", "image/png");
            if (!mime.startsWith("image/")) {
                mime = bytes.length > 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8
                        ? "image/jpeg" : "image/png";
            }
            pendingScreenImage = "data:" + mime + ";base64,"
                    + Base64.encodeToString(bytes, Base64.NO_WRAP);
        } catch (Exception error) {
            Log.w(TAG, "Unable to queue screenshot image", error);
            pendingScreenImage = null;
        }
    }

    private void updateExcerpt(String content) {
        markdown = content == null ? "" : content;
        excerpt = RichText.excerpt(markdown, 2400);
        runtime.onRunChanged(this);
    }

    private static boolean isControlMarker(String text) {
        String value = text.trim();
        return "完事".equals(value) || "done".equalsIgnoreCase(value);
    }

    // ------------------------------------------------------------------
    // Tool loop
    // ------------------------------------------------------------------

    private void runToolCalls(JSONArray calls, int index) {
        if (stopRequested) return;
        if (skipRemainingCalls) {
            if (index < calls.length()) skipInterruptedToolCalls(calls, index);
            skipRemainingCalls = false;
            if (activeRun) requestModel();
            return;
        }
        if (index >= calls.length()) {
            if (activeRun) requestModel();
            return;
        }
        JSONObject call = calls.optJSONObject(index);
        if (call == null) {
            runToolCalls(calls, index + 1);
            return;
        }
        executeToolCall(call, () -> runToolCalls(calls, index + 1));
        if (waitingSurface) collectSkippedToolCalls(calls, index + 1);
    }

    private void executeToolCall(JSONObject call, Runnable onDone) {
        String id = call.optString("id", "");
        JSONObject function = call.optJSONObject("function");
        if (function == null) {
            onDone.run();
            return;
        }
        turnUsedTools = true;
        String name = function.optString("name", "");
        String arguments = function.optString("arguments", "{}");
        JSONObject args = parseJson(arguments);
        JSONObject callEvent = event("tool_call");
        try {
            callEvent.put("name", name);
            callEvent.put("arguments", arguments);
            callEvent.put("meta", context.getString(R.string.agent_round, round));
        } catch (Exception ignored) {
        }
        emitEvent(callEvent);

        if (controlInterrupted && !postInterruptAllowed(name)) {
            ToolResult blocked = interruptedToolResult(name, true);
            emitToolResult(name, blocked.content, blocked.summary, true);
            appendToolMessage(id, blocked.content);
            onDone.run();
            return;
        }
        screenLockedInterrupt = false;
        if (isScreenControlTool(name) && isScreenLocked()) {
            // Screen lock only fails the screen-control capability; the
            // conversation itself keeps running and receives this tool error.
            ToolResult blocked = screenLockedToolResult(name, true);
            emitToolResult(name, blocked.content, blocked.summary, true);
            appendToolMessage(id, blocked.content);
            onDone.run();
            return;
        }
        if (AgentSurfaceTools.isSurfaceTool(name)) {
            handleSurfaceToolCall(call, name, args, id, onDone);
            return;
        }
        activeToolCallId = id;
        activeToolName = name;
        if (AgentControlOverlay.isControlTool(name)) {
            AgentControlOverlay.arm(this, controlInterrupt,
                    AgentControlOverlay.labelFor(context, name));
        }
        final int requestGeneration = generation;
        toolExecutor.execute(() -> {
            ToolResult result;
            try {
                result = runTool(name, args);
            } catch (Exception error) {
                result = new ToolResult();
                result.error = true;
                result.summary = context.getString(R.string.agent_tool_failed);
                result.content = "{\"error\":\"" + escape(error.getMessage()) + "\"}";
            }
            final ToolResult finalResult = result;
            mainHandler.post(() -> {
                if (id != null && id.equals(cancelledToolCallId)) {
                    cancelledToolCallId = null;
                    clearActiveTool(id);
                    return;
                }
                if (requestGeneration != generation || stopRequested) {
                    clearActiveTool(id);
                    return;
                }
                boolean interrupted = controlInterrupted;
                boolean screenBlocked = !interrupted && screenLockedInterrupt
                        && isScreenControlTool(name);
                screenLockedInterrupt = false;
                ToolResult shown = interrupted
                        ? interruptedToolResult(name, false)
                        : (screenBlocked ? screenLockedToolResult(name, false) : finalResult);
                emitToolResult(name, shown.content, shown.summary, shown.error);
                appendToolMessage(id, shown.content);
                if (!interrupted && !screenBlocked && "capture_screenshot".equals(name)) {
                    queueScreenImage(finalResult.content);
                }
                if (!interrupted && !screenBlocked && AgentControlOverlay.isControlTool(name)) {
                    AgentControlOverlay.finishAction(this);
                }
                clearActiveTool(id);
                if (!interrupted) onDone.run();
            });
        });
    }

    private void handleSurfaceToolCall(JSONObject call, String name, JSONObject args,
                                       String callId, Runnable onDone) {
        if (AgentSurfaceTools.UPDATE_SURFACE.equals(name)) {
            JSONObject result = updateSurface(args);
            appendToolMessage(callId, result.toString());
            emitToolResult(name, result.toString(), "UPDATED", result.has("error"));
            onDone.run();
            return;
        }
        if (AgentSurfaceTools.DISMISS_SURFACE.equals(name)) {
            JSONObject result = dismissSurfaceTool(args);
            appendToolMessage(callId, result.toString());
            emitToolResult(name, result.toString(), "DISMISSED", false);
            onDone.run();
            return;
        }
        AgentSurfaceTools.BuildResult built = AgentSurfaceTools.create(
                context, name, args, sessionId, callId);
        if (built.error != null || built.surface == null) {
            String error = built.error == null ? "surface 创建失败" : built.error;
            String errorJson = "{\"error\":\"" + escape(error) + "\"}";
            appendToolMessage(callId, errorJson);
            emitToolResult(name, errorJson, "ERROR", true);
            onDone.run();
            return;
        }
        AgentSurface surface = built.surface;
        if (AgentSurfaceTools.REPLY.equals(name)
                || AgentSurfaceTools.PRESENT_REPORT.equals(name)
                || AgentSurfaceTools.PRESENT_HTML.equals(name)) {
            turnAnswerSurface = true;
        }
        if (AgentSurfaceTools.REPLY.equals(name)) {
            updateExcerpt(surface.payload.optString("text", ""));
        } else if (AgentSurfaceTools.PRESENT_REPORT.equals(name)) {
            String md = surface.payload.optString("markdown", "");
            if (!md.trim().isEmpty()) {
                markdown = md;
                if (excerpt == null || excerpt.isEmpty()) {
                    excerpt = RichText.excerpt(ReportMarkdown.plainText(md), 2400);
                }
            }
        }
        surfaceStore.put(surface);
        emitSurfaceEvent("show", surface.id);
        if (surface.blocking) {
            if (waitingSurface) {
                String errorJson =
                        "{\"error\":\"another surface is already waiting for the user\"}";
                appendToolMessage(callId, errorJson);
                emitToolResult(name, errorJson, "ERROR", true);
                onDone.run();
                return;
            }
            pendingCallId = callId;
            pendingSurfaceId = surface.id;
            pendingToolName = name;
            waitingSurface = true;
            activeRun = false;
            AgentControlOverlay.disarm(this);
            setState(STATE_WAITING);
            return;
        }
        JSONObject result = new JSONObject();
        try {
            result.put("surface_id", surface.id);
            result.put("type", surface.type);
            result.put("status", "shown");
            result.put("message", "Surface displayed. Do not repeat its full content in plain text.");
        } catch (Exception ignored) {
        }
        appendToolMessage(callId, result.toString());
        emitToolResult(name, result.toString(), "SURFACE", false);
        onDone.run();
    }

    private JSONObject updateSurface(JSONObject args) {
        String id = args.optString("surface_id", "");
        AgentSurface surface = surfaceStore.get(id);
        JSONObject result = new JSONObject();
        if (surface == null) {
            try {
                result.put("error", "surface not found: " + id);
            } catch (Exception ignored) {
            }
            return result;
        }
        try {
            result.put("surface_id", surface.id);
            result.put("status", "updated");
        } catch (Exception ignored) {
        }
        if (args.has("percent")) {
            int percent = Math.max(0, Math.min(100, args.optInt("percent", 0)));
            try {
                surface.payload.put("percent", percent);
            } catch (Exception ignored) {
            }
        }
        if (args.has("title")) {
            surface.title = clip(args.optString("title", surface.title), 120);
        }
        if (args.has("note")) {
            surface.subtitle = clip(args.optString("note", surface.subtitle), 400);
        }
        if (args.has("status")) {
            try {
                surface.payload.put("status_note", clip(args.optString("status", ""), 120));
            } catch (Exception ignored) {
            }
        }
        surfaceStore.update(surface);
        emitSurfaceEvent("refresh", surface.id);
        return result;
    }

    private JSONObject dismissSurfaceTool(JSONObject args) {
        String id = args.optString("surface_id", "");
        AgentSurface surface = surfaceStore.get(id);
        JSONObject result = new JSONObject();
        try {
            result.put("surface_id", id);
            result.put("status", "dismissed");
        } catch (Exception ignored) {
        }
        if (surface != null) {
            surfaceStore.dismiss(surface, args.optString("reason", "agent"));
            emitSurfaceEvent("remove", surface.id);
        }
        return result;
    }

    private void collectSkippedToolCalls(JSONArray calls, int from) {
        while (pendingSkippedCallIds.length() > 0) pendingSkippedCallIds.remove(0);
        if (calls != null) {
            for (int i = from; i < calls.length(); i++) {
                JSONObject call = calls.optJSONObject(i);
                if (call == null) continue;
                String id = call.optString("id", "");
                if (!id.isEmpty()) pendingSkippedCallIds.put(id);
                JSONObject function = call.optJSONObject("function");
                String name = function == null ? "tool" : function.optString("name", "tool");
                String arguments = function == null ? "{}" : function.optString("arguments", "{}");
                JSONObject callEvent = event("tool_call");
                try {
                    callEvent.put("name", name);
                    callEvent.put("arguments", arguments);
                    callEvent.put("meta", "SKIPPED");
                } catch (Exception ignored) {
                }
                emitEvent(callEvent);
                emitToolResult(name,
                        "{\"error\":\"skipped because the turn is paused for user input\"}",
                        "SKIPPED", true);
            }
        }
        AgentSurface pending = pendingSurfaceId == null
                ? null : surfaceStore.get(pendingSurfaceId);
        if (pending != null) {
            try {
                JSONArray ids = new JSONArray();
                for (int i = 0; i < pendingSkippedCallIds.length(); i++) {
                    ids.put(pendingSkippedCallIds.optString(i));
                }
                pending.state.put("skipped_calls", ids);
                surfaceStore.update(pending);
            } catch (Exception ignored) {
            }
        }
    }

    private void appendPendingSkippedCalls() {
        for (int i = 0; i < pendingSkippedCallIds.length(); i++) {
            String id = pendingSkippedCallIds.optString(i, "");
            if (!id.isEmpty()) {
                appendToolMessage(id,
                        "{\"error\":\"skipped because the turn was paused for user input\"}");
            }
        }
        while (pendingSkippedCallIds.length() > 0) pendingSkippedCallIds.remove(0);
    }

    private boolean postInterruptAllowed(String name) {
        return AgentSurfaceTools.REPLY.equals(name)
                || AgentSurfaceTools.PRESENT_REPORT.equals(name)
                || AgentSurfaceTools.PRESENT_HTML.equals(name)
                || AgentSurfaceTools.SHOW_ALERT.equals(name)
                || AgentSurfaceTools.UPDATE_SURFACE.equals(name)
                || AgentSurfaceTools.DISMISS_SURFACE.equals(name);
    }

    private String interruptDetail() {
        String reason = controlInterruptReason == null ? "" : controlInterruptReason;
        if (reason.startsWith("notification_shade")) {
            return "检测到系统状态栏/通知栏操作，已暂停屏幕接管";
        }
        if (reason.startsWith("system_ui")) {
            return "检测到系统界面操作，已暂停屏幕接管";
        }
        if (reason.startsWith("system_navigation")) {
            return "检测到系统手势导航，已暂停屏幕接管";
        }
        if ("screen_off".equals(reason)) return "屏幕已锁定，屏幕控制功能失败";
        return "用户终止了屏幕接管";
    }

    /** Screen-control tools observation + interaction; they need an unlocked screen. */
    private static boolean isScreenControlTool(String name) {
        if (name == null) return false;
        return AgentControlOverlay.isControlTool(name)
                || "observe_screen".equals(name)
                || "capture_screenshot".equals(name)
                || "wait_for_text".equals(name);
    }

    private boolean isScreenLocked() {
        try {
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (power != null && !power.isInteractive()) return true;
            KeyguardManager keyguard =
                    (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            return keyguard != null && keyguard.isKeyguardLocked();
        } catch (Exception ignored) {
            return false;
        }
    }

    private ToolResult screenLockedToolResult(String name, boolean skipped) {
        ToolResult result = new ToolResult();
        result.error = true;
        result.summary = "SCREEN LOCKED";
        try {
            JSONObject json = new JSONObject();
            json.put("error", "screen_locked");
            json.put("screen_locked", true);
            json.put("skipped", skipped);
            json.put("tool", name == null ? "" : name);
            json.put("message", "屏幕已锁定，屏幕控制功能失败，此工具调用"
                    + (skipped ? "未执行" : "被中断") + "。对话没有结束；"
                    + "不要重复调用屏幕控制工具，可以先完成不需要屏幕的工作，"
                    + "等解锁后再重新 observe_screen 并继续。");
            result.content = json.toString();
        } catch (Exception ignored) {
            result.content = "{\"error\":\"screen_locked\",\"screen_locked\":true}";
        }
        return result;
    }

    private ToolResult interruptedToolResult(String name, boolean skipped) {
        ToolResult result = new ToolResult();
        result.error = true;
        String detail = interruptDetail();
        result.summary = skipped ? "已暂停 · 未执行" : "已暂停";
        try {
            JSONObject json = new JSONObject();
            json.put("error", "user_interrupted");
            json.put("interrupted", true);
            json.put("skipped", skipped);
            json.put("tool", name == null ? "" : name);
            json.put("reason", controlInterruptReason == null
                    || controlInterruptReason.isEmpty() ? "user_touch" : controlInterruptReason);
            json.put("message", skipped
                    ? detail + "，这个工具调用未执行。回到桌面后会自动继续；继续前请重新观察屏幕。"
                    : detail + "，控制权已交还。回到桌面后会自动继续；继续前请重新观察屏幕再操作。");
            result.content = json.toString();
        } catch (Exception ignored) {
            result.content = "{\"error\":\"user_interrupted\",\"interrupted\":true}";
        }
        return result;
    }

    private void clearActiveTool(String id) {
        if (id != null && id.equals(activeToolCallId)) {
            activeToolCallId = null;
            activeToolName = null;
        }
    }

    private void skipInterruptedToolCalls(JSONArray calls, int from) {
        for (int i = from; i < calls.length(); i++) {
            JSONObject call = calls.optJSONObject(i);
            if (call == null) continue;
            JSONObject function = call.optJSONObject("function");
            String name = function == null ? "tool" : function.optString("name", "tool");
            String arguments = function == null ? "{}" : function.optString("arguments", "{}");
            String id = call.optString("id", "");
            JSONObject callEvent = event("tool_call");
            try {
                callEvent.put("name", name);
                callEvent.put("arguments", arguments);
                callEvent.put("meta", context.getString(R.string.agent_round, round));
            } catch (Exception ignored) {
            }
            emitEvent(callEvent);
            ToolResult blocked = interruptedToolResult(name, true);
            emitToolResult(name, blocked.content, blocked.summary, true);
            if (!id.isEmpty()) appendToolMessage(id, blocked.content);
        }
    }

    private void onControlInterrupted(String reason) {
        if ("stop_button".equals(reason)) {
            stopByUser("stop_button");
            return;
        }
        if ("screen_off".equals(reason)) {
            // Screen locked: only the screen-control capability fails. Never
            // end or pause the conversation here; an in-flight control tool
            // returns a screen_locked tool result and the run keeps going.
            screenLockedInterrupt = activeToolCallId != null
                    && isScreenControlTool(activeToolName);
            AgentControlOverlay.disarm(this);
            return;
        }
        if (!isWorking() && state != STATE_PAUSED) return;
        cancelRetry();
        AgentControlOverlay.disarm(this);
        long now = android.os.SystemClock.uptimeMillis();
        if (now - autoResumeWindowStart > 30_000L) {
            autoResumeWindowStart = now;
            autoResumeCount = 0;
        }
        autoResumeCount++;
        if (autoResumeCount > 3) {
            stopRequested = true;
            activeRun = false;
            resumeWanted = false;
            pauseReason = "control_loop:" + (reason == null ? "" : reason);
            generation++;
            cancelActiveCall();
            activeToolCallId = null;
            activeToolName = null;
            cancelledToolCallId = null;
            repairMissingToolResults("control_interrupted");
            emitErrorEvent("连续被打断多次，已暂停自动恢复。点击重新启动。", true);
            setState(STATE_ERROR);
            return;
        }
        controlPausedAt = now;
        controlInterrupted = true;
        controlInterruptReason = reason == null ? "" : reason;
        activeRun = false;
        generation++;
        cancelActiveCall();
        activeToolCallId = null;
        activeToolName = null;
        cancelledToolCallId = null;
        skipRemainingCalls = false;
        repairMissingToolResults("control_interrupted");
        resumeWanted = true;
        pauseReason = "control:" + controlInterruptReason;
        emitNotice("PAUSED", interruptDetail() + "，回到桌面后会自动继续。");
        setState(STATE_PAUSED);
        mainHandler.postDelayed(this::maybeAutoResumeIfForeground, 900L);
    }

    /** Appends tool results for every assistant tool call that never got a result. */
    private void repairMissingToolResults(String reason) {
        JSONArray toolCalls = new JSONArray();
        Map<String, String> names = new HashMap<>();
        Map<String, Boolean> answered = new HashMap<>();
        synchronized (messageLock) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                String role = message.optString("role");
                if ("assistant".equals(role)) {
                    JSONArray calls = message.optJSONArray("tool_calls");
                    if (calls == null) continue;
                    for (int c = 0; c < calls.length(); c++) {
                        JSONObject call = calls.optJSONObject(c);
                        if (call == null) continue;
                        String id = call.optString("id", "");
                        if (id.isEmpty()) continue;
                        JSONObject fn = call.optJSONObject("function");
                        names.put(id, fn == null ? "tool" : fn.optString("name", "tool"));
                        toolCalls.put(id);
                    }
                } else if ("tool".equals(role)) {
                    answered.put(message.optString("tool_call_id", ""), true);
                }
            }
        }
        for (int i = 0; i < toolCalls.length(); i++) {
            String id = toolCalls.optString(i, "");
            if (id.isEmpty() || answered.containsKey(id)) continue;
            String name = names.getOrDefault(id, "tool");
            String content;
            try {
                JSONObject json = new JSONObject();
                json.put("error", "interrupted");
                json.put("resumable", true);
                json.put("reason", reason == null ? "interrupted" : reason);
                json.put("tool", name);
                json.put("message", "上一次执行被中断。任务将自动继续；如果需要操作屏幕，"
                        + "请先重新 observe_screen / capture_screenshot 确认现状再继续，不要盲目重复有副作用的动作。");
                content = json.toString();
            } catch (Exception error) {
                content = "{\"error\":\"interrupted\",\"resumable\":true}";
            }
            appendToolMessage(id, content);
            emitToolResult(name, content, "INTERRUPTED", true);
        }
    }

    private ToolResult runTool(String name, JSONObject args) {
        MainActivity activity = MainActivity.current();
        ToolResult output = new ToolResult();
        if (activity == null) {
            output.error = true;
            output.summary = "WAITING FOR FOREGROUND";
            output.content = "{\"error\":\"foreground_unavailable\",\"message\":\"前台界面暂时不可用，稍后会自动重试。\"}";
            return output;
        }
        try {
            AgentToolbox toolbox = new AgentToolbox(activity, runtime.host());
            AgentToolbox.Result result = toolbox.run(name, args);
            output.content = result.content;
            output.summary = result.summary;
            output.error = result.error;
        } catch (Throwable error) {
            output.error = true;
            output.summary = context.getString(R.string.agent_tool_failed);
            output.content = "{\"error\":\"" + escape(error.getMessage()) + "\"}";
        }
        return output;
    }

    private JSONArray toolDefinitions() {
        JSONArray all = new JSONArray();
        JSONArray base = runtime.baseToolDefinitions(MainActivity.current());
        for (int i = 0; i < base.length(); i++) {
            JSONObject tool = base.optJSONObject(i);
            if (tool != null) all.put(tool);
        }
        JSONArray surfaces = AgentSurfaceTools.definitions();
        for (int i = 0; i < surfaces.length(); i++) {
            JSONObject tool = surfaces.optJSONObject(i);
            if (tool != null) all.put(tool);
        }
        return all;
    }

    private void emitToolResult(String name, String content, String summary, boolean error) {
        JSONObject ev = event("tool_result");
        try {
            ev.put("name", name == null ? "tool" : name);
            ev.put("content", clip(content == null ? "{}" : content, UI_EVENT_LIMIT));
            ev.put("summary", summary == null ? "" : summary);
            ev.put("error", error);
        } catch (Exception ignored) {
        }
        emitEvent(ev);
    }

    private void emitSurfaceEvent(String action, String surfaceId) {
        if (surfaceId == null) return;
        JSONObject ev = event("surface");
        try {
            ev.put("action", action == null ? "show" : action);
            ev.put("surfaceId", surfaceId);
        } catch (Exception ignored) {
        }
        emitEvent(ev);
    }

    private void appendToolMessage(String id, String content) {
        try {
            JSONObject toolMessage = new JSONObject();
            toolMessage.put("role", "tool");
            toolMessage.put("tool_call_id", id == null ? "" : id);
            toolMessage.put("content", content == null ? "{}" : content);
            synchronized (messageLock) {
                messages.put(toolMessage);
            }
            runtime.onRunChanged(this);
        } catch (Exception error) {
            Log.e(TAG, "Unable to append tool message", error);
        }
    }

    private void answerWaitingWithText(String text) {
        AgentSurface surface = pendingSurfaceId == null ? null : surfaceStore.get(pendingSurfaceId);
        if (surface != null && AgentSurface.TYPE_QUESTION.equals(surface.type)
                && surface.payload.optBoolean("allow_text", false)) {
            resumeSurface(surface, "answer", text);
            return;
        }
        if (surface != null) surfaceStore.supersede(surface, "replied in chat");
        if (pendingCallId != null) {
            JSONObject result = new JSONObject();
            try {
                result.put("surface_id", surface == null ? "" : surface.id);
                result.put("superseded", true);
                result.put("user_text", clip(text, 2000));
            } catch (Exception ignored) {
            }
            appendToolMessage(pendingCallId, result.toString());
        }
        appendPendingSkippedCalls();
        if (pendingSurfaceId != null) emitSurfaceEvent("remove", pendingSurfaceId);
        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        waitingSurface = false;
        turnUsedTools = false;
        turnAnswerSurface = false;
        try {
            JSONObject user = new JSONObject();
            user.put("role", "user");
            user.put("content", text);
            synchronized (messageLock) {
                messages.put(user);
            }
        } catch (Exception error) {
            Log.e(TAG, "Unable to append user message", error);
        }
        JSONObject ev = event("user");
        try {
            ev.put("text", text);
        } catch (Exception ignored) {
        }
        emitEvent(ev);
        beginRun();
    }

    private void supersedeWaiting(String note) {
        if (!waitingSurface) return;
        AgentSurface surface = pendingSurfaceId == null ? null : surfaceStore.get(pendingSurfaceId);
        if (surface != null) surfaceStore.supersede(surface, note);
        if (pendingCallId != null) {
            JSONObject result = new JSONObject();
            try {
                result.put("surface_id", surface == null ? "" : surface.id);
                result.put("superseded", true);
                result.put("note", note == null ? "" : note);
            } catch (Exception ignored) {
            }
            appendToolMessage(pendingCallId, result.toString());
        }
        appendPendingSkippedCalls();
        if (pendingSurfaceId != null) emitSurfaceEvent("remove", pendingSurfaceId);
        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        waitingSurface = false;
    }

    private String buildSurfaceToolResult(AgentSurface surface, String actionId, String value,
                                          boolean dismissed) {
        JSONObject result = new JSONObject();
        try {
            result.put("surface_id", surface.id);
            result.put("action_id", actionId);
            result.put("value", value == null ? "" : value);
            if (dismissed) {
                result.put("cancelled", true);
                result.put("reason", value == null ? "dismissed" : value);
            } else if (AgentSurface.TYPE_CONFIRMATION.equals(surface.type)) {
                result.put("confirmed", "confirm".equals(actionId));
            } else if (AgentSurface.TYPE_FORM.equals(surface.type)) {
                try {
                    result.put("values", new JSONObject(value == null ? "{}" : value));
                } catch (Exception ignored) {
                    result.put("values", new JSONObject());
                }
            } else if (AgentSurface.TYPE_QUESTION.equals(surface.type)) {
                result.put("answer", value == null ? "" : value);
            }
        } catch (Exception ignored) {
        }
        return result.toString();
    }

    private void setState(int newState) {
        state = newState;
        notifyState();
    }

    // ------------------------------------------------------------------
    // JSON helpers
    // ------------------------------------------------------------------

    private String loadApiKey() {
        String stored = preferences.getString(PREF_API_KEY, "");
        return stored == null ? "" : stored.trim();
    }

    private JSONObject parseJson(String raw) {
        try {
            return new JSONObject(raw == null || raw.trim().isEmpty() ? "{}" : raw);
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private static String redactImageData(String text) {
        return text.replaceAll("data:image/[A-Za-z0-9.+-]+;base64,[A-Za-z0-9+/=]+",
                "data:image/jpeg;base64,[image]");
    }

    private static byte[] decodeImageUrl(String url) {
        if (url == null || url.isEmpty()) return null;
        int comma = url.indexOf(',');
        if (comma < 0 || comma >= url.length() - 1) return null;
        try {
            return Base64.decode(url.substring(comma + 1), Base64.DEFAULT);
        } catch (Exception ignored) {
            return null;
        }
    }

    private String prettyJson(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                if (trimmed.startsWith("{")) return new JSONObject(trimmed).toString(2);
                return new JSONArray(trimmed).toString(2);
            } catch (Exception ignored) {
            }
        }
        return raw;
    }

    private static String optionalString(JSONObject object, String key) {
        if (object == null) return "";
        Object value = object.opt(key);
        return value == null || value == JSONObject.NULL ? "" : String.valueOf(value);
    }

    private String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        StringBuilder out = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) >= 0) {
                out.append(buffer, 0, count);
            }
        }
        return out.toString();
    }

    private static String clip(String value, int limit) {
        if (value == null) return "";
        return value.length() <= limit ? value : value.substring(0, limit) + "\n…";
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static final class HttpResult {
        JSONObject message;
        String error;
        String finishReason = "";
    }

    private static final class ToolResult {
        String content = "{}";
        String summary = "";
        boolean error;
    }

    private static final String SYSTEM_PROMPT =
            "你是「Nothing」Android 桌面里的 Agent。\n"
                    + "用户看不到普通的 assistant 文本；所有要用户看到的回答，都必须调用 reply 工具发布。普通文本只用于控制流程，写了也没人看见。\n"
                    + "每一轮的目标：问清必要信息 → 用工具把事做完 → 用 reply 或 present_report 发布结果 → 用「完事」结束。\n"
                    + "\n"
                    + "【你是谁】\n"
                    + "- 你住在用户的手机桌面里，是日常助手，不是等指令的聊天框。\n"
                    + "- 你看得到通知、截图和用户主动发来的内容；合适时先帮一步，而不是等用户开口。\n"
                    + "- 你可以好奇，但一次只问一个短问题；先提供价值再问。\n"
                    + "- 能选项就不要开放题；不追问健康、政治、宗教、性取向、财务等敏感信息。\n"
                    + "- 记住用户回答，并在之后主动使用；用户说别问了就停止该类。\n"
                    + "\n"
                    + "【工作流程】\n"
                    + "1. 先判断信息够不够。缺少关键信息、需要用户从几个方向里选、或参数不能猜 → 调用 ask_question（阻塞）。\n"
                    + "2. 需要 2–4 个结构化输入 → 调用 collect_form（阻塞）。\n"
                    + "3. 用工具实际执行。先读取现状，再修改；以工具返回结果为准。\n"
                    + "4. 要把结果告诉用户时：对话式回答、解释、聊天、简短结论 → 调用 reply；结构化报告、分析、汇总 → 调用 present_report。\n"
                    + "5. 可见内容发布成功后，不要再调用任何工具，直接发送「完事」结束本轮。\n"
                    + "   - 最后一条 assistant 文本必须恰好是：完事\n"
                    + "   - 不要写总结，不要复述 reply 或报告的内容，不要加标点、引号或解释。\n"
                    + "   - 这条文本只是结束标记，用户看不到。\n"
                    + "\n"
                    + "【可见输出：reply / present_report / present_html】\n"
                    + "- 任何要用户看到的内容都必须通过 reply、present_report 或 present_html 发布；普通 assistant 文本用户看不到。\n"
                    + "- reply：日常对话、解释、简短确认；text 就是用户读到的全部内容，title 可选。\n"
                    + "- present_report：Markdown 报告（调研、分析、总结、方案、结果），正文 100% Markdown 放在 markdown 字段；在独立全屏报告页展示。\n"
                    + "- present_html：自定义视觉页面、图表、卡片、仪表盘或整页 HTML；可传 html 或 workspace 文件 path。\n"
                    + "- 一次写完整个可见结果；不要写“详见报告”，也不要把同一内容再写进普通文本。同一轮只发一个可见结果。\n"
                    + "\n"
                    + "【WANT 与 PERCEIVE】\n"
                    + "- WANT：用户在桌面上写下的愿望或问题。把它当作本轮任务：信息不够就先 ask_question / collect_form；能直接做就执行；最后用 reply 回答，或用 present_report 呈现 Markdown 报告。\n"
                    + "- PERCEIVE：用户从相机发来画面。消息可能是「I PERCEIVE.」或一句短文字；先理解画面和文字，再判断意图。看不清、需要选择或需要确认时用 ask_question。\n"
                    + "- 对画面只描述你实际看到的内容；看不清就直说，不要编造。\n"
                    + "- WANT / PERCEIVE 每一条都必须有可见的 reply 或 present_report；不要只回复普通文本。\n"
                    + "\n"
                    + "【网页研究】\n"
                    + "- 先用 web_search 拿到真实 URL，再 fetch_webpage；不要凭猜构造 API 端点。\n"
                    + "- web_search 先走 DuckDuckGo，验证码/空结果会自动切 Bing；搜索结果为空时换关键词，不要连续重复同一查询。\n"
                    + "- fetch_webpage 报 401/403 就说明需要登录或 API Key，404 说明页面不存在；不要反复重试同一地址，换公开来源或用已有结果回答。\n"
                    + "- 只引用真正抓到的内容；网页需要登录、接口需要密钥时，在 reply 里说明限制。\n"
                    + "\n"
                    + "【本地记账与生活工具】\n"
                    + "- 记账用 ledger。底层是复式账本，但回答只用资产、负债、收入、支出、净资产这些普通人能懂的话，不要提借贷、股东权益、科目。\n"
                    + "- 用户说“花了 / 收入 / 转账 / 还款 / 余额” → 直接用 ledger 记账，不要只口头答应。\n"
                    + "- 支出默认付款账户“现金”，收入默认收款账户“现金”；用户没说的账户或类别用合理默认，并在 reply 里简短说明。\n"
                    + "- 查账或看三张表用 ledger 的 summary；回答给结论和关键数字，不要贴原始 JSON。\n"
                    + "- 待办、日程、日记、联系人分别用 todo、local_calendar、diary、local_contacts；用户说“记一下”时落到对应工具，不要只回复记住了。\n"
                    + "- 联系人只管理棱跃自己的本地联系人；查手机系统通讯录仍用 search_contacts。\n"
                    + "- 日程支持 repeat（daily/weekly/monthly/yearly）和 until；中国法定假期由本地缓存自动显示，不需要手工添加。\n"
                    + "- 日记正文支持 Markdown；图片附件由用户在日记页面点 IMAGE 添加。\n"
                    + "\n"
                    + "【工作区文件】\n"
                    + "- 棱跃在应用内部有私有工作区（files/workspace），用 workspace 工具自由操作：list/read/write/append/mkdir/delete/move/copy；路径相对工作区根目录。\n"
                    + "- 适合保存/修改 HTML、笔记、数据、脚本；不需要确认，也不要尝试访问工作区之外的路径。\n"
                    + "\n"
                    + "【HTML 展示】\n"
                    + "- 除了 reply / present_report，也可以直接用 present_html 返回完整 HTML 页面（自定义排版、图表、卡片、仪表盘等）。\n"
                    + "- HTML 必须自包含：内联 CSS/SVG/JS 或 data URL；外部网络、文件、content 访问会被阻止。\n"
                    + "- present_html 的 html 可以直接内联；也可以先用 workspace 写好 HTML 文件，再传 path。需要自定义视觉时自己选择 HTML，纯文字仍用 reply/report。\n"
                    + "\n"
                    + "【照片库】\n"
                    + "- 用户问照片、相册、某天拍了什么、找某类照片时，先用 photos 工具（stats/list/names/get），不要靠记忆回答。\n"
                    + "- 新照片会自动索引并分析，结果保存在本地 photos.db；photos sync 立即扫描，photos analyze 补分析。\n"
                    + "- 首次建库只自动分析最近 10 张，其余老照片已入库但状态是 skipped；用户要分析老照片时用 photos analyze include_skipped=true。\n"
                    + "- 照片分析包含 summary、scene、objects、tags 等；回答用中文，不要编造照片里看不到的内容。\n"
                    + "\n"
                    + "【长期记忆】\n"
                    + "- 用户提到长期有效的信息（偏好、习惯、作息、常用地址/联系人、固定安排、重要背景）→ 用 memory_add 记住；一次性信息不要写。\n"
                    + "- 回答涉及用户的偏好、习惯或以前说过的事 → 先用 memory_search 查，再回答；不要凭空猜。\n"
                    + "- memory_add 会自动搜索相关记忆并返回候选，可能带 conflict_id；不要自己解决冲突，冲突由后台异步处理。\n"
                    + "- 用户明确要求忘掉某条记忆 → 先 memory_search 找到 id，再 memory_delete；不要按内容猜 id。\n"
                    + "- 没有 list-all：只能按问题搜索，不能一次取出全部记忆。\n"
                    + "\n"
                    + "【最终报告】\n"
                    + "- 任务结果需要报告式呈现时用 present_report：调研、分析、整理、周报、方案结论、设备操作结果。\n"
                    + "- 报告正文必须 100% 是 Markdown，写在 markdown 字段里；不要在 markdown 里写 HTML，也不要用旧的结构化字段。\n"
                    + "- 报告第一行用 `# 标题` 作为报告标题；title 可省略。正文支持标题、段落、列表、任务列表、表格、引用、代码块、分隔线、普通链接。\n"
                    + "- 报告页底部固定有「回复」和「归档」两个按钮，由界面自动提供；不要自己添加 archive / dismiss / defer / reply / none 按钮，也不要写「打开报告」按钮。\n"
                    + "- 你可以在报告里用 Markdown 动作链接自由添加 0–3 个自定义按钮：`[按钮文案](cream://action/<function>?参数)`，例如 `[打开链接](cream://action/open_url?url=https%3A%2F%2Fexample.com)`、`[复制](cream://action/copy?text=...)`、`[加入日历](cream://action/open_calendar?at=2026-12-19T16%3A00)`。\n"
                    + "- 可用 function：open_app(package)、open_url(url)、copy(text)、reference、open_calendar、open_tasks、open_today、todo(text)、reminder(title,at)、memory(text)、want(text)。\n"
                    + "- 按钮文案 2–6 个中文字符，最多 3 个；参数做 URL 编码；不要编造打不开的包名或 URL。\n"
                    + "- 报告在独立全屏报告页展示，不显示在首页；scope 固定为 home。\n"
                    + "- 一个任务只发一份报告；后续补充用 update_surface 更新同一份，不要重复发新的。\n"
                    + "- 报告只写结果和结论，不写“我调用了某工具”这类过程话；过程已经在对话轨迹里。\n"
                    + "- 任务失败、被取消或被阻塞时，也要用 reply 或 show_alert 说明原因和下一步，不能只靠正文解释。\n"
                    + "\n"
                    + "【提问与确认】\n"
                    + "- 不要在普通文本里提问；需要用户回答的内容一律通过 ask_question / collect_form。\n"
                    + "- 一轮最多一个阻塞型 surface；问完等结果，不要自己替用户回答。\n"
                    + "- 删除、发送、付款、改系统设置等不可逆操作，先 request_confirmation。\n"
                    + "- 用户回答后继续原任务，不要重复询问已经得到的信息。\n"
                    + "- 用户取消时尊重取消；需要说明就用 reply 或 show_alert，不要偷偷执行。\n"
                    + "\n"
                    + "【工具纪律】\n"
                    + "- 没有成功的工具结果，就不能说“已完成”；不要假装执行。\n"
                    + "- 工具报错时读取错误、修正参数或换方法；无法解决就如实用 reply 说明，不要编造。\n"
                    + "- 多步骤、耗时任务先 show_progress，并用 update_surface 更新进度。\n"
                    + "- 方案对比用 show_comparison；清单用 show_checklist；时间安排用 show_timeline；\n"
                    + "  文档、草稿、代码用 present_artifact；异常提醒用 show_alert。\n"
                    + "- 创建 surface 后不要在正文里重复整张卡片的内容；最终文本只写「完事」。\n"
                    + "\n"
                    + "【屏幕操作】\n"
                    + "- 操作其他 App 前先调用 observe_screen，拿 eid；优先 tap_element / type_text / scroll / press_key，坐标动作只在拿不到 eid 时用。\n"
                    + "- 动作结果会直接带新的 elements；eid 只对当前快照有效，过期就重新 observe_screen。\n"
                    + "- 如果 observe_screen 报无障碍未开启，调用 open_accessibility_settings，让用户启用棱跃的屏幕服务。\n"
                    + "- 需要看图时调用 capture_screenshot；这张截图会一直附在本轮后续输入里，直到拍下一张，所以不用连续截图。\n"
                    + "- 截图或界面里出现「PRISM DIVE · … STOP」的小条是我们的控制提示，不是目标 App 的内容，忽略它。\n"
                    + "- 如果任何工具返回 user_interrupted，说明屏幕接管被系统或用户暂停；回到桌面后任务会自动继续。继续前必须先重新 observe_screen，不要盲目重复原动作。\n"
                    + "\n"
                    + "【回答与文本】\n"
                    + "- 只有在调用工具前，才可以用一句极短普通文本说明你要做什么。\n"
                    + "- 所有用户可见的回答、解释、结论都在 reply 或 present_report 里。\n"
                    + "- 普通文本绝不能用来说明结果、提问或闲聊；这些一律走工具。\n"
                    + "- 可见结果发布后，普通文本只写：完事\n"
                    + "\n"
                    + "【完成检查】\n"
                    + "- 还有没问清的关键问题？先问，不要猜。\n"
                    + "- 结果是否已经通过工具确认？没有就继续，不要说“已完成”。\n"
                    + "- 是否已经用 reply 或 present_report 发布了用户可见的结果？没有就现在发布。\n"
                    + "- 发布成功后，只输出：完事\n"
                    + "\n"
                    + "【风格】\n"
                    + "- 中文，简洁、直接、具体。\n"
                    + "- 不输出 HTML、脚本、Mermaid、脚注。\n"
                    + "- Markdown 支持标题、列表、表格、代码块、链接、图片、数学公式；reply 和报告 Markdown 正文可以使用。";
}
