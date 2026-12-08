package com.cream.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.nothing.ketchum.Common;
import com.nothing.ketchum.Glyph;
import com.nothing.ketchum.GlyphException;
import com.nothing.ketchum.GlyphFrame;
import com.nothing.ketchum.GlyphManager;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One-shot Glyph Bar animation for Phone (4b).
 *
 * <p>Channels A1..A4 are top to bottom. A sequence is a list of frames; each
 * frame lists the channels that should be lit and how long it stays. It plays
 * once and turns the bar off; there is deliberately no looping mode.</p>
 */
public final class GlyphController {
    private static final String TAG = "CreamGlyph";
    private static final long RECONNECT_TIMEOUT_MS = 3000L;
    private static final AtomicInteger INSTANCE_IDS = new AtomicInteger();
    private static volatile int activeInstanceId;

    private static final int[] BAR_CHANNELS = {
            Glyph.Code_25131.A_1,
            Glyph.Code_25131.A_2,
            Glyph.Code_25131.A_3,
            Glyph.Code_25131.A_4
    };

    /** One frame: channel indexes 0..3 (A1..A4) and how long to keep it. */
    public static final class Step {
        public final int[] channels;
        public final long durationMs;

        public Step(int[] channels, long durationMs) {
            this.channels = channels == null ? new int[0] : channels;
            this.durationMs = Math.max(40L, Math.min(5000L, durationMs));
        }
    }

    public interface Listener {
        void onGlyphState(boolean ready, boolean playing);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final int instanceId = INSTANCE_IDS.incrementAndGet();
    private final Listener listener;
    private final GlyphManager manager;
    private final List<Step> sequence = new ArrayList<>();

    private boolean serviceConnected;
    private boolean registered;
    private boolean sessionOpen;
    private boolean resumed;
    private boolean destroyed;
    private boolean sequenceRunning;
    private int sequenceIndex;
    private boolean reconnectPending;
    private long reconnectStartedAt;

    private final GlyphManager.Callback serviceCallback = new GlyphManager.Callback() {
        @Override
        public void onServiceConnected(ComponentName componentName) {
            mainHandler.post(() -> handleConnected());
        }

        @Override
        public void onServiceDisconnected(ComponentName componentName) {
            mainHandler.post(() -> handleDisconnected());
        }
    };

    private final Runnable sequenceStep = this::advanceSequence;

    public static boolean isSupported() {
        try {
            return Common.is25131();
        } catch (Throwable error) {
            Log.w(TAG, "Unable to query Nothing model", error);
            return false;
        }
    }

    public GlyphController(Context context, Listener listener) {
        this.listener = listener;
        activeInstanceId = instanceId;
        manager = GlyphManager.getInstance(context.getApplicationContext());
        manager.init(serviceCallback);
    }

    private void handleConnected() {
        if (destroyed) return;
        reconnectPending = false;
        serviceConnected = true;
        registerIfNeeded();
        if (registered && resumed) {
            openSessionIfNeeded();
        }
        notifyState();
    }

    private void handleDisconnected() {
        reconnectPending = false;
        serviceConnected = false;
        registered = false;
        sessionOpen = false;
        stopSequence(false);
        notifyState();
    }

    private void registerIfNeeded() {
        if (registered || !serviceConnected) return;
        try {
            registered = manager.register(Glyph.DEVICE_25131);
            Log.i(TAG, "register(" + Glyph.DEVICE_25131 + ") = " + registered);
        } catch (Throwable error) {
            registered = false;
            Log.e(TAG, "Glyph register failed", error);
        }
    }

    private void openSessionIfNeeded() {
        if (sessionOpen || !registered || !serviceConnected) return;
        try {
            manager.openSession();
            sessionOpen = true;
            Log.i(TAG, "Glyph session opened");
        } catch (GlyphException error) {
            sessionOpen = false;
            Log.e(TAG, "Unable to open Glyph session", error);
        }
    }

    private void closeSessionIfNeeded() {
        stopSequence(false);
        if (!sessionOpen) return;
        try {
            manager.turnOff();
        } catch (Throwable error) {
            Log.w(TAG, "turnOff failed", error);
        }
        try {
            manager.closeSession();
        } catch (GlyphException error) {
            Log.w(TAG, "Unable to close Glyph session", error);
        }
        sessionOpen = false;
    }

    public void onResume() {
        resumed = true;
        if (serviceConnected && registered) {
            openSessionIfNeeded();
        }
        notifyState();
    }

    public void onPause() {
        resumed = false;
        stopSequence(true);
        notifyState();
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        if (activeInstanceId != instanceId) {
            // A newer controller now owns the shared GlyphManager and its
            // binding; unbinding here would break that newer controller.
            stopSequence(false);
            return;
        }
        activeInstanceId = 0;
        onPause();
        closeSessionIfNeeded();
        try {
            manager.unInit();
        } catch (Throwable error) {
            Log.w(TAG, "unInit failed", error);
        }
    }

    /**
     * Plays the frames once, in order, then turns the bar off.
     * Returns false when the Glyph service/session is not ready.
     */
    public boolean playSequence(List<Step> steps) {
        if (destroyed || activeInstanceId != instanceId) return false;
        registerIfNeeded();
        if (registered && resumed) {
            openSessionIfNeeded();
        }
        if (!sessionOpen) {
            long now = SystemClock.elapsedRealtime();
            if (reconnectPending
                    && now - reconnectStartedAt > RECONNECT_TIMEOUT_MS) {
                reconnectPending = false;
            }
            if (!reconnectPending) {
                reconnect();
            }
            notifyState();
            return false;
        }

        stopSequence(false);
        sequence.clear();
        if (steps != null) sequence.addAll(steps);
        sequenceIndex = 0;

        if (sequence.isEmpty()) {
            manager.turnOff();
            return true;
        }

        sequenceRunning = true;
        notifyState();
        mainHandler.post(sequenceStep);
        return true;
    }

    private void advanceSequence() {
        if (!sequenceRunning) return;
        if (destroyed || activeInstanceId != instanceId) {
            stopSequence(false);
            return;
        }
        if (!sessionOpen || !resumed || !serviceConnected) {
            stopSequence(true);
            return;
        }
        if (sequenceIndex >= sequence.size()) {
            stopSequence(true);
            return;
        }

        Step step = sequence.get(sequenceIndex++);
        try {
            GlyphFrame.Builder builder = manager.getGlyphFrameBuilder();
            if (builder == null) throw new IllegalStateException("No Glyph frame builder");
            for (int index : step.channels) {
                if (index >= 0 && index < BAR_CHANNELS.length) {
                    builder.buildChannel(BAR_CHANNELS[index]);
                }
            }
            manager.toggle(builder.build());
        } catch (Throwable error) {
            Log.e(TAG, "Glyph sequence step failed", error);
            stopSequence(true);
            return;
        }

        mainHandler.postDelayed(sequenceStep, step.durationMs);
    }

    private void reconnect() {
        if (destroyed) return;
        reconnectPending = true;
        reconnectStartedAt = SystemClock.elapsedRealtime();
        stopSequence(false);
        try {
            manager.unInit();
        } catch (Throwable ignored) {
            // Nothing is bound yet.
        }
        serviceConnected = false;
        registered = false;
        sessionOpen = false;
        try {
            manager.init(serviceCallback);
            Log.i(TAG, "Glyph reconnect started");
        } catch (Throwable error) {
            reconnectPending = false;
            Log.e(TAG, "Glyph reconnect failed", error);
        }
    }

    private void stopSequence(boolean turnOff) {
        boolean wasRunning = sequenceRunning;
        sequenceRunning = false;
        mainHandler.removeCallbacks(sequenceStep);
        sequence.clear();
        sequenceIndex = 0;
        if (turnOff && sessionOpen) {
            try {
                manager.turnOff();
            } catch (Throwable error) {
                Log.w(TAG, "turnOff failed", error);
            }
        }
        if (wasRunning) {
            Log.i(TAG, "Glyph sequence stopped");
            notifyState();
        }
    }

    private void notifyState() {
        if (listener != null) {
            listener.onGlyphState(sessionOpen, sequenceRunning);
        }
    }
}
