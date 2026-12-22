package com.cream.launcher;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Continuous ear for live sessions. The primary path uses Android's streaming
 * SpeechRecognizer (partial results for instant barge-in, final results for
 * utterances). If system recognition is missing or keeps failing, it degrades
 * to tap-to-record transcription through the existing AR Provider voice path,
 * so live sessions still have a working microphone.
 */
final class LiveVoiceEngine {
    private static final String TAG = "PrismLiveVoice";

    interface Callback {
        void onVoiceState(boolean listening, String label);

        void onPartial(String text);

        void onUtterance(String text);

        void onVoiceError(String message);

        void onFallbackState(boolean recording, boolean transcribing);
    }

    private final Context context;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());

    private SpeechRecognizer recognizer;
    private Intent recognizerIntent;
    private boolean useDefaultLocale;
    private boolean supported;
    private boolean continuousEnabled = true;
    private boolean paused;
    private boolean released;
    private boolean starting;
    private boolean fallback;
    private int consecutiveErrors;
    private String lastPartial = "";
    private final Runnable restartRunnable = new Runnable() {
        @Override
        public void run() {
            if (!released && continuousEnabled && !paused && !fallback) startListening();
        }
    };

    private VoiceInput fallbackInput;
    private boolean fallbackRecording;
    private boolean fallbackTranscribing;

    LiveVoiceEngine(Context context, Callback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
        this.supported = safeIsRecognitionAvailable(this.context);
    }

    void start() {
        continuousEnabled = true;
        paused = false;
        if (fallback) return;
        if (!hasMicPermission()) {
            callback.onVoiceState(false, "未授权麦克风");
            callback.onVoiceError("未授权麦克风，可在 HUD 里打字");
            continuousEnabled = false;
            return;
        }
        if (!supported) {
            switchToFallback("此设备没有系统语音识别，已切换为点击录音");
            return;
        }
        startListening();
    }

    boolean isContinuousEnabled() {
        return continuousEnabled;
    }

    boolean isFallback() {
        return fallback;
    }

    boolean isFallbackRecording() {
        return fallbackRecording;
    }

    boolean isFallbackTranscribing() {
        return fallbackTranscribing;
    }

    void setEnabled(boolean enable) {
        continuousEnabled = enable;
        if (released) return;
        if (enable) {
            if (fallback) {
                callback.onVoiceState(false, "点击麦克风开始录音");
                return;
            }
            if (!hasMicPermission()) {
                continuousEnabled = false;
                callback.onVoiceState(false, "未授权麦克风");
                callback.onVoiceError("未授权麦克风，可在 HUD 里打字");
                return;
            }
            if (!supported) {
                switchToFallback("此设备没有系统语音识别，已切换为点击录音");
                return;
            }
            paused = false;
            startListening();
        } else {
            stopListening();
            if (fallback && fallbackInput != null) {
                if (fallbackRecording || fallbackTranscribing) fallbackInput.cancel();
                fallbackRecording = false;
                fallbackTranscribing = false;
                callback.onFallbackState(false, false);
            }
            callback.onVoiceState(false, "语音已暂停");
        }
    }

    void setPaused(boolean pause) {
        if (released || paused == pause) return;
        paused = pause;
        if (fallback) {
            if (paused && fallbackInput != null && (fallbackRecording || fallbackTranscribing)) {
                fallbackInput.cancel();
                fallbackRecording = false;
                fallbackTranscribing = false;
                callback.onFallbackState(false, false);
            }
            return;
        }
        if (paused) {
            stopListening();
        } else if (continuousEnabled) {
            scheduleRestart(140L);
        }
    }

    /** HUD mic button. Continuous mode toggles listening; fallback toggles tap-to-record. */
    void onMicButtonPressed() {
        if (released) return;
        if (!fallback) {
            setEnabled(!continuousEnabled);
            return;
        }
        if (!hasMicPermission()) {
            callback.onVoiceError("未授权麦克风，可在 HUD 里打字");
            return;
        }
        if (fallbackTranscribing) return;
        if (fallbackInput == null) createFallbackInput();
        if (fallbackRecording) {
            fallbackInput.stopAndTranscribe();
        } else {
            continuousEnabled = true;
            boolean ok = fallbackInput.start();
            if (ok) {
                fallbackRecording = true;
                fallbackTranscribing = false;
                callback.onFallbackState(true, false);
                callback.onVoiceState(true, "正在录音，点麦克风结束");
            } else {
                callback.onVoiceError("无法开始录音，请检查麦克风占用");
            }
        }
    }

    void destroy() {
        released = true;
        continuousEnabled = false;
        main.removeCallbacks(restartRunnable);
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (Throwable ignored) {
            }
            recognizer = null;
        }
        if (fallbackInput != null) {
            try {
                fallbackInput.cancel();
            } catch (Throwable ignored) {
            }
            fallbackInput = null;
        }
        fallbackRecording = false;
        fallbackTranscribing = false;
    }

    // ------------------------------------------------------------------ continuous recognition

    private void startListening() {
        if (released || fallback || !continuousEnabled || paused) return;
        if (!hasMicPermission()) {
            continuousEnabled = false;
            callback.onVoiceState(false, "未授权麦克风");
            return;
        }
        main.removeCallbacks(restartRunnable);
        try {
            if (recognizer == null) {
                String[] candidates = new String[]{"zh-CN", Locale.getDefault().toLanguageTag()};
                Log.i(TAG, "SpeechRecognizer languages: " + candidates[0] + " / " + candidates[1]);
                recognizer = SpeechRecognizer.createSpeechRecognizer(context);
                recognizer.setRecognitionListener(listener);
            }
            if (recognizerIntent == null) recognizerIntent = buildRecognizerIntent();
            starting = true;
            recognizer.startListening(recognizerIntent);
            callback.onVoiceState(true, continuousEnabled ? "聆听中" : "语音已暂停");
        } catch (Throwable error) {
            starting = false;
            Log.w(TAG, "startListening failed", error);
            consecutiveErrors++;
            if (consecutiveErrors >= 3) {
                switchToFallback("系统语音识别不可用，已切换为点击录音");
            } else {
                scheduleRestart(900L);
            }
        }
    }

    private Intent buildRecognizerIntent() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        String language = useDefaultLocale ? Locale.getDefault().toLanguageTag() : "zh-CN";
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false);
        intent.putExtra("android.speech.extra.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS", 900);
        intent.putExtra("android.speech.extra.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 650);
        intent.putExtra("android.speech.extra.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", 420);
        intent.putExtra("android.speech.extra.DICTATION_MODE", true);
        return intent;
    }

    private void stopListening() {
        main.removeCallbacks(restartRunnable);
        starting = false;
        lastPartial = "";
        if (recognizer != null) {
            try {
                recognizer.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    private void scheduleRestart(long delayMs) {
        if (released || fallback || paused || !continuousEnabled) return;
        main.removeCallbacks(restartRunnable);
        main.postDelayed(restartRunnable, Math.max(80L, delayMs));
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override
        public void onReadyForSpeech(Bundle params) {
            if (released || fallback || !continuousEnabled) return;
            starting = false;
            consecutiveErrors = 0;
            callback.onVoiceState(true, "聆听中");
        }

        @Override
        public void onBeginningOfSpeech() {
            lastPartial = "";
        }

        @Override
        public void onRmsChanged(float rmsdB) {
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
        }

        @Override
        public void onError(int error) {
            if (released || fallback) return;
            starting = false;
            if (!continuousEnabled || paused) return;
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    lastPartial = "";
                    callback.onPartial("");
                    scheduleRestart(220L);
                    return;
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                    scheduleRestart(650L);
                    return;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    continuousEnabled = false;
                    callback.onVoiceState(false, "未授权麦克风");
                    callback.onVoiceError("未授权麦克风，可在 HUD 里打字");
                    return;
                case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
                case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                    if (!useDefaultLocale) {
                        useDefaultLocale = true;
                        recognizerIntent = buildRecognizerIntent();
                        scheduleRestart(180L);
                    } else {
                        switchToFallback("系统语音识别不支持当前语言，已切换为点击录音");
                    }
                    return;
                default:
                    consecutiveErrors++;
                    if (consecutiveErrors == 2) {
                        callback.onVoiceError("语音识别不稳定，正在重试…");
                    }
                    if (consecutiveErrors >= 3) {
                        switchToFallback("系统语音识别不可用，已切换为点击录音");
                    } else {
                        scheduleRestart(700L + consecutiveErrors * 300L);
                    }
                    break;
            }
        }

        @Override
        public void onResults(Bundle results) {
            if (released || fallback) return;
            starting = false;
            String text = bestResult(results);
            lastPartial = "";
            if (!text.isEmpty() && continuousEnabled) {
                callback.onUtterance(text);
            } else {
                callback.onPartial("");
            }
            scheduleRestart(160L);
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            if (released || fallback || !continuousEnabled) return;
            String text = bestResult(partialResults);
            if (text.isEmpty() || text.equals(lastPartial)) return;
            lastPartial = text;
            callback.onPartial(text);
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }
    };

    private static String bestResult(Bundle bundle) {
        if (bundle == null) return "";
        ArrayList<String> texts = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (texts == null) return "";
        for (String value : texts) {
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return "";
    }

    private void switchToFallback(String message) {
        if (released || fallback) return;
        fallback = true;
        stopListening();
        if (recognizer != null) {
            try {
                recognizer.destroy();
            } catch (Throwable ignored) {
            }
            recognizer = null;
        }
        createFallbackInput();
        continuousEnabled = true;
        callback.onVoiceState(false, "点击麦克风开始录音");
        callback.onVoiceError(message);
    }

    private void createFallbackInput() {
        if (fallbackInput != null) return;
        fallbackInput = new VoiceInput(context, new VoiceInput.Listener() {
            @Override
            public void onState(int state) {
                main.post(() -> {
                    if (released) return;
                    if (state == VoiceInput.STATE_RECORDING) {
                        fallbackRecording = true;
                        fallbackTranscribing = false;
                    } else if (state == VoiceInput.STATE_TRANSCRIBING) {
                        fallbackRecording = false;
                        fallbackTranscribing = true;
                        callback.onVoiceState(false, "正在识别…");
                    } else {
                        fallbackRecording = false;
                        fallbackTranscribing = false;
                        callback.onVoiceState(continuousEnabled, "点击麦克风开始录音");
                    }
                    callback.onFallbackState(fallbackRecording, fallbackTranscribing);
                });
            }

            @Override
            public void onTranscript(String text) {
                main.post(() -> {
                    if (released) return;
                    fallbackRecording = false;
                    fallbackTranscribing = false;
                    callback.onFallbackState(false, false);
                    if (text != null && !text.trim().isEmpty() && continuousEnabled) {
                        callback.onUtterance(text.trim());
                    }
                });
            }

            @Override
            public void onError(String message) {
                main.post(() -> {
                    if (released) return;
                    fallbackRecording = false;
                    fallbackTranscribing = false;
                    callback.onFallbackState(false, false);
                    callback.onVoiceState(continuousEnabled, "点击麦克风开始录音");
                    callback.onVoiceError(message == null ? "语音识别失败" : message);
                });
            }
        });
    }

    private boolean hasMicPermission() {
        try {
            return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean safeIsRecognitionAvailable(Context context) {
        try {
            return SpeechRecognizer.isRecognitionAvailable(context);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
