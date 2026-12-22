package com.cream.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Optional spoken companion replies. Off by default so voice recognition can
 * never hear the agent's own TTS through the speaker; when enabled, the live
 * voice engine pauses recognition while speaking.
 */
final class LiveTts {
    private static final String TAG = "PrismLiveTts";

    interface Listener {
        void onSpeakingChanged(boolean speaking);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final AtomicLong utterance = new AtomicLong();
    private TextToSpeech tts;
    private boolean ready;
    private boolean failed;
    private boolean released;
    private String pending;

    LiveTts(Context context, Listener listener) {
        this.listener = listener;
        try {
            tts = new TextToSpeech(context.getApplicationContext(), status -> main.post(() -> {
                if (released) return;
                if (status == TextToSpeech.SUCCESS) {
                    ready = true;
                    failed = false;
                    try {
                        int result = tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                        if (result == TextToSpeech.LANG_MISSING_DATA
                                || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                            tts.setLanguage(Locale.getDefault());
                        }
                        tts.setSpeechRate(1.06f);
                        tts.setPitch(1.0f);
                    } catch (Throwable ignored) {
                    }
                    if (pending != null && !pending.isEmpty()) {
                        String text = pending;
                        pending = null;
                        speakInternal(text);
                    }
                } else {
                    failed = true;
                    Log.w(TAG, "TextToSpeech initialization failed");
                }
            }));
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                    main.post(() -> {
                        if (listener != null) listener.onSpeakingChanged(true);
                    });
                }

                @Override
                public void onDone(String utteranceId) {
                    main.post(() -> {
                        if (listener != null) listener.onSpeakingChanged(false);
                    });
                }

                @Override
                public void onError(String utteranceId) {
                    main.post(() -> {
                        if (listener != null) listener.onSpeakingChanged(false);
                    });
                }
            });
        } catch (Throwable error) {
            failed = true;
            Log.w(TAG, "TextToSpeech unavailable", error);
        }
    }

    boolean isReady() {
        return ready && !failed;
    }

    void speak(String raw) {
        String text = clean(raw);
        if (text.isEmpty() || failed || released) return;
        if (!ready) {
            pending = text;
            return;
        }
        speakInternal(text);
    }

    private void speakInternal(String text) {
        if (tts == null || !ready || released) return;
        try {
            String id = "prism-live-" + utterance.incrementAndGet();
            int result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id);
            if (result != TextToSpeech.SUCCESS) {
                if (listener != null) listener.onSpeakingChanged(false);
            }
        } catch (Throwable error) {
            Log.w(TAG, "TTS speak failed", error);
            if (listener != null) listener.onSpeakingChanged(false);
        }
    }

    void stop() {
        pending = null;
        if (tts == null || !ready) return;
        try {
            tts.stop();
        } catch (Throwable ignored) {
        }
        if (listener != null) listener.onSpeakingChanged(false);
    }

    void shutdown() {
        released = true;
        pending = null;
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignored) {
            }
            tts = null;
        }
        ready = false;
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        String text = raw.replace("`", "").replace("**", "").replace("*", "")
                .replaceAll("https?://\\S+", "").replaceAll("\\s+", " ").trim();
        if (text.length() > 180) text = text.substring(0, 180);
        return text;
    }
}
