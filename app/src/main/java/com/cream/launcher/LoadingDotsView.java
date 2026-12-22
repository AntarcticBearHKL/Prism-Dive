package com.cream.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** Three dots pulsing in sequence while a transcription is in flight. */
public final class LoadingDotsView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dotRadius;
    private final float gap;
    private ValueAnimator animator;
    private float phase;

    public LoadingDotsView(Context context) {
        this(context, null);
    }

    public LoadingDotsView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public LoadingDotsView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        paint.setColor(context.getColor(R.color.accent));
        dotRadius = dp(3f);
        gap = dp(7f);
    }

    public void setDotColor(int color) {
        paint.setColor(color);
        invalidate();
    }

    public void start() {
        if (animator != null) return;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(900L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(animation -> {
            phase = (float) animation.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    public void stop() {
        if (animator == null) return;
        animator.cancel();
        animator = null;
        phase = 0f;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float centerY = getHeight() / 2f;
        float total = dotRadius * 6f + gap * 2f;
        float left = (getWidth() - total) / 2f + dotRadius;
        for (int i = 0; i < 3; i++) {
            float offset = phase - i * 0.18f;
            float wave = (float) (0.5 + 0.5 * Math.sin(offset * Math.PI * 2));
            paint.setAlpha((int) (70 + 185 * wave));
            canvas.drawCircle(left + i * (dotRadius * 2f + gap), centerY, dotRadius, paint);
        }
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
