package com.cream.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Continuous, in-memory-only screen stream for PRISM DIVE live sessions.
 * MediaProjection renders into a scaled VirtualDisplay backed by an
 * ImageReader; frames are change-throttled, resized to a latency-friendly
 * JPEG, and never written to disk. A monotonic generation fence invalidates
 * stale coordinate plans whenever the display is rebuilt or another app
 * takes over.
 */
final class LiveScreenSource {
    private static final String TAG = "PrismLiveScreen";
    static final int MAX_JPEG_BYTES = 88_000;
    private static final int TARGET_SHORT_SIDE = 540;
    private static final long MIN_COMPRESS_INTERVAL_MS = 130L;
    private static final long HEARTBEAT_MS = 2200L;

    interface Listener {
        void onFirstFrame(Frame frame);

        void onFrame(Frame frame);

        void onFormatChanged();

        void onStopped(String reason);
    }

    static final class Frame {
        final byte[] jpeg;
        final int width;
        final int height;
        final long capturedAt;
        final int seq;
        final int generation;
        final boolean dark;

        Frame(byte[] jpeg, int width, int height, long capturedAt, int seq, int generation, boolean dark) {
            this.jpeg = jpeg;
            this.width = width;
            this.height = height;
            this.capturedAt = capturedAt;
            this.seq = seq;
            this.generation = generation;
            this.dark = dark;
        }

        long ageMs() {
            return Math.max(0L, System.currentTimeMillis() - capturedAt);
        }
    }

    private final Context context;
    private final Listener listener;
    private final Object lock = new Object();
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private HandlerThread thread;
    private Handler handler;
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private int targetWidth;
    private int targetHeight;
    private volatile Frame latest;
    private volatile int generation;
    private volatile int frameSeq;
    private volatile boolean darkFrame;
    private volatile boolean started;
    private long lastCompressAt;
    private long lastRawAt;
    private byte[] previousSample;
    private boolean firstFrameDelivered;
    private boolean stoppedNotified;

    LiveScreenSource(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    void start(int resultCode, Intent data) {
        if (started) return;
        started = true;
        try {
            MediaProjectionManager manager = (MediaProjectionManager) context
                    .getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (manager == null) {
                fail("no_projection_manager");
                return;
            }
            projection = manager.getMediaProjection(resultCode, data);
            if (projection == null) {
                fail("projection_denied");
                return;
            }
            thread = new HandlerThread("prism-live-screen");
            thread.start();
            handler = new Handler(thread.getLooper());
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    stopInternal("projection_stopped", true);
                }
            }, handler);
            handler.post(this::createDisplay);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to start screen projection", error);
            fail("projection_error:" + shortMessage(error));
        }
    }

    /** Rebuilds the virtual display after rotation or window-metric changes. */
    void rebuild() {
        Handler h = handler;
        if (h == null || stopped.get()) return;
        h.post(() -> {
            if (stopped.get()) return;
            releaseDisplayLocked();
            generation++;
            createDisplayLocked();
            try {
                listener.onFormatChanged();
            } catch (Throwable ignored) {
            }
        });
    }

    void invalidateFence() {
        generation++;
    }

    int generation() {
        return generation;
    }

    Frame latest() {
        return latest;
    }

    boolean isDarkFrame() {
        return darkFrame;
    }

    int targetWidth() {
        return targetWidth;
    }

    int targetHeight() {
        return targetHeight;
    }

    void stop() {
        stopInternal("stopped", false);
    }

    private void fail(String reason) {
        stopInternal(reason, true);
    }

    private void stopInternal(String reason, boolean notify) {
        if (!stopped.compareAndSet(false, true)) return;
        HandlerThread current = thread;
        Runnable release = () -> {
            releaseDisplayLocked();
            MediaProjection p = projection;
            projection = null;
            if (p != null) {
                try {
                    p.stop();
                } catch (Throwable ignored) {
                }
            }
        };
        // Release immediately when called from the capture thread or before it started.
        if (handler == null || Thread.currentThread() == handler.getLooper().getThread()) {
            release.run();
        } else {
            handler.post(release);
        }
        if (current != null) {
            current.quitSafely();
        }
        handler = null;
        thread = null;
        latest = null;
        previousSample = null;
        if (notify && !stoppedNotified) {
            stoppedNotified = true;
            try {
                listener.onStopped(reason);
            } catch (Throwable ignored) {
            }
        }
    }

    private void createDisplay() {
        if (stopped.get()) return;
        synchronized (lock) {
            createDisplayLocked();
        }
    }

    private void createDisplayLocked() {
        if (stopped.get() || projection == null) return;
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics dm = new DisplayMetrics();
            if (wm != null && wm.getDefaultDisplay() != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
            } else {
                dm = context.getResources().getDisplayMetrics();
            }
            int realW = Math.max(1, dm.widthPixels);
            int realH = Math.max(1, dm.heightPixels);
            float scale = Math.min(1f, TARGET_SHORT_SIDE / (float) Math.min(realW, realH));
            int outW = Math.max(2, Math.round(realW * scale / 2f) * 2);
            int outH = Math.max(2, Math.round(realH * scale / 2f) * 2);
            // Keep the long side bounded as well, so tall phones stay under the frame budget.
            int maxLong = 1280;
            if (Math.max(outW, outH) > maxLong) {
                float shrink = maxLong / (float) Math.max(outW, outH);
                outW = Math.max(2, Math.round(outW * shrink / 2f) * 2);
                outH = Math.max(2, Math.round(outH * shrink / 2f) * 2);
            }
            targetWidth = outW;
            targetHeight = outH;
            ImageReader reader = ImageReader.newInstance(outW, outH, PixelFormat.RGBA_8888, 2);
            imageReader = reader;
            final int displayGeneration = generation;
            reader.setOnImageAvailableListener(imgReader -> onImageAvailable(imgReader, displayGeneration), handler);
            int density = Math.max(120, dm.densityDpi);
            virtualDisplay = projection.createVirtualDisplay("PrismDiveLive",
                    outW, outH, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, handler);
            if (virtualDisplay == null) {
                Log.w(TAG, "Virtual display unavailable");
            }
        } catch (Throwable error) {
            Log.w(TAG, "Unable to create virtual display", error);
            fail("display_error:" + shortMessage(error));
        }
    }

    private void releaseDisplayLocked() {
        VirtualDisplay vd = virtualDisplay;
        virtualDisplay = null;
        if (vd != null) {
            try {
                vd.release();
            } catch (Throwable ignored) {
            }
        }
        ImageReader reader = imageReader;
        imageReader = null;
        if (reader != null) {
            try {
                reader.setOnImageAvailableListener(null, null);
                reader.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void onImageAvailable(ImageReader reader, int displayGeneration) {
        if (stopped.get()) return;
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            long now = System.currentTimeMillis();
            // Cap raw frame decoding work during animations/video; the latest scene
            // still lands within ~90ms and image compression is throttled separately.
            if (latest != null && now - lastRawAt < 85L) {
                image.close();
                return;
            }
            lastRawAt = now;
            int frameGenAtStart = generation;
            int width = image.getWidth();
            int height = image.getHeight();
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = Math.max(0, rowStride - pixelStride * width);
            int stride = Math.max(1, pixelStride);
            int paddedWidth = width + rowPadding / stride;
            Bitmap padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888);
            padded.copyPixelsFromBuffer(buffer);
            image.close();
            image = null;

            byte[] sample = sample(padded, width, height);
            float diff = sampleDifference(previousSample, sample);
            boolean first = latest == null;
            boolean changed = first || diff > 4.2f;
            boolean heartbeat = lastCompressAt > 0 && now - lastCompressAt >= HEARTBEAT_MS;
            if (!first && !changed && !heartbeat) return;
            if (!first && now - lastCompressAt < MIN_COMPRESS_INTERVAL_MS && !heartbeat) return;

            Bitmap frameBitmap;
            if (paddedWidth != width) {
                frameBitmap = Bitmap.createBitmap(padded, 0, 0, width, height);
                padded.recycle();
            } else {
                frameBitmap = padded;
            }
            previousSample = sample;
            lastCompressAt = now;

            float meanLuma = 0f;
            for (int i = 0; i < sample.length; i += 2) {
                meanLuma += sample[i] & 0xff;
            }
            meanLuma /= Math.max(1, sample.length / 2);
            darkFrame = meanLuma < 7f;

            byte[] jpeg = encodeJpeg(frameBitmap, width, height, 72);
            if (jpeg == null) {
                frameBitmap.recycle();
                return;
            }
            if (jpeg.length > MAX_JPEG_BYTES) {
                jpeg = encodeJpeg(frameBitmap, width, height, 54);
            }
            if (jpeg.length > MAX_JPEG_BYTES) {
                int sw = Math.max(2, Math.round(width * 0.78f / 2f) * 2);
                int sh = Math.max(2, Math.round(height * 0.78f / 2f) * 2);
                Bitmap smaller = Bitmap.createScaledBitmap(frameBitmap, sw, sh, true);
                jpeg = encodeJpeg(smaller, sw, sh, 58);
                smaller.recycle();
            }
            frameBitmap.recycle();
            if (jpeg == null || jpeg.length == 0) return;
            Frame frame = new Frame(jpeg, width, height, now, ++frameSeq, frameGenAtStart, darkFrame);
            latest = frame;
            boolean deliverFirst = !firstFrameDelivered;
            firstFrameDelivered = true;
            try {
                if (deliverFirst) listener.onFirstFrame(frame);
                else listener.onFrame(frame);
            } catch (Throwable error) {
                Log.w(TAG, "Frame listener failed", error);
            }
            if (displayGeneration != generation) {
                // A display rebuild happened while this frame was in flight; it is still valid
                // for display, and the generation fence came from the rebuild itself.
            }
        } catch (Throwable error) {
            if (!stopped.get()) Log.w(TAG, "Frame capture failed", error);
        } finally {
            if (image != null) {
                try {
                    image.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] sample(Bitmap padded, int width, int height) {
        int cols = 18;
        int rows = 32;
        byte[] out = new byte[cols * rows * 2];
        int index = 0;
        for (int r = 0; r < rows; r++) {
            int y = Math.min(height - 1, (int) ((r + 0.5f) * height / rows));
            for (int c = 0; c < cols; c++) {
                int x = Math.min(width - 1, (int) ((c + 0.5f) * width / cols));
                int pixel;
                try {
                    pixel = padded.getPixel(x, y);
                } catch (Throwable ignored) {
                    pixel = 0;
                }
                int red = (pixel >> 16) & 0xff;
                int green = (pixel >> 8) & 0xff;
                int blue = pixel & 0xff;
                int luma = (red * 77 + green * 150 + blue * 29) >> 8;
                out[index++] = (byte) luma;
                out[index++] = (byte) ((red >> 5) << 5 | (green >> 5) << 2 | (blue >> 6));
            }
        }
        return out;
    }

    private static float sampleDifference(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return 100f;
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs((a[i] & 0xff) - (b[i] & 0xff));
        }
        return sum / (float) a.length;
    }

    private static byte[] encodeJpeg(Bitmap bitmap, int width, int height, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, width * height / 8));
        try {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null;
            return out.toByteArray();
        } catch (Throwable error) {
            return null;
        } finally {
            try {
                out.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String shortMessage(Throwable error) {
        if (error == null) return "unknown";
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        return message.length() > 80 ? message.substring(0, 80) : message;
    }
}
