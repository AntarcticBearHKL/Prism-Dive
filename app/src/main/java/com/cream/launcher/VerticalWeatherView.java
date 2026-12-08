package com.cream.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * The current weather set vertically in the left rail: temperature, condition
 * and region, all in one heavy size and reading bottom to top.
 */
public final class VerticalWeatherView extends View {

    private static final float TEXT_SP = 26f;
    private static final float TRACKING_SP = 3.5f;

    private final Paint tempPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint conditionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint locationPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float lineGap;
    private final float tracking;

    private String temperature = "--°C";
    private String condition = "WEATHER";
    private String location = "";

    public VerticalWeatherView(Context context) {
        this(context, null);
    }

    public VerticalWeatherView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VerticalWeatherView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        Typeface black = Typeface.create("sans-serif-black", Typeface.NORMAL);
        configure(tempPaint, black);
        configure(conditionPaint, black);
        configure(locationPaint, black);
        tracking = sp(TRACKING_SP);
        lineGap = dp(8f);
        int color = context.getColor(R.color.ink);
        tempPaint.setColor(color);
        conditionPaint.setColor(color);
        locationPaint.setColor(color);
    }

    private void configure(Paint paint, Typeface typeface) {
        paint.setTypeface(typeface);
        paint.setTextSize(sp(TEXT_SP));
        paint.setTextAlign(Paint.Align.CENTER);
    }

    public void setWeather(String temperature, String condition, String location,
                           int tempColor, int conditionColor, int locationColor) {
        this.temperature = temperature == null ? "--°C" : temperature;
        this.condition = condition == null ? "WEATHER"
                : condition.toUpperCase(java.util.Locale.ROOT);
        this.location = location == null ? ""
                : location.toUpperCase(java.util.Locale.ROOT);
        tempPaint.setColor(tempColor);
        conditionPaint.setColor(conditionColor);
        locationPaint.setColor(locationColor);
        requestLayout();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float tempLength = lineLength(temperature, tempPaint);
        float conditionLength = lineLength(condition, conditionPaint);
        boolean hasLocation = !location.isEmpty();
        float total = tempLength + conditionLength
                + (hasLocation ? lineLength(location, locationPaint) : 0f);
        int lines = hasLocation ? 3 : 2;
        float wrapHeight = total + lineGap * (lines + 1);
        int measuredHeight = resolveSize(Math.round(wrapHeight), heightMeasureSpec);
        int measuredWidth = resolveSize(
                Math.round(Math.max(tempPaint.getFontSpacing(),
                        Math.max(conditionPaint.getFontSpacing(),
                                locationPaint.getFontSpacing()))),
                widthMeasureSpec);
        setMeasuredDimension(measuredWidth, measuredHeight);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float centerX = getWidth() / 2f;
        float height = getHeight();
        float tempLength = lineLength(temperature, tempPaint);
        float conditionLength = lineLength(condition, conditionPaint);
        boolean hasLocation = !location.isEmpty();
        float locationLength = hasLocation ? lineLength(location, locationPaint) : 0f;

        // Temperature pins to the very top, the region to the very bottom,
        // and the condition sits in the exact middle of the two.
        float tempCenter = tempLength / 2f;
        float locationCenter = height - locationLength / 2f;
        float conditionCenter = (tempLength + (height - locationLength)) / 2f;

        drawRotatedLine(canvas, temperature, tempPaint, centerX, tempCenter);
        drawRotatedLine(canvas, condition, conditionPaint, centerX, conditionCenter);
        if (hasLocation) {
            drawRotatedLine(canvas, location, locationPaint, centerX, locationCenter);
        }
    }

    private void drawRotatedLine(Canvas canvas, String text, Paint paint,
                                 float centerX, float centerY) {
        float total = lineLength(text, paint);
        Rect ink = new Rect();
        paint.getTextBounds(text, 0, text.length(), ink);
        float baseline = centerY - (ink.top + ink.bottom) / 2f;
        canvas.save();
        canvas.rotate(-90f, centerX, centerY);
        float x = centerX - total / 2f;
        for (int i = 0; i < text.length(); i++) {
            float width = paint.measureText(text, i, i + 1);
            canvas.drawText(text, i, i + 1, x + width / 2f, baseline, paint);
            x += width + tracking;
        }
        canvas.restore();
    }

    private float lineLength(String text, Paint paint) {
        if (text.isEmpty()) return 0f;
        float total = 0f;
        for (int i = 0; i < text.length(); i++) {
            total += paint.measureText(text, i, i + 1);
            if (i < text.length() - 1) total += tracking;
        }
        return total;
    }

    private float sp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                getResources().getDisplayMetrics());
    }

    private float dp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }
}
