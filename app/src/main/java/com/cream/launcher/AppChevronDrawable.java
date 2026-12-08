package com.cream.launcher;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Three thin chevrons used as the separator between app names. */
public final class AppChevronDrawable extends Drawable {

    private static final int CHEVRON_COUNT = 3;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float chevronWidthPx;
    private final float heightPx;
    private final float gapPx;
    private final float verticalOffsetPx;

    public AppChevronDrawable(float textSizePx, int color) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.MITER);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStrokeWidth(Math.max(2f, textSizePx * 0.06f));
        paint.setColor(color);
        paint.setStrokeMiter(6f);
        chevronWidthPx = textSizePx * 0.42f;
        heightPx = textSizePx * 0.68f;
        gapPx = textSizePx * 0.10f;
        verticalOffsetPx = textSizePx * 0.042f;
    }

    @Override
    public int getIntrinsicWidth() {
        return Math.round(chevronWidthPx * CHEVRON_COUNT
                + gapPx * (CHEVRON_COUNT - 1));
    }

    @Override
    public int getIntrinsicHeight() {
        return Math.round(heightPx);
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        float height = getBounds().height();
        float inset = paint.getStrokeWidth() / 2f;
        float middle = height / 2f;

        canvas.save();
        canvas.translate(0f, verticalOffsetPx);
        for (int i = 0; i < CHEVRON_COUNT; i++) {
            float left = i * (chevronWidthPx + gapPx);

            // Find the tip so the mitred point ends exactly at this chevron's
            // right edge, even with a thin stroke.
            float tipX = chevronWidthPx - inset;
            for (int j = 0; j < 4; j++) {
                float dx = Math.max(1f, tipX - inset);
                float halfAngle = (float) Math.atan((middle - inset) / dx);
                float miter = (float) (inset / Math.sin(halfAngle));
                tipX = chevronWidthPx - miter;
            }

            path.reset();
            path.moveTo(left + inset, inset);
            path.lineTo(left + tipX, middle);
            path.lineTo(left + inset, height - inset);
            canvas.drawPath(path, paint);
        }
        canvas.restore();
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
