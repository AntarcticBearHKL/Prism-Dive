package com.cream.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.Nullable;

/** A heavy vertical masthead that stretches to the full height of its rail. */
public final class VerticalMastheadView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float baseSizePx;
    private final int inkColor;
    private final int accentColor;
    private final int mutedColor;
    private final String text = "I PERCEIVE.";
    private boolean muted;

    public VerticalMastheadView(Context context) {
        this(context, null);
    }

    public VerticalMastheadView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VerticalMastheadView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        baseSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 64f,
                getResources().getDisplayMetrics());
        paint.setTypeface(Fonts.bold());
        paint.setTextSize(baseSizePx);
        paint.setTextAlign(Paint.Align.LEFT);
        inkColor = context.getColor(R.color.ink);
        accentColor = context.getColor(R.color.accent);
        mutedColor = context.getColor(R.color.muted);
        paint.setColor(accentColor);
        paint.setLetterSpacing(0f);
    }

    /** Draws the whole masthead in the muted gray used for the inactive state. */
    public void setMuted(boolean muted) {
        this.muted = muted;
        invalidate();
    }

    public float getMastheadTextSize() {
        return paint.getTextSize();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = resolveSize(
                (int) Math.ceil(paint.getFontSpacing())
                        + getPaddingLeft() + getPaddingRight(),
                widthMeasureSpec);
        int height = (int) Math.ceil(paint.measureText(text))
                + getPaddingTop() + getPaddingBottom();
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        if (heightMode == MeasureSpec.AT_MOST) {
            height = Math.min(height, heightSize);
        } else if (heightMode == MeasureSpec.EXACTLY) {
            height = heightSize;
        }
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float centerX = getWidth() / 2f;
        float centerY = getHeight() / 2f;
        Paint.FontMetrics metrics = paint.getFontMetrics();
        float baseline = centerY - (metrics.ascent + metrics.descent) / 2f;
        float total = paint.measureText(text);
        float x = centerX - total / 2f;

        canvas.save();
        canvas.rotate(-90f, centerX, centerY);
        for (int i = 0; i < text.length(); i++) {
            String glyph = String.valueOf(text.charAt(i));
            boolean ink = i == 0 || i == text.length() - 1;
            paint.setColor(muted ? mutedColor : (ink ? inkColor : accentColor));
            canvas.drawText(glyph, x, baseline, paint);
            x += paint.measureText(glyph);
        }
        canvas.restore();
    }
}
