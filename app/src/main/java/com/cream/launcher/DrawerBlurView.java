package com.cream.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * Frosted glass over a real snapshot: it paints pixels sampled from the
 * content underneath (the agenda list) and lets the renderer apply a Gaussian
 * blur. With {@link #setFadeBottom(boolean)} the frosted layer turns fully
 * transparent toward the bottom so the top veil has no hard edge. No diffuse
 * gradients or generated haze are drawn here.
 */
final class DrawerBlurView extends View {

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PorterDuffXfermode maskMode =
            new PorterDuffXfermode(PorterDuff.Mode.DST_IN);
    @Nullable
    private Bitmap backdrop;
    @Nullable
    private LinearGradient fadeGradient;
    private int fadeHeight;
    private float cropTopPx;
    private int contentHeightPx;
    private boolean fadeBottom;

    DrawerBlurView(Context context) {
        this(context, null);
    }

    DrawerBlurView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        float radius = 24f * getResources().getDisplayMetrics().density;
        setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
    }

    /** Draws the entire bitmap, scaled to this view. */
    void setBackdrop(@Nullable Bitmap bitmap) {
        backdrop = bitmap;
        contentHeightPx = 0;
        invalidate();
    }

    /**
     * Draws the part of {@code bitmap} (which represents content that is
     * {@code contentHeightPx} tall) starting at {@code cropTopPx}, anchored to
     * the top of this view.
     */
    /**
     * When enabled, the frosted layer is opaque at the top and fades linearly
     * to fully transparent at the bottom edge.
     */
    void setFadeBottom(boolean fade) {
        if (fadeBottom == fade) return;
        fadeBottom = fade;
        invalidate();
    }

    void setWindow(@Nullable Bitmap bitmap, float cropTopPx, int contentHeightPx) {
        backdrop = bitmap;
        this.cropTopPx = cropTopPx;
        this.contentHeightPx = contentHeightPx;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        if (!fadeBottom) {
            drawFrosted(canvas, width, height);
            return;
        }
        int layer = canvas.saveLayer(0f, 0f, width, height, null);
        drawFrosted(canvas, width, height);
        if (fadeGradient == null || fadeHeight != height) {
            fadeHeight = height;
            fadeGradient = new LinearGradient(0f, 0f, 0f, height,
                    0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
        }
        maskPaint.setShader(fadeGradient);
        maskPaint.setXfermode(maskMode);
        canvas.drawRect(0f, 0f, width, height, maskPaint);
        canvas.restoreToCount(layer);
    }

    private void drawFrosted(Canvas canvas, int width, int height) {
        canvas.drawColor(0xFFFFFA);
        if (backdrop == null || backdrop.isRecycled()) return;
        if (contentHeightPx <= 0) {
            canvas.drawBitmap(backdrop,
                    new Rect(0, 0, backdrop.getWidth(), backdrop.getHeight()),
                    new Rect(0, 0, width, height), paint);
            return;
        }
        float crop = Math.max(0f, Math.min(contentHeightPx - 1f, cropTopPx));
        float visibleHeight = Math.min(height, contentHeightPx - crop);
        if (visibleHeight <= 0f) return;
        float scaleY = backdrop.getHeight() / (float) contentHeightPx;
        int top = Math.max(0, Math.min(backdrop.getHeight() - 1, Math.round(crop * scaleY)));
        Rect src = new Rect(0, top, backdrop.getWidth(), backdrop.getHeight());
        RectF dst = new RectF(0f, 0f, width, visibleHeight);
        canvas.drawBitmap(backdrop, src, dst, paint);
    }
}
