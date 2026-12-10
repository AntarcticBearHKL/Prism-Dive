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
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hold-to-talk capture plus a one-shot MiMo transcription call. The audio
 * never enters the DeepSeek conversation: only the resulting text is fed
 * into the composer, so the agent keeps running on its normal model.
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
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String ENDPOINT =
            "https://opencode.ai/zen/go/v1/chat/completions";
    private static final String MODEL = "mimo-v2.6-flash";
    private static final String SESSION = "cream-voice";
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
        HttpURLConnection connection = null;
        try {
            String key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(PREF_API_KEY, "");
            key = key == null ? "" : key.trim();
            if (key.isEmpty()) {
                fail(requestGeneration, "没有设置 API key");
                return;
            }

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
            JSONObject body = new JSONObject()
                    .put("model", MODEL)
                    .put("messages", new JSONArray()
                            .put(new JSONObject()
                                    .put("role", "system")
                                    .put("content", SYSTEM_PROMPT))
                            .put(new JSONObject()
                                    .put("role", "user")
                                    .put("content", content)))
                    .put("temperature", 0)
                    .put("max_tokens", 1024)
                    .put("reasoning_effort", "none")
                    .put("stream", false);

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            connection = (HttpURLConnection) new URL(ENDPOINT).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(90_000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "cream-launcher/1.0");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("x-opencode-session", SESSION);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }

            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String response = readAll(stream);
            if (status < 200 || status >= 300) {
                Log.w(TAG, "HTTP " + status + ": " + clip(response, 400));
                fail(requestGeneration, "转写失败（HTTP " + status + "）");
                return;
            }
            JSONObject root = new JSONObject(response);
            JSONObject message = null;
            JSONArray choices = root.optJSONArray("choices");
            if (choices != null && choices.length() > 0) {
                JSONObject choice = choices.optJSONObject(0);
                if (choice != null) message = choice.optJSONObject("message");
            }
            String transcript = message == null ? "" : message.optString("content", "");
            if (transcript.trim().isEmpty() && message != null) {
                transcript = message.optString("reasoning_content", "");
            }
            transcript = clean(transcript);
            if (transcript.isEmpty()) {
                fail(requestGeneration, "没有听清，再说一次");
                return;
            }
            final String result = transcript;
            main.post(() -> {
                if (requestGeneration != generation.get()) return;
                setState(STATE_IDLE);
                listener.onTranscript(result);
            });
        } catch (Exception error) {
            Log.e(TAG, "Transcription failed", error);
            fail(requestGeneration, "网络错误，稍后重试");
        } finally {
            if (connection != null) connection.disconnect();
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

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        try (InputStream input = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        }
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
