package com.cream.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

/** A quiet, fixed heartbeat that runs a sense → think → act loop. */
public final class HeartbeatView extends View {

    private static final long CYCLE_MS = 3200L;

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public HeartbeatView(Context context) {
        this(context, null);
    }

    public HeartbeatView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public HeartbeatView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(dp(1f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setColor(context.getColor(R.color.faint));
        linePaint.setAlpha(140);
        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(context.getColor(R.color.accent));
        labelPaint.setColor(context.getColor(R.color.muted));
        labelPaint.setTextSize(sp(7f));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelPaint.setLetterSpacing(0.18f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!isShown()) return;
        float width = getWidth();
        float centerY = getHeight() / 2f;
        float left = dp(2);
        float right = width - dp(2);
        if (right <= left) return;

        // A thin baseline with three soft stops: sense, think, act.
        canvas.drawLine(left, centerY, right, centerY, linePaint);
        float[] stops = {0.16f, 0.5f, 0.84f};
        String[] names = {"S", "T", "A"};
        for (int i = 0; i < stops.length; i++) {
            float x = left + (right - left) * stops[i];
            canvas.drawLine(x, centerY - dp(5), x, centerY + dp(5), linePaint);
            labelPaint.setTextSize(sp(7f));
            canvas.drawText(names[i], x, centerY + dp(13), labelPaint);
        }

        long now = SystemClock.uptimeMillis();
        float phase = (now % CYCLE_MS) / (float) CYCLE_MS;
        // Ease the pulse through the three stops rather than a raw linear sweep.
        float eased = phase < 0.5f
                ? 2f * phase * phase
                : 1f - (float) Math.pow(-2f * phase + 2f, 2f) / 2f;
        float x = left + (right - left) * eased;
        float trail = dp(28);
        Paint trailPaint = new Paint(linePaint);
        trailPaint.setColor(getContext().getColor(R.color.accent));
        trailPaint.setAlpha(90);
        trailPaint.setStrokeWidth(dp(1.5f));
        canvas.drawLine(Math.max(left, x - trail), centerY, x, centerY, trailPaint);
        canvas.drawCircle(x, centerY, dp(3.2f), dotPaint);

        postInvalidateOnAnimation();
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private float sp(float value) {
        return value * getResources().getDisplayMetrics().scaledDensity;
    }
}
