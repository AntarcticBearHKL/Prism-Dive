package com.cream.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

/** Hollow rings that mark the current card in the home surface deck. */
public final class SurfaceDotsView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int count;
    private int selected;

    public SurfaceDotsView(Context context) {
        this(context, null);
    }

    public SurfaceDotsView(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        setClickable(false);
        setFocusable(false);
    }

    public void setDots(int count, int selected) {
        this.count = Math.max(0, count);
        this.selected = Math.max(0, Math.min(this.count - 1, selected));
        setVisibility(this.count > 0 ? VISIBLE : GONE);
        requestLayout();
        invalidate();
    }

    public void setSelected(int selected) {
        if (this.selected == selected) return;
        this.selected = Math.max(0, Math.min(count - 1, selected));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int diameter = dp(9);
        int gap = dp(13);
        int width = count <= 0 ? 0
                : count * diameter + (count - 1) * gap;
        setMeasuredDimension(
                resolveSize(width, widthMeasureSpec),
                resolveSize(dp(16), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (count <= 0) return;
        float diameter = dp(9);
        float gap = dp(13);
        float centerY = getHeight() / 2f;
        int accent = getContext().getColor(R.color.accent);
        int faint = getContext().getColor(R.color.faint);

        for (int i = 0; i < count; i++) {
            boolean active = i == selected;
            float centerX = i * (diameter + gap) + diameter / 2f;
            paint.setColor(active ? accent : faint);
            paint.setStrokeWidth(dp(active ? 1.7f : 1.1f));
            canvas.drawCircle(centerX, centerY,
                    dp(active ? 4.1f : 3.0f), paint);
        }
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
