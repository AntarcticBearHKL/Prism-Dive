package com.cream.launcher;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.IOException;
import java.util.Random;

/** Draws the approved plain-text quote and applies it as the lock-screen wallpaper. */
final class LockWallpaper {

    private static final String TAG = "CreamLockWallpaper";

    private static final String[] FIRST = {
            "And medicine, law,",
            "business, engineering —",
            "these are noble pursuits",
            "and necessary to",
            "sustain life."
    };
    private static final String[] SECOND = {
            "But poetry, beauty,",
            "romance, love — these",
            "are what we stay",
            "alive for."
    };

    private LockWallpaper() {
    }

    static boolean apply(Context context) {
        WallpaperManager manager = WallpaperManager.getInstance(context);
        try {
            if (!manager.isWallpaperSupported() || !manager.isSetWallpaperAllowed()) {
                Log.w(TAG, "Wallpaper changes are not allowed");
                return false;
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to query wallpaper support", error);
            return false;
        }

        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int width = Math.max(1, metrics.widthPixels);
        int height = Math.max(1, metrics.heightPixels);

        try {
            manager.suggestDesiredDimensions(width, height);
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to suggest wallpaper dimensions", error);
        }

        Bitmap bitmap = render(width, height);
        boolean applied = false;
        try {
            manager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK);
            applied = true;
        } catch (IOException | SecurityException error) {
            Log.e(TAG, "Unable to set lock wallpaper", error);
        } finally {
            bitmap.recycle();
        }
        Log.i(TAG, "Lock wallpaper applied = " + applied);
        return applied;
    }

    private static Bitmap render(int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
        background.setShader(new LinearGradient(0f, 0f, width * 0.35f, height,
                Color.parseColor("#F8F1E5"), Color.parseColor("#EFE4D2"),
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, width, height, background);

        Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
        highlight.setShader(new RadialGradient(width * 0.82f, 0f, width * 1.1f,
                new int[]{0x26FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, width, height, highlight);

        drawGrain(canvas, width, height);

        float scale = width / 346f;
        float textSize = 21f * scale;
        float lineHeight = textSize * 1.65f;
        float paragraphGap = 26f * scale;
        float top = height * (290f / 766f) - lineHeight;

        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        text.setColor(Color.parseColor("#D95F3D"));
        text.setTextSize(textSize);
        text.setTextAlign(Paint.Align.CENTER);
        text.setSubpixelText(true);

        Paint.FontMetrics metrics = text.getFontMetrics();
        float fontHeight = metrics.descent - metrics.ascent;
        float leading = (lineHeight - fontHeight) / 2f;
        float baseline = top + leading - metrics.ascent;
        float center = width / 2f;

        for (String line : FIRST) {
            canvas.drawText(line, center, baseline, text);
            baseline += lineHeight;
        }
        baseline += paragraphGap;
        for (String line : SECOND) {
            canvas.drawText(line, center, baseline, text);
            baseline += lineHeight;
        }
        return bitmap;
    }

    private static void drawGrain(Canvas canvas, int width, int height) {
        final int size = 96;
        Bitmap noise = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int[] pixels = new int[size * size];
        Random random = new Random(23L);
        for (int i = 0; i < pixels.length; i++) {
            int alpha = random.nextInt(15);
            int value = random.nextBoolean() ? 0 : 255;
            pixels[i] = (alpha << 24) | (value << 16) | (value << 8) | value;
        }
        noise.setPixels(pixels, 0, size, 0, 0, size, size);

        Paint grain = new Paint();
        grain.setShader(new BitmapShader(noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        grain.setAlpha(12);
        canvas.drawRect(0f, 0f, width, height, grain);
        noise.recycle();
    }
}
