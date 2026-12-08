package com.cream.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

/** A row of small flat squares that fills the gap between temperature and sky. */
public final class WeatherBlocksView extends View {

    public interface Listener {
        void onScrub(int index, int count);

        void onRelease(boolean moved);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float minGap;
    private static final int HOUR_COUNT = 24;
    private int[] colors;
    @Nullable
    private Listener listener;
    private int lastIndex = -1;
    private boolean moved;

    public WeatherBlocksView(Context context) {
        this(context, null);
    }

    public WeatherBlocksView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public WeatherBlocksView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        minGap = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2,
                getResources().getDisplayMetrics());
        colors = new int[]{context.getColor(R.color.muted)};
        setClickable(true);
    }

    public void setColors(int[] value) {
        colors = value == null || value.length == 0
                ? new int[]{getContext().getColor(R.color.muted)}
                : value;
        invalidate();
    }

    public void setListener(@Nullable Listener value) {
        listener = value;
    }

    private int blockCount() {
        return HOUR_COUNT;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (listener == null || getWidth() <= 0f) {
            return super.onTouchEvent(event);
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                lastIndex = -1;
                moved = false;
                scrubAt(event.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                int before = lastIndex;
                scrubAt(event.getX());
                if (lastIndex != before) moved = true;
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                lastIndex = -1;
                listener.onRelease(moved);
                return true;
            default:
                return true;
        }
    }

    private void scrubAt(float x) {
        int count = blockCount();
        if (count <= 0) return;
        float width = getWidth();
        int index = (int) (Math.max(0f, Math.min(1f, x / width)) * count);
        index = Math.max(0, Math.min(count - 1, index));
        if (index == lastIndex) return;
        lastIndex = index;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        listener.onScrub(index, count);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        int count = HOUR_COUNT;
        float width = getWidth();
        float height = getHeight();
        if (width <= 0f || height <= 0f) return;

        float gap = Math.min(minGap, width / (count * 4f));
        float cellWidth = Math.max(1f, (width - gap * (count - 1)) / count);
        float inset = Math.min(dp(2f), height / 6f);
        float top = inset;
        float bottom = height - inset;
        for (int i = 0; i < count; i++) {
            paint.setColor(colors[i % colors.length]);
            float left = i * (cellWidth + gap);
            canvas.drawRect(left, top, left + cellWidth, bottom, paint);
        }
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
