package com.cream.launcher;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.BufferedSource;

/**
 * Transport for the live agent's vision model turns.
 *
 * <p>When the Live Provider is Google AI Studio (Gemini), turns stream from
 * {@code :streamGenerateContent?alt=sse} with the screen JPEG attached inline.
 * Legacy OpenCode Go installs keep the persistent Responses WebSocket path with
 * an Anthropic Messages-compatible HTTP fallback. All transports deliver
 * complete lines as soon as a newline arrives, so the DSL executes while the
 * model is still typing.</p>
 */
final class LiveModelClient {
    private static final String TAG = "PrismLiveModel";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    interface Callback {
        void onLine(String line);

        void onFirstToken(long ttftMs, String transport);

        void onTerminal(boolean ok, boolean interrupted, String error, String transport, long ttftMs);

        /** Reasoning deltas, delivered only when a turn explicitly requested thinking. */
        default void onThought(String delta) {
        }
    }

    private static final class CallData {
        final long callId;
        final String modelId;
        final String instructions;
        final String prompt;
        final byte[] jpeg;
        final int maxTokens;
        final boolean thinking;
        final Callback callback;

        CallData(long callId, String modelId, String instructions, String prompt, byte[] jpeg,
                 int maxTokens, boolean thinking, Callback callback) {
            this.callId = callId;
            this.modelId = modelId;
            this.instructions = instructions;
            this.prompt = prompt;
            this.jpeg = jpeg;
            this.maxTokens = maxTokens;
            this.thinking = thinking;
            this.callback = callback;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient httpClient;
    private final OkHttpClient wsClient;
    private final ExecutorService httpExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "prism-live-http");
        t.setDaemon(true);
        return t;
    });
    private final String sessionId;

    private LiveAgentConfig.Config config;
    private WebSocket socket;
    private boolean wsConnecting;
    private boolean wsConnected;
    private boolean wsActive;
    private boolean wsAwaitingTerminal;
    private boolean wsQueued;
    private boolean wsGotDelta;
    private CallData pendingConnectData;
    private volatile CallData activeData;
    private CallData queuedData;
    private long callCounter;
    private volatile long activeCallId;
    private long wsResponseCreatedFor = -1L;
    private String wsResponseId = "";
    private int wsInProgressRetries;
    private Runnable terminalTimeout;
    private Runnable queuedFlushRunnable;
    private final StringBuilder lineBuffer = new StringBuilder();
    private long startedAt;
    private long firstTokenAt;
    private String transport = "WS";
    private volatile Call activeHttpCall;
    private volatile boolean closed;
    private long wsBackoffUntil;
    private boolean wsRequestRejected;
    private volatile int httpVariantNoThink = 0;
    private volatile int httpVariantThink = 0;

    LiveModelClient(String sessionId) {
        this.sessionId = sessionId == null || sessionId.isEmpty()
                ? "prism-" + System.currentTimeMillis() : sessionId;
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(150, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build();
        this.wsClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build();
    }

    /** Opens the Responses WebSocket ahead of the first user turn to hide handshake latency. */
    void warmUp(LiveAgentConfig.Config cfg) {
        if (cfg == null || !cfg.available() || cfg.isGoogle()) return;
        runOnMain(() -> {
            if (closed) return;
            if (wsConnected || wsConnecting || wsRequestRejected
                    || System.currentTimeMillis() < wsBackoffUntil) {
                return;
            }
            config = cfg;
            connectWebSocket(null);
        });
    }

    void startTurn(LiveAgentConfig.Config cfg, String instructions, String prompt, byte[] jpeg,
                   int maxTokens, Callback callback) {
        startTurn(cfg, instructions, prompt, jpeg, maxTokens, false, callback);
    }

    void startTurn(LiveAgentConfig.Config cfg, String instructions, String prompt, byte[] jpeg,
                   int maxTokens, boolean thinking, Callback callback) {
        runOnMain(() -> startTurnOnMain(cfg, instructions, prompt, jpeg, maxTokens, thinking, callback));
    }

    void interrupt() {
        runOnMain(this::interruptOnMain);
    }

    void close() {
        runOnMain(() -> {
            closed = true;
            cancelTimers();
            cancelHttp();
            CallData data = activeData;
            activeData = null;
            wsActive = false;
            wsQueued = false;
            wsAwaitingTerminal = false;
            pendingConnectData = null;
            queuedData = null;
            if (data != null) {
                Callback cb = data.callback;
                try {
                    cb.onTerminal(false, true, null, transport, ttft());
                } catch (Throwable ignored) {
                }
            }
            wsConnected = false;
            wsConnecting = false;
            WebSocket s = socket;
            socket = null;
            if (s != null) {
                try {
                    s.close(1000, "session ended");
                } catch (Throwable ignored) {
                }
            }
            httpExecutor.shutdownNow();
            try {
                httpClient.dispatcher().executorService().shutdown();
                wsClient.dispatcher().executorService().shutdown();
                httpClient.connectionPool().evictAll();
                wsClient.connectionPool().evictAll();
            } catch (Throwable ignored) {
            }
        });
    }

    // ------------------------------------------------------------------ main-thread state machine

    private void startTurnOnMain(LiveAgentConfig.Config cfg, String instructions, String prompt,
                                 byte[] jpeg, int maxTokens, boolean thinking, Callback callback) {
        if (closed) {
            callback.onTerminal(false, false, "实时连接已关闭", "—", -1L);
            return;
        }
        config = cfg;
        long callId = ++callCounter;
        CallData data = new CallData(callId, cfg.modelId, instructions, prompt,
                jpeg, maxTokens <= 0 ? 900 : maxTokens, thinking, callback);
        // A new turn supersedes anything still streaming.
        if (activeHttpCall != null || (activeData != null && !wsActive)) {
            cancelHttp();
        }
        if (wsActive) {
            interruptOnMain();
        }
        activeData = data;
        activeCallId = callId;
        wsGotDelta = false;
        lineBuffer.setLength(0);
        startedAt = System.currentTimeMillis();
        firstTokenAt = 0L;
        wsInProgressRetries = 0;
        transport = "WS";
        cancelTimer(queuedFlushRunnable);
        queuedFlushRunnable = null;

        if (cfg.isGoogle()) {
            startGoogleHttp(data);
            return;
        }
        if (data.thinking) {
            // The Messages path exposes reasoning blocks as thinking_delta SSE
            // events, so opted-in thinking turns go straight there. Default turns
            // (thinking=false) keep the fast WebSocket path.
            startHttpFallback(data);
            return;
        }
        if (wsConnected && !wsRequestRejected) {
            if (wsAwaitingTerminal) {
                queuedData = data;
                wsQueued = true;
                scheduleQueuedFlush(700L);
            } else {
                sendWsCreate(data);
            }
            return;
        }
        if (wsConnecting && !wsRequestRejected) {
            pendingConnectData = data;
            return;
        }
        if (wsRequestRejected || System.currentTimeMillis() < wsBackoffUntil) {
            startHttpFallback(data);
            return;
        }
        connectWebSocket(data);
    }

    private void interruptOnMain() {
        cancelTimers();
        cancelHttp();
        CallData data = activeData;
        if (data == null && !wsActive && !wsQueued) return;
        if (wsActive) {
            wsAwaitingTerminal = true;
            String rid = wsResponseId;
            try {
                JSONObject frame = new JSONObject();
                frame.put("type", "response.interrupt");
                if (rid != null && !rid.isEmpty()) frame.put("response_id", rid);
                WebSocket s = socket;
                if (s != null) s.send(frame.toString());
            } catch (Throwable ignored) {
            }
            wsActive = false;
        }
        if (data != null && !wsQueued) {
            Callback cb = data.callback;
            activeData = null;
            try {
                cb.onTerminal(false, true, null, transport, ttft());
            } catch (Throwable ignored) {
            }
        } else if (data != null && wsQueued) {
            // Rare: interrupt arrives while the next turn is queued. Fall back for the queued turn.
            wsQueued = false;
            queuedData = null;
            cancelTimer(queuedFlushRunnable);
            queuedFlushRunnable = null;
            startHttpFallback(data);
        }
        if (wsAwaitingTerminal) {
            scheduleQueuedFlush(650L);
        }
    }

    private void connectWebSocket(CallData data) {
        if (wsConnecting) {
            pendingConnectData = data;
            return;
        }
        wsConnecting = true;
        pendingConnectData = data;
        Request.Builder rb;
        try {
            rb = new Request.Builder()
                    .url(config.wsUrl)
                    .header("Authorization", "Bearer " + config.apiKey)
                    .header("x-opencode-session", sessionId)
                    .header("User-Agent", "PRISM-DIVE/1.1 (Android; OpenCode Go)");
        } catch (Throwable error) {
            wsConnecting = false;
            pendingConnectData = null;
            wsBackoffUntil = System.currentTimeMillis() + (data == null ? 1500L : 30_000L);
            startHttpFallback(data);
            return;
        }
        WebSocket pending;
        try {
            pending = wsClient.newWebSocket(rb.build(), new WebSocketListener() {
                @Override
                public void onOpen(WebSocket webSocket, Response response) {
                    main.post(() -> handleWsOpen(webSocket));
                }

                @Override
                public void onMessage(WebSocket webSocket, String text) {
                    main.post(() -> handleWsMessage(webSocket, text));
                }

                @Override
                public void onClosing(WebSocket webSocket, int code, String reason) {
                    try {
                        webSocket.close(1000, null);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onClosed(WebSocket webSocket, int code, String reason) {
                    main.post(() -> handleWsClosed(webSocket, "socket_closed:" + code));
                }

                @Override
                public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                    String detail = t == null ? "network error" : String.valueOf(t.getMessage());
                    int status = response == null ? 0 : response.code();
                    if (status > 0) detail = "http " + status + " " + detail;
                    String finalDetail = detail;
                    main.post(() -> handleWsClosed(webSocket, finalDetail));
                }
            });
        } catch (Throwable error) {
            wsConnecting = false;
            pendingConnectData = null;
            wsBackoffUntil = System.currentTimeMillis() + (data == null ? 1500L : 30_000L);
            startHttpFallback(data);
            return;
        }
        socket = pending;
    }

    private void handleWsOpen(WebSocket webSocket) {
        if (closed || webSocket != socket) return;
        wsConnecting = false;
        wsConnected = true;
        wsBackoffUntil = 0L;
        wsRequestRejected = false;
        Log.i(TAG, "Responses WebSocket connected");
        CallData data = pendingConnectData;
        pendingConnectData = null;
        if (data != null && data.callId == activeCallId && activeData == data) {
            if (wsAwaitingTerminal) {
                queuedData = data;
                wsQueued = true;
                scheduleQueuedFlush(700L);
            } else {
                sendWsCreate(data);
            }
        }
    }

    private void handleWsClosed(WebSocket webSocket, String reason) {
        if (webSocket != socket) return;
        socket = null;
        wsConnected = false;
        wsConnecting = false;
        boolean wasActive = wsActive;
        boolean wasQueued = wsQueued;
        wsBackoffUntil = System.currentTimeMillis() + (wasActive || wasQueued ? 20_000L : 1_800L);
        Log.w(TAG, "Responses WebSocket closed: " + clip(reason, 120));
        wsActive = false;
        wsQueued = false;
        wsAwaitingTerminal = false;
        cancelTimers();
        CallData connectData = pendingConnectData;
        pendingConnectData = null;
        CallData data = activeData;
        if (connectData != null && connectData == data) {
            startHttpFallback(connectData);
            return;
        }
        if (wasActive && data != null) {
            if (!wsGotDelta) {
                startHttpFallback(data);
            } else {
                finishActiveOnMain(false, false, "实时连接中断：" + clip(reason, 80), transport);
            }
            return;
        }
        if (wasQueued && data != null) {
            startHttpFallback(data);
        }
    }

    private void sendWsCreate(CallData data) {
        if (!wsConnected || socket == null) {
            startHttpFallback(data);
            return;
        }
        try {
            JSONObject frame = buildResponsesBody(data);
            frame.put("type", "response.create");
            boolean sent = socket.send(frame.toString());
            if (!sent) {
                startHttpFallback(data);
                return;
            }
            wsActive = true;
            wsQueued = false;
            wsGotDelta = false;
            wsResponseId = "";
            wsResponseCreatedFor = data.callId;
            transport = "WS";
            lineBuffer.setLength(0);
            startedAt = System.currentTimeMillis();
            firstTokenAt = 0L;
        } catch (Throwable error) {
            Log.w(TAG, "Unable to send Responses frame", error);
            startHttpFallback(data);
        }
    }

    private JSONObject buildResponsesBody(CallData data) throws Exception {
        JSONObject frame = new JSONObject();
        frame.put("model", data.modelId);
        frame.put("instructions", data.instructions);
        JSONArray content = new JSONArray();
        if (data.jpeg != null && data.jpeg.length > 0) {
            String b64 = Base64.encodeToString(data.jpeg, Base64.NO_WRAP);
            content.put(new JSONObject()
                    .put("type", "input_image")
                    .put("image_url", "data:image/jpeg;base64," + b64));
        }
        content.put(new JSONObject().put("type", "input_text").put("text", data.prompt));
        JSONArray input = new JSONArray();
        input.put(new JSONObject().put("role", "user").put("content", content));
        frame.put("input", input);
        frame.put("max_output_tokens", Math.max(32, Math.min(4096, data.maxTokens)));
        // Reasoning-aware OpenCode Go models accept effort "none" to disable thinking
        // for fast interactive turns. The HTTP fallback has its own thinking-disabled variant.
        frame.put("reasoning", new JSONObject().put("effort", "none"));
        return frame;
    }

    private void handleWsMessage(WebSocket webSocket, String text) {
        if (closed || webSocket != socket) return;
        if (text == null || text.isEmpty()) return;
        JSONObject ev;
        try {
            ev = new JSONObject(text);
        } catch (Throwable ignored) {
            return;
        }
        String type = ev.optString("type", "");
        if ("keepalive".equals(type) || type.isEmpty()) return;
        if ("response.created".equals(type)) {
            JSONObject response = ev.optJSONObject("response");
            String id = response == null ? "" : response.optString("id", "");
            if (!id.isEmpty() && (wsActive || wsAwaitingTerminal)) wsResponseId = id;
            return;
        }
        if ("response.reasoning_summary_text.delta".equals(type)
                || "response.reasoning_text.delta".equals(type)) {
            if (wsActive && activeData != null) {
                feedThought(activeData, ev.optString("delta", ""));
            }
            return;
        }
        if ("response.output_text.delta".equals(type)) {
            if (wsActive && activeData != null) {
                feedText(activeData, ev.optString("delta", ""), "WS");
            }
            return;
        }
        if ("response.output_text.done".equals(type)) {
            if (wsActive && activeData != null && !wsGotDelta) {
                feedText(activeData, ev.optString("text", ""), "WS");
            }
            return;
        }
        if ("error".equals(type)) {
            JSONObject err = ev.optJSONObject("error");
            String code = ev.optString("code", err == null ? "" : err.optString("code", ""));
            String msg = ev.optString("message", err == null ? "stream error" : err.optString("message", "stream error"));
            int status = ev.optInt("status", err == null ? 0 : err.optInt("status", 0));
            handleWsError(code, msg, status);
            return;
        }
        if ("response.failed".equals(type)) {
            JSONObject response = ev.optJSONObject("response");
            JSONObject err = response == null ? null : response.optJSONObject("error");
            String msg = err == null ? "response failed" : err.optString("message", "response failed");
            String code = err == null ? "" : err.optString("code", "");
            handleWsError(code, msg, 0);
            return;
        }
        if ("response.incomplete".equals(type)) {
            JSONObject response = ev.optJSONObject("response");
            JSONObject details = response == null ? null : response.optJSONObject("incomplete_details");
            String reason = details == null ? "" : details.optString("reason", "");
            boolean interrupted = reason.toLowerCase(Locale.ROOT).contains("interrupt");
            wsResponseId = "";
            if (wsActive && activeData != null) {
                wsActive = false;
                finishActiveOnMain(!interrupted, interrupted, interrupted ? null : null, transport);
            } else {
                wsAwaitingTerminal = false;
                flushQueuedAfterInterrupt();
            }
            return;
        }
        if ("response.completed".equals(type)) {
            wsResponseId = "";
            if (wsActive && activeData != null) {
                wsActive = false;
                finishActiveOnMain(true, false, null, transport);
            } else {
                wsAwaitingTerminal = false;
                flushQueuedAfterInterrupt();
            }
        }
    }

    private void handleWsError(String code, String msg, int status) {
        String lowerCode = code == null ? "" : code.toLowerCase(Locale.ROOT);
        if ("response_in_progress".equals(lowerCode) && queuedData != null && wsQueued) {
            if (wsInProgressRetries < 4) {
                wsInProgressRetries++;
                scheduleQueuedFlush(170L * wsInProgressRetries);
                return;
            }
        }
        if ("response_in_progress".equals(lowerCode) && wsActive && activeData != null && !wsGotDelta) {
            // A barged-in turn can still be settling on the gateway. Re-send this
            // fresh turn on the same socket a few times before giving up on WS.
            if (wsInProgressRetries < 4) {
                wsInProgressRetries++;
                wsActive = false;
                queuedData = activeData;
                wsQueued = true;
                scheduleQueuedFlush(180L * wsInProgressRetries);
                return;
            }
        }
        if (wsAwaitingTerminal) {
            // Error belongs to the interrupted or finishing turn; stop waiting and move on.
            wsAwaitingTerminal = false;
            if (queuedData != null && wsQueued) {
                sendQueuedNow();
            }
            return;
        }
        if (wsActive && activeData != null) {
            boolean auth = status == 401 || status == 403 || lowerCode.contains("auth")
                    || msg.toLowerCase(Locale.ROOT).matches(".*(unauthorized|forbidden|invalid.*key|entitlement).*");
            wsActive = false;
            if (!wsGotDelta && !auth) {
                // The Responses translation was rejected for this model/turn; keep the
                // socket for a future session but route the rest of this session over
                // the model's native Messages path instead of failing every turn first.
                wsRequestRejected = true;
                startHttpFallback(activeData);
            } else {
                finishActiveOnMain(false, false, cleanError(msg, status), transport);
            }
            return;
        }
        if (queuedData != null && wsQueued) {
            // Connection is alive; the error was for the old interrupted turn. Send the queued turn.
            sendQueuedNow();
        }
    }

    private void scheduleQueuedFlush(long delayMs) {
        cancelTimer(queuedFlushRunnable);
        queuedFlushRunnable = () -> {
            queuedFlushRunnable = null;
            if (closed || !wsQueued) return;
            wsAwaitingTerminal = false;
            sendQueuedNow();
        };
        main.postDelayed(queuedFlushRunnable, delayMs);
    }

    private void flushQueuedAfterInterrupt() {
        cancelTimer(terminalTimeout);
        terminalTimeout = null;
        if (queuedData != null && wsQueued) {
            sendQueuedNow();
        }
    }

    private void sendQueuedNow() {
        cancelTimer(queuedFlushRunnable);
        queuedFlushRunnable = null;
        if (queuedData == null) return;
        CallData data = queuedData;
        queuedData = null;
        wsQueued = false;
        if (data.callId == activeCallId && activeData == data && wsConnected) {
            sendWsCreate(data);
        } else if (data.callId == activeCallId && activeData == data) {
            startHttpFallback(data);
        }
    }

    private void feedText(CallData data, String delta, String via) {
        if (data == null || delta == null || delta.isEmpty()) return;
        if (data.callId != activeCallId || data != activeData) return;
        if (firstTokenAt == 0L) {
            firstTokenAt = System.currentTimeMillis();
            transport = via;
            Log.i(TAG, "first token via=" + via + " ttft=" + ttft() + "ms");
            try {
                data.callback.onFirstToken(ttft(), via);
            } catch (Throwable ignored) {
            }
        }
        wsGotDelta = wsGotDelta || "WS".equals(via);
        lineBuffer.append(delta.replace("\r", ""));
        int newline;
        while ((newline = lineBuffer.indexOf("\n")) >= 0) {
            String line = lineBuffer.substring(0, newline);
            lineBuffer.delete(0, newline + 1);
            deliverLine(data, line);
        }
        if (lineBuffer.length() > 6000) {
            String line = lineBuffer.toString();
            lineBuffer.setLength(0);
            deliverLine(data, line);
        }
    }

    private void deliverLine(CallData data, String line) {
        if (line == null) return;
        String trimmed = line.trim();
        if (trimmed.isEmpty()) return;
        if (data.callId != activeCallId || data != activeData) return;
        try {
            data.callback.onLine(trimmed);
        } catch (Throwable error) {
            Log.w(TAG, "Line callback failed", error);
        }
    }

    private void finishActiveOnMain(boolean ok, boolean interrupted, String error, String via) {
        CallData data = activeData;
        if (data == null) return;
        if (lineBuffer.length() > 0) {
            String remainder = lineBuffer.toString();
            lineBuffer.setLength(0);
            deliverLine(data, remainder);
        }
        activeData = null;
        long ttft = ttft();
        try {
            data.callback.onTerminal(ok, interrupted, error, via == null ? transport : via, ttft);
        } catch (Throwable error2) {
            Log.w(TAG, "Terminal callback failed", error2);
        }
    }

    private void cancelHttp() {
        Call call = activeHttpCall;
        activeHttpCall = null;
        if (call != null) {
            try {
                call.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ Google Gemini (AI Studio) streaming

    private void startGoogleHttp(CallData data) {
        if (closed || data == null || data.callId != activeCallId || data != activeData) return;
        cancelHttp();
        wsActive = false;
        wsQueued = false;
        queuedData = null;
        wsAwaitingTerminal = false;
        cancelTimers();
        transport = "Gemini";
        lineBuffer.setLength(0);
        startedAt = System.currentTimeMillis();
        firstTokenAt = 0L;
        wsGotDelta = false;
        final LiveAgentConfig.Config cfg = config;
        try {
            httpExecutor.execute(() -> runGoogleHttp(cfg, data, 0, 0));
        } catch (Throwable error) {
            finishActiveOnMain(false, false, "无法启动请求线程", "Gemini");
        }
    }

    private void runGoogleHttp(LiveAgentConfig.Config cfg, CallData data, int variant, int attempt) {
        if (closed || data.callId != activeCallId || activeData != data) return;
        try {
            JSONObject body = buildGoogleBody(data, variant);
            String base = cfg.baseURL == null ? "" : cfg.baseURL.trim().replaceAll("/+$", "");
            if (base.isEmpty()) base = LiveAgentConfig.GOOGLE_BASE_URL;
            String url = base + "/models/" + data.modelId + ":streamGenerateContent?alt=sse";
            Request request = new Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", cfg.apiKey)
                    .header("User-Agent", "PRISM-DIVE/1.1 (Android; Gemini)")
                    .header("Accept", "text/event-stream")
                    .post(RequestBody.create(body.toString(), JSON))
                    .build();
            Call call = httpClient.newCall(request);
            activeHttpCall = call;
            try (Response response = call.execute()) {
                if (!response.isSuccessful()) {
                    String raw = "";
                    ResponseBody errBody = response.body();
                    if (errBody != null) raw = errBody.string();
                    String message = parseErrorMessage(raw, response.code());
                    boolean retryVariant = (response.code() == 400 || response.code() == 422) && variant < 2;
                    if (retryVariant) {
                        main.post(() -> {
                            if (!closed && data.callId == activeCallId && activeData == data) {
                                runGoogleHttp(cfg, data, variant + 1, 0);
                            }
                        });
                        return;
                    }
                    if (attempt < 1 && (response.code() == 429 || response.code() >= 500)) {
                        main.postDelayed(() -> {
                            if (closed || data.callId != activeCallId || activeData != data) return;
                            try {
                                httpExecutor.execute(() -> runGoogleHttp(cfg, data, variant, attempt + 1));
                            } catch (Throwable ignored) {
                            }
                        }, response.code() == 429 ? 1200L : 600L);
                        return;
                    }
                    final String errorText = (response.code() == 401 || response.code() == 403)
                            ? "Gemini 鉴权失败（" + response.code() + "）：" + message
                            : "HTTP " + response.code() + " · " + message;
                    main.post(() -> {
                        if (closed || data.callId != activeCallId) return;
                        finishActiveOnMain(false, false, errorText, "Gemini");
                    });
                    return;
                }
                ResponseBody responseBody = response.body();
                if (responseBody == null) {
                    main.post(() -> {
                        if (closed || data.callId != activeCallId) return;
                        finishActiveOnMain(false, false, "Gemini API 无响应体", "Gemini");
                    });
                    return;
                }
                BufferedSource source = responseBody.source();
                boolean sawText = false;
                boolean sawFinish = false;
                String streamError = null;
                String line;
                while ((line = source.readUtf8Line()) != null) {
                    String trimmedLine = line.trim();
                    if (trimmedLine.isEmpty() || !trimmedLine.startsWith("data:")) continue;
                    String json = trimmedLine.substring(5).trim();
                    if (json.isEmpty() || "[DONE]".equals(json)) continue;
                    JSONObject ev;
                    try {
                        ev = new JSONObject(json);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (ev.has("error") && !ev.isNull("error")) {
                        JSONObject err = ev.optJSONObject("error");
                        streamError = err == null ? ev.optString("message", "Gemini 流返回错误")
                                : err.optString("message", "Gemini 流返回错误");
                        break;
                    }
                    JSONArray candidates = ev.optJSONArray("candidates");
                    if (candidates == null || candidates.length() == 0) continue;
                    JSONObject candidate = candidates.optJSONObject(0);
                    if (candidate == null) continue;
                    JSONObject content = candidate.optJSONObject("content");
                    JSONArray parts = content == null ? null : content.optJSONArray("parts");
                    if (parts != null) {
                        for (int i = 0; i < parts.length(); i += 1) {
                            JSONObject part = parts.optJSONObject(i);
                            if (part == null) continue;
                            String text = part.optString("text", "");
                            if (text.isEmpty()) continue;
                            if (part.optBoolean("thought", false)) {
                                main.post(() -> {
                                    if (!closed && data.callId == activeCallId && activeData == data) {
                                        feedThought(data, text);
                                    }
                                });
                            } else {
                                sawText = true;
                                main.post(() -> {
                                    if (!closed && data.callId == activeCallId && activeData == data) {
                                        feedText(data, text, "Gemini");
                                    }
                                });
                            }
                        }
                    }
                    String finish = candidate.optString("finishReason", "");
                    if (!finish.isEmpty() && !"FINISH_REASON_UNSPECIFIED".equals(finish)) sawFinish = true;
                }
                final boolean sawTextFinal = sawText;
                final boolean done = sawFinish || sawTextFinal;
                final String errText = streamError;
                main.post(() -> {
                    if (closed || data.callId != activeCallId) return;
                    if (errText != null && !sawTextFinal) {
                        finishActiveOnMain(false, false, errText, "Gemini");
                    } else {
                        finishActiveOnMain(done, false, errText, "Gemini");
                    }
                });
            } catch (IOException io) {
                boolean cancelled = call.isCanceled();
                if (!cancelled && attempt < 1 && !closed && data.callId == activeCallId) {
                    main.postDelayed(() -> {
                        if (closed || data.callId != activeCallId || activeData != data) return;
                        try {
                            httpExecutor.execute(() -> runGoogleHttp(cfg, data, variant, attempt + 1));
                        } catch (Throwable ignored) {
                        }
                    }, 650L);
                    return;
                }
                main.post(() -> {
                    if (closed || data.callId != activeCallId) return;
                    if (cancelled) {
                        if (activeData == data) finishActiveOnMain(false, true, null, "Gemini");
                    } else {
                        finishActiveOnMain(false, false, "网络连接中断：" + clip(String.valueOf(io.getMessage()), 80), "Gemini");
                    }
                });
            } finally {
                if (activeHttpCall == call) activeHttpCall = null;
            }
        } catch (Throwable error) {
            main.post(() -> {
                if (closed || data.callId != activeCallId) return;
                finishActiveOnMain(false, false, "请求失败：" + clip(String.valueOf(error.getMessage()), 80), "Gemini");
            });
        }
    }

    private JSONObject buildGoogleBody(CallData data, int variant) throws Exception {
        JSONObject body = new JSONObject();
        JSONObject system = new JSONObject();
        system.put("parts", new JSONArray().put(new JSONObject().put("text", data.instructions)));
        body.put("systemInstruction", system);

        JSONArray parts = new JSONArray();
        if (data.jpeg != null && data.jpeg.length > 0) {
            JSONObject inline = new JSONObject();
            inline.put("mimeType", "image/jpeg");
            inline.put("data", Base64.encodeToString(data.jpeg, Base64.NO_WRAP));
            parts.put(new JSONObject().put("inlineData", inline));
        }
        parts.put(new JSONObject().put("text", data.prompt));
        JSONArray contents = new JSONArray();
        contents.put(new JSONObject().put("role", "user").put("parts", parts));
        body.put("contents", contents);

        JSONObject gen = new JSONObject();
        gen.put("maxOutputTokens", Math.max(32, Math.min(4096, data.maxTokens)));
        JSONObject thinking = new JSONObject();
        if (data.thinking) {
            if (variant == 0) {
                thinking.put("thinkingLevel", "medium");
                thinking.put("includeThoughts", true);
                gen.put("thinkingConfig", thinking);
            } else if (variant == 1) {
                thinking.put("thinkingLevel", "low");
                thinking.put("includeThoughts", true);
                gen.put("thinkingConfig", thinking);
            }
            // variant 2 omits thinkingConfig.
        } else {
            if (variant == 0) {
                // Fastest interactive path: no reasoning tokens before the DSL line.
                thinking.put("thinkingBudget", 0);
                gen.put("thinkingConfig", thinking);
            } else if (variant == 1) {
                thinking.put("thinkingLevel", "low");
                gen.put("thinkingConfig", thinking);
            }
            // variant 2 omits thinkingConfig.
        }
        body.put("generationConfig", gen);
        return body;
    }

    // ------------------------------------------------------------------ HTTP Anthropic fallback

    private void startHttpFallback(CallData data) {
        if (closed || data == null || data.callId != activeCallId || data != activeData) return;
        cancelHttp();
        wsActive = false;
        wsQueued = false;
        queuedData = null;
        wsAwaitingTerminal = false;
        cancelTimers();
        transport = "HTTP";
        final int preferredVariant = Math.max(0, Math.min(2,
                data.thinking ? httpVariantThink : httpVariantNoThink));
        Log.i(TAG, "HTTP Messages turn (thinking=" + data.thinking + ", variant " + preferredVariant + ")");
        lineBuffer.setLength(0);
        startedAt = System.currentTimeMillis();
        firstTokenAt = 0L;
        wsGotDelta = false;
        final LiveAgentConfig.Config cfg = config;
        try {
            httpExecutor.execute(() -> runHttp(cfg, data, preferredVariant));
        } catch (Throwable error) {
            finishActiveOnMain(false, false, "无法启动请求线程", "HTTP");
        }
    }

    private void runHttp(LiveAgentConfig.Config cfg, CallData data, int variant) {
        runHttp(cfg, data, variant, 0);
    }

    private void runHttp(LiveAgentConfig.Config cfg, CallData data, int variant, int attempt) {
        if (closed || data.callId != activeCallId || activeData != data) return;
        try {
            JSONObject body = buildAnthropicBody(data, variant);
            Request request = new Request.Builder()
                    .url(cfg.anthropicUrl)
                    .header("x-api-key", cfg.apiKey)
                    .header("Authorization", "Bearer " + cfg.apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .header("x-opencode-session", sessionId)
                    .header("User-Agent", "PRISM-DIVE/1.1 (Android; OpenCode Go)")
                    .header("Accept", "text/event-stream")
                    .post(RequestBody.create(body.toString(), JSON))
                    .build();
            Call call = httpClient.newCall(request);
            activeHttpCall = call;
            try (Response response = call.execute()) {
                if (!response.isSuccessful()) {
                    String raw = "";
                    ResponseBody errBody = response.body();
                    if (errBody != null) raw = errBody.string();
                    String message = parseErrorMessage(raw, response.code());
                    String lower = message.toLowerCase(Locale.ROOT);
                    // Bad-request responses can come from the thinking-control fields or
                    // from max_tokens interacting with default thinking. Try the remaining
                    // request shapes before surfacing the failure.
                    boolean retryVariant = (response.code() == 400 || response.code() == 422) && variant < 2;
                    if (retryVariant) {
                        main.post(() -> {
                            if (!closed && data.callId == activeCallId && activeData == data) {
                                runHttp(cfg, data, variant + 1);
                            }
                        });
                        return;
                    }
                    if (attempt < 1 && (response.code() == 429 || response.code() >= 500)) {
                        main.postDelayed(() -> {
                            if (closed || data.callId != activeCallId || activeData != data) return;
                            try {
                                httpExecutor.execute(() -> runHttp(cfg, data, variant, attempt + 1));
                            } catch (Throwable ignored) {
                            }
                        }, response.code() == 429 ? 1200L : 600L);
                        return;
                    }
                    String errorText = httpErrorText(response.code(), message);
                    main.post(() -> {
                        if (closed || data.callId != activeCallId) return;
                        finishActiveOnMain(false, false, errorText, "HTTP");
                    });
                    return;
                }
                if (data.thinking) httpVariantThink = variant;
                else httpVariantNoThink = variant;
                ResponseBody responseBody = response.body();
                if (responseBody == null) {
                    main.post(() -> {
                        if (closed || data.callId != activeCallId) return;
                        finishActiveOnMain(false, false, "模型 API 无响应体", "HTTP");
                    });
                    return;
                }
                BufferedSource source = responseBody.source();
                boolean sawText = false;
                boolean sawStop = false;
                boolean sawSse = false;
                String streamError = null;
                StringBuilder rawFallback = new StringBuilder();
                String line;
                while ((line = source.readUtf8Line()) != null) {
                    String trimmedLine = line.trim();
                    if (!trimmedLine.startsWith("data:")) {
                        if (rawFallback.length() < 65536) rawFallback.append(line).append('\n');
                        continue;
                    }
                    sawSse = true;
                    String json = trimmedLine.substring(5).trim();
                    if (json.isEmpty() || "[DONE]".equals(json)) continue;
                    JSONObject ev;
                    try {
                        ev = new JSONObject(json);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    String type = ev.optString("type", "");
                    if ("content_block_start".equals(type)) {
                        JSONObject block = ev.optJSONObject("content_block");
                        if (block != null && "thinking".equals(block.optString("type", ""))) {
                            String thought = block.optString("thinking", "");
                            if (!thought.isEmpty()) {
                                main.post(() -> {
                                    if (!closed && data.callId == activeCallId && activeData == data) {
                                        feedThought(data, thought);
                                    }
                                });
                            }
                        }
                    } else if ("content_block_delta".equals(type)) {
                        JSONObject delta = ev.optJSONObject("delta");
                        if (delta != null && "text_delta".equals(delta.optString("type", ""))) {
                            String text = delta.optString("text", "");
                            if (!text.isEmpty()) {
                                sawText = true;
                                main.post(() -> {
                                    if (!closed && data.callId == activeCallId && activeData == data) {
                                        feedText(data, text, "HTTP");
                                    }
                                });
                            }
                        } else if (delta != null && "thinking_delta".equals(delta.optString("type", ""))) {
                            String thought = delta.optString("thinking", "");
                            if (!thought.isEmpty()) {
                                main.post(() -> {
                                    if (!closed && data.callId == activeCallId && activeData == data) {
                                        feedThought(data, thought);
                                    }
                                });
                            }
                        }
                    } else if ("message_delta".equals(type)) {
                        JSONObject delta = ev.optJSONObject("delta");
                        if (delta != null && "max_tokens".equals(delta.optString("stop_reason", ""))) {
                            // Output hit the interactive cap; the partial plan still executes.
                        }
                    } else if ("message_stop".equals(type)) {
                        sawStop = true;
                        break;
                    } else if ("error".equals(type)) {
                        JSONObject err = ev.optJSONObject("error");
                        streamError = err == null ? ev.optString("message", "stream error")
                                : err.optString("message", "stream error");
                        break;
                    }
                }
                if (!sawSse && rawFallback.length() > 0) {
                    // Some gateways ignore stream=true and return a single JSON body.
                    String raw = rawFallback.toString().trim();
                    try {
                        JSONObject obj = new JSONObject(raw);
                        JSONArray content = obj.optJSONArray("content");
                        StringBuilder text = new StringBuilder();
                        if (content != null) {
                            for (int i = 0; i < content.length(); i += 1) {
                                JSONObject block = content.optJSONObject(i);
                                if (block == null) continue;
                                String blockType = block.optString("type", "text");
                                if ("text".equals(blockType)) {
                                    text.append(block.optString("text", ""));
                                } else if ("thinking".equals(blockType)) {
                                    String thought = block.optString("thinking", "");
                                    if (!thought.isEmpty()) {
                                        main.post(() -> {
                                            if (!closed && data.callId == activeCallId && activeData == data) {
                                                feedThought(data, thought);
                                            }
                                        });
                                    }
                                }
                            }
                        }
                        if (text.length() == 0) text.append(obj.optString("output_text", ""));
                        if (text.length() == 0) {
                            Object err = obj.opt("error");
                            if (err instanceof JSONObject) {
                                streamError = ((JSONObject) err).optString("message", "请求被拒绝");
                            }
                        } else {
                            final String bodyText = text.toString();
                            sawText = true;
                            main.post(() -> {
                                if (!closed && data.callId == activeCallId && activeData == data) {
                                    feedText(data, bodyText, "HTTP");
                                }
                            });
                        }
                    } catch (Throwable ignored) {
                        String t = raw;
                        if (!t.isEmpty() && !t.startsWith("<")) {
                            final String bodyText = t;
                            sawText = true;
                            main.post(() -> {
                                if (!closed && data.callId == activeCallId && activeData == data) {
                                    feedText(data, bodyText, "HTTP");
                                }
                            });
                        }
                    }
                }
                final boolean sawTextFinal = sawText;
                final boolean done = sawStop || sawTextFinal;
                final String errText = streamError;
                main.post(() -> {
                    if (closed || data.callId != activeCallId) return;
                    if (errText != null && !sawTextFinal) {
                        finishActiveOnMain(false, false, errText, "HTTP");
                    } else {
                        finishActiveOnMain(done, false, errText, "HTTP");
                    }
                });
            } catch (IOException io) {
                boolean cancelled = call.isCanceled();
                if (!cancelled && attempt < 1 && !closed && data.callId == activeCallId) {
                    // One quiet retry for flaky mobile networks before surfacing an error.
                    main.postDelayed(() -> {
                        if (closed || data.callId != activeCallId || activeData != data) return;
                        try {
                            httpExecutor.execute(() -> runHttp(cfg, data, variant, attempt + 1));
                        } catch (Throwable ignored) {
                        }
                    }, 650L);
                    return;
                }
                main.post(() -> {
                    if (closed || data.callId != activeCallId) return;
                    if (cancelled) {
                        // Interrupt/close normally finishes immediately; avoid double reporting.
                        if (activeData == data) finishActiveOnMain(false, true, null, "HTTP");
                    } else {
                        finishActiveOnMain(false, false, "网络连接中断：" + clip(String.valueOf(io.getMessage()), 80), "HTTP");
                    }
                });
            } finally {
                if (activeHttpCall == call) activeHttpCall = null;
            }
        } catch (Throwable error) {
            main.post(() -> {
                if (closed || data.callId != activeCallId) return;
                finishActiveOnMain(false, false, "请求失败：" + clip(String.valueOf(error.getMessage()), 80), "HTTP");
            });
        }
    }

    private JSONObject buildAnthropicBody(CallData data, int variant) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", data.modelId);
        if (data.thinking) {
            // Thinking-visible turns: the Messages path streams unsigned thinking_delta
            // blocks before the DSL text. Variant 0 caps reasoning with a small
            // budget (512 tokens) so on-screen thinking stays snappy instead of
            // running the default 131k budget; variant 1 falls back to the SDK's
            // effort-low shape; variant 2 disables thinking if the gateway rejects
            // both.
            if (variant == 0) {
                body.put("max_tokens", 4096);
            } else if (variant == 1) {
                body.put("max_tokens", 131072);
            } else {
                body.put("max_tokens", 2048);
            }
        } else {
            boolean thinkingDisabled = variant == 0 || variant == 1;
            body.put("max_tokens", thinkingDisabled ? Math.max(64, Math.min(2048, data.maxTokens)) : 3072);
        }
        body.put("stream", true);
        body.put("system", data.instructions);
        JSONArray content = new JSONArray();
        if (data.jpeg != null && data.jpeg.length > 0) {
            JSONObject source = new JSONObject();
            source.put("type", "base64");
            source.put("media_type", "image/jpeg");
            source.put("data", Base64.encodeToString(data.jpeg, Base64.NO_WRAP));
            content.put(new JSONObject().put("type", "image").put("source", source));
        }
        content.put(new JSONObject().put("type", "text").put("text", data.prompt));
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "user").put("content", content));
        body.put("messages", messages);
        if (data.thinking) {
            if (variant == 0) {
                body.put("thinking", new JSONObject().put("type", "enabled").put("budget_tokens", 512));
            } else if (variant == 1) {
                body.put("thinking", new JSONObject().put("type", "enabled"));
                body.put("output_config", new JSONObject().put("effort", "low"));
            } else {
                body.put("thinking", new JSONObject().put("type", "disabled"));
            }
        } else {
            if (variant == 0) {
                body.put("thinking", new JSONObject().put("type", "disabled"));
            } else if (variant == 1) {
                body.put("output_config", new JSONObject().put("effort", "low"));
            }
        }
        return body;
    }

    private void feedThought(CallData data, String delta) {
        if (data == null || delta == null || delta.isEmpty()) return;
        if (data != activeData || data.callId != activeCallId || !data.thinking) return;
        try {
            data.callback.onThought(delta);
        } catch (Throwable error) {
            Log.w(TAG, "Thought callback failed", error);
        }
    }

    private static String parseErrorMessage(String raw, int status) {
        String message = "";
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                JSONObject json = new JSONObject(raw);
                Object err = json.opt("error");
                if (err instanceof JSONObject) {
                    JSONObject obj = (JSONObject) err;
                    message = obj.optString("message", obj.optString("msg", obj.optString("code", "")));
                } else if (err instanceof String) {
                    message = (String) err;
                } else {
                    message = json.optString("message", "");
                }
            } catch (Throwable ignored) {
                message = raw.trim();
            }
        }
        if (message.isEmpty()) message = "HTTP " + status;
        if (message.length() > 220) message = message.substring(0, 220) + "…";
        return message;
    }

    private static String httpErrorText(int status, String message) {
        if (status == 401 || status == 403) {
            return "OpenCode Go 鉴权失败（" + status + "）：" + message;
        }
        return "HTTP " + status + " · " + message;
    }

    private static String cleanError(String message, int status) {
        String msg = message == null || message.trim().isEmpty() ? "模型请求失败" : message.trim();
        if (status > 0) return "HTTP " + status + " · " + clip(msg, 160);
        return clip(msg, 160);
    }

    private long ttft() {
        return firstTokenAt <= 0L ? -1L : Math.max(0L, firstTokenAt - startedAt);
    }

    private void cancelTimers() {
        cancelTimer(queuedFlushRunnable);
        queuedFlushRunnable = null;
        cancelTimer(terminalTimeout);
        terminalTimeout = null;
    }

    private static void cancelTimer(Runnable runnable) {
        if (runnable == null) return;
        new Handler(Looper.getMainLooper()).removeCallbacks(runnable);
    }

    private void runOnMain(Runnable runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) runnable.run();
        else main.post(runnable);
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String v = value.replace('\n', ' ').trim();
        return v.length() <= max ? v : v.substring(0, max) + "…";
    }
}
