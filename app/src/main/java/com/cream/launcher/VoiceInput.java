package com.cream.launcher;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hold-to-talk capture plus a one-shot transcription call. The recording is
 * sent to whichever provider + model is active in {@link ProviderStore} via
 * {@link ProviderClient}; audio input only works when that model supports
 * audio input. The audio never enters the agent conversation: only the
 * resulting text is fed into the composer, so the agent keeps running on its
 * normal model.
 */
final class VoiceInput {

    interface Listener {
        void onState(int state);

        void onTranscript(String text);

        void onError(String message);
    }

    static final int STATE_IDLE = 0;
    static final int STATE_RECORDING = 1;
    static final int STATE_TRANSCRIBING = 2;

    private static final String TAG = "VoiceInput";
    private static final int SAMPLE_RATE = 16_000;
    private static final int MAX_SECONDS = 60;
    private static final long MIN_MILLIS = 600L;
    private static final String SYSTEM_PROMPT =
            "You are a speech transcriber. Transcribe the audio verbatim in the language "
                    + "spoken. Keep code-switching, names and numbers as heard. Add natural "
                    + "punctuation. Output only the transcription text, without quotes, "
                    + "labels or commentary.";

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AtomicInteger generation = new AtomicInteger();

    private AudioRecord recorder;
    private Thread captureThread;
    private volatile boolean recording;
    private volatile ProviderClient.CallHandle activeCall;
    private ByteArrayOutputStream pcm;
    private long startedAt;
    private volatile int state = STATE_IDLE;

    VoiceInput(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    int getState() {
        return state;
    }

    boolean isRecording() {
        return recording;
    }

    boolean start() {
        if (recording) return false;
        AudioRecord record = createRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION);
        if (record == null) record = createRecorder(MediaRecorder.AudioSource.MIC);
        if (record == null) return false;
        recorder = record;
        pcm = new ByteArrayOutputStream(SAMPLE_RATE);
        startedAt = System.currentTimeMillis();
        recording = true;
        try {
            record.startRecording();
        } catch (Exception error) {
            Log.e(TAG, "Unable to start recording", error);
            recording = false;
            releaseRecorder();
            return false;
        }
        captureThread = new Thread(this::captureLoop, "voice-capture");
        captureThread.start();
        setState(STATE_RECORDING);
        return true;
    }

    /** Stops the capture and sends it to the transcriber. */
    void stopAndTranscribe() {
        if (!recording) return;
        recording = false;
        setState(STATE_TRANSCRIBING);
        try {
            if (recorder != null) recorder.stop();
        } catch (Exception ignored) {
        }
        Thread thread = captureThread;
        captureThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(600L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        releaseRecorder();
        long elapsed = System.currentTimeMillis() - startedAt;
        byte[] raw = pcm == null ? new byte[0] : pcm.toByteArray();
        pcm = null;
        if (elapsed < MIN_MILLIS || raw.length < SAMPLE_RATE / 2) {
            setState(STATE_IDLE);
            listener.onError("说话时间太短");
            return;
        }
        final int requestGeneration = generation.get();
        final byte[] audio = wav(raw);
        io.execute(() -> transcribe(audio, requestGeneration));
    }

    /** Drops a recording or an in-flight transcription without a callback. */
    void cancel() {
        generation.incrementAndGet();
        ProviderClient.CallHandle call = activeCall;
        activeCall = null;
        if (call != null) call.cancel();
        if (recording) {
            recording = false;
            try {
                if (recorder != null) recorder.stop();
            } catch (Exception ignored) {
            }
            releaseRecorder();
            pcm = null;
            captureThread = null;
        }
        setState(STATE_IDLE);
    }

    private void captureLoop() {
        short[] buffer = new short[1600];
        AudioRecord record = recorder;
        while (recording && record != null) {
            int read;
            try {
                read = record.read(buffer, 0, buffer.length);
            } catch (Exception error) {
                Log.e(TAG, "Capture failed", error);
                break;
            }
            if (read > 0) {
                ByteArrayOutputStream out = pcm;
                if (out == null) break;
                for (int i = 0; i < read; i++) {
                    out.write(buffer[i] & 0xff);
                    out.write((buffer[i] >> 8) & 0xff);
                }
            } else if (read < 0) {
                break;
            }
            if (System.currentTimeMillis() - startedAt >= MAX_SECONDS * 1000L) {
                main.post(this::stopAndTranscribe);
                break;
            }
        }
    }

    private AudioRecord createRecorder(int source) {
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) return null;
        int buffer = Math.max(min * 2, SAMPLE_RATE / 5 * 2);
        try {
            AudioRecord record = new AudioRecord(source, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buffer);
            if (record.getState() == AudioRecord.STATE_INITIALIZED) return record;
            record.release();
        } catch (Exception error) {
            Log.e(TAG, "Unable to create recorder", error);
        }
        return null;
    }

    private void releaseRecorder() {
        AudioRecord record = recorder;
        recorder = null;
        if (record != null) {
            try {
                record.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void transcribe(byte[] wav, int requestGeneration) {
        if (requestGeneration != generation.get()) return;
        ProviderStore.Config config = ProviderStore.active(context, ProviderStore.MODE_AR);
        if (config == null || !config.usable()) {
            fail(requestGeneration, "未配置 AR Provider，请先在 设置 → AR Provider 中配置");
            return;
        }
        try {
            String b64 = Base64.encodeToString(wav, Base64.NO_WRAP);
            JSONObject audioPart = new JSONObject()
                    .put("type", "input_audio")
                    .put("input_audio", new JSONObject()
                            .put("data", b64)
                            .put("format", "wav"));
            JSONArray content = new JSONArray()
                    .put(new JSONObject()
                            .put("type", "text")
                            .put("text", "Transcribe this recording."))
                    .put(audioPart);
            JSONArray messages = new JSONArray()
                    .put(new JSONObject()
                            .put("role", "system")
                            .put("content", SYSTEM_PROMPT))
                    .put(new JSONObject()
                            .put("role", "user")
                            .put("content", content));
            ProviderClient.CallConfig cfg = ProviderClient.fromStore(config);
            ProviderClient.CallHandle handle = new ProviderClient.CallHandle();
            activeCall = handle;
            ProviderClient.Result result = ProviderClient.generate(
                    cfg, messages, null, 1024, false, null, handle,
                    () -> requestGeneration != generation.get(), 0d);
            if (activeCall == handle) activeCall = null;
            if (requestGeneration != generation.get()) return;
            if (result == null || (!result.ok && result.error != null)) {
                int status = result == null || result.error == null ? 0 : result.error.status;
                String detail = result == null || result.error == null
                        ? "" : (result.error.message == null ? "" : result.error.message.trim());
                Log.w(TAG, "Transcription failed: status=" + status + " " + clip(detail, 300));
                String message = "转写失败";
                if (status > 0) message += "（HTTP " + status + "）";
                if (!detail.isEmpty()) message += "：" + clip(detail, 80);
                fail(requestGeneration, message);
                return;
            }
            String transcript = result.text == null ? "" : result.text;
            if (transcript.trim().isEmpty()) {
                transcript = result.reasoning == null ? "" : result.reasoning;
            }
            transcript = clean(transcript);
            if (transcript.isEmpty()) {
                fail(requestGeneration, "没有听清，再说一次");
                return;
            }
            final String output = transcript;
            main.post(() -> {
                if (requestGeneration != generation.get()) return;
                setState(STATE_IDLE);
                listener.onTranscript(output);
            });
        } catch (Exception error) {
            Log.e(TAG, "Transcription failed", error);
            fail(requestGeneration, "网络错误，稍后重试");
        }
    }

    private void fail(int requestGeneration, String message) {
        main.post(() -> {
            if (requestGeneration != generation.get()) return;
            setState(STATE_IDLE);
            listener.onError(message);
        });
    }

    private void setState(int next) {
        if (state == next) return;
        state = next;
        main.post(() -> listener.onState(next));
    }

    private static String clean(String text) {
        String value = text == null ? "" : text.trim();
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() > 1) {
            value = value.substring(1, value.length() - 1).trim();
        }
        value = value.replaceAll("^(Transcription|Transcript|转写|转录)\\s*[:：]\\s*", "");
        return value.trim();
    }

    private static byte[] wav(byte[] pcm) {
        int dataLength = pcm.length;
        byte[] out = new byte[44 + dataLength];
        writeAscii(out, 0, "RIFF");
        writeInt(out, 4, 36 + dataLength);
        writeAscii(out, 8, "WAVE");
        writeAscii(out, 12, "fmt ");
        writeInt(out, 16, 16);
        writeShort(out, 20, 1);
        writeShort(out, 22, 1);
        writeInt(out, 24, SAMPLE_RATE);
        writeInt(out, 28, SAMPLE_RATE * 2);
        writeShort(out, 32, 2);
        writeShort(out, 34, 16);
        writeAscii(out, 36, "data");
        writeInt(out, 40, dataLength);
        System.arraycopy(pcm, 0, out, 44, dataLength);
        return out;
    }

    private static void writeAscii(byte[] out, int offset, String value) {
        for (int i = 0; i < value.length(); i++) {
            out[offset + i] = (byte) value.charAt(i);
        }
    }

    private static void writeInt(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >> 8);
        out[offset + 2] = (byte) (value >> 16);
        out[offset + 3] = (byte) (value >> 24);
    }

    private static void writeShort(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >> 8);
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
