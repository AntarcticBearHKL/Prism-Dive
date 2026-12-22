package com.cream.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * A large, continuous alphabet scrubber. Dragging moves the list with the
 * finger instead of jumping between letters, and the letter under the finger
 * grows and leans out of the rail. A released drag settles on that letter.
 */
public final class AlphabetRailView extends View {
    public interface Listener {
        void onScrub(float position);

        void onLetter(String letter);

        void onSearch();
    }

    private static final int TOUCH_WIDTH_DP = 84;
    private static final int LETTER_INSET_DP = 24;
    private static final float BULGE_MAX_DP = 28f;
    private static final float BULGE_REST_DP = 0f;
    private static final float BULGE_FALLOFF = 3.5f;
    private static final float BASE_TEXT_SP = 14f;
    private static final float ACTIVE_SCALE = 0.7f;
    private static final float SLOT_MAX_DP = 22f;
    private static final int VERTICAL_PADDING_DP = 6;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint searchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<String> letters = new ArrayList<>();
    private Listener listener;
    private float activePosition = -1f;
    private float touchPosition = -1f;
    private int touchIndex = -1;
    private int hapticIndex = -1;
    private boolean touching;
    private boolean searchZone;
    private boolean leftHanded;

    public AlphabetRailView(Context context) {
        this(context, null);
    }

    public AlphabetRailView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AlphabetRailView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Fonts.bold());
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                BASE_TEXT_SP, getResources().getDisplayMetrics()));
        searchPaint.setStyle(Paint.Style.STROKE);
        searchPaint.setStrokeWidth(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                1.6f, getResources().getDisplayMetrics()));
        searchPaint.setStrokeCap(Paint.Cap.ROUND);
        int pad = Math.round(dp(VERTICAL_PADDING_DP));
        setPadding(0, pad, 0, pad);
        setContentDescription("Alphabet index");
        setClickable(true);
    }

    public void setListener(Listener value) {
        listener = value;
    }

    /** The left-handed index puts the rail on the left and bulges inward. */
    public void setLeftHanded(boolean value) {
        if (leftHanded == value) return;
        leftHanded = value;
        invalidate();
    }

    public void setLetters(List<String> next) {
        letters.clear();
        if (next != null) letters.addAll(next);
        activePosition = -1f;
        touchPosition = -1f;
        touchIndex = -1;
        hapticIndex = -1;
        touching = false;
        searchZone = false;
        requestLayout();
        invalidate();
    }

    /** Highlight the section with this letter, without jumping. */
    public void setActiveLetter(String letter) {
        int index = letters.indexOf(letter);
        setActivePosition(index);
    }

    /** A fractional index: 1.5 places the emphasis halfway from B to C. */
    public void setActivePosition(float position) {
        if (letters.isEmpty()) {
            activePosition = -1f;
            invalidate();
            return;
        }
        float next = Math.max(0f, Math.min(letters.size() - 1, position));
        if (touching || Math.abs(next - activePosition) < 0.001f) return;
        activePosition = next;
        invalidate();
    }

    public boolean isTouching() {
        return touching;
    }

    public boolean hasLetters() {
        return !letters.isEmpty();
    }

    public float blockTopY() {
        return letters.isEmpty() ? 0f : blockTop();
    }

    public float blockBottomY() {
        if (letters.isEmpty()) return 0f;
        return blockTop() + slotHeight() * (letters.size() + 1);
    }

    /** Fractional section position for a local y coordinate on this rail. */
    public float scrubPositionForY(float y) {
        int count = letters.size();
        if (count <= 0) return 0f;
        float slot = slotHeight();
        if (slot <= 0f) return 0f;
        float raw = (y - blockTop()) / slot;
        return Math.max(0f, Math.min(count - 1, raw - 1.5f));
    }

    /** Local y coordinate that places the given fractional position in the rail. */
    public float yForScrubPosition(float position) {
        if (letters.isEmpty()) return 0f;
        float clamped = Math.max(0f, Math.min(letters.size() - 1, position));
        return blockTop() + slotHeight() * (clamped + 1.5f);
    }

    /** Drop any in-flight scrub when the rail is hidden mid-gesture. */
    public void cancelTouch() {
        touching = false;
        searchZone = false;
        touchPosition = -1f;
        touchIndex = -1;
        hapticIndex = -1;
        invalidate();
    }

    /** Begin a scrub started from the screen edge, not from the rail itself. */
    public void beginExternalScrub(float y) {
        if (letters.isEmpty()) return;
        touching = true;
        scrubAt(y);
    }

    /** Continue an edge-driven scrub. */
    public void externalScrubTo(float y) {
        if (!touching) return;
        scrubAt(y);
    }

    /** Settle an edge-driven scrub on the last letter. */
    public void endExternalScrub() {
        if (!touching) return;
        touching = false;
        if (touchPosition >= 0f) activePosition = touchPosition;
        touchPosition = -1f;
        if (listener != null && touchIndex >= 0 && touchIndex < letters.size()) {
            listener.onLetter(letters.get(touchIndex));
        }
        touchIndex = -1;
        hapticIndex = -1;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                TOUCH_WIDTH_DP, getResources().getDisplayMetrics());
        // Wrap the search row plus the present letters only; the rail sits
        // 1/8 above the bottom edge instead of spanning the full screen.
        int rows = Math.max(1, letters.size() + 1);
        int height = (int) Math.ceil(dp(SLOT_MAX_DP) * rows)
                + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(
                resolveSize(width, widthMeasureSpec),
                resolveSize(height, heightMeasureSpec));
    }

    private float availableHeight() {
        return getHeight() - getPaddingTop() - getPaddingBottom();
    }

    private float slotHeight() {
        if (letters.isEmpty()) return 0f;
        float available = availableHeight();
        return Math.max(1f, Math.min(dp(SLOT_MAX_DP),
                available / Math.max(1, letters.size() + 1)));
    }

    private float blockTop() {
        // Halfway between the vertically centred block and the bottom edge.
        float block = slotHeight() * (letters.size() + 1);
        return getPaddingTop() + Math.max(0f, (availableHeight() - block) * 0.75f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int count = letters.size();
        if (count == 0) return;
        float top = blockTop();
        float slot = slotHeight();
        float baseX = leftHanded ? dp(LETTER_INSET_DP) : getWidth() - dp(LETTER_INSET_DP);
        // On very short rails shrink the type so neighboring glyphs never collide.
        float baseSize = Math.min(sp(BASE_TEXT_SP), slot * 0.82f);
        int accent = getContext().getColor(R.color.accent);
        int muted = getContext().getColor(R.color.muted);
        boolean touchActive = touching;
        float focus = touchActive ? touchPosition : activePosition;
        int activeIndex = focus < 0f ? -1 : Math.round(focus);

        // Keep the glyph size fixed and scale on the canvas: changing
        // Paint text size every frame re-hints the font and makes the
        // letters visibly tremble during a scrub.
        paint.setTextSize(baseSize);
        Paint.FontMetrics metrics = paint.getFontMetrics();
        float baseline = -(metrics.ascent + metrics.descent) / 2f;

        // The magnifier occupies the row above A and opens the search field.
        float searchY = top + slot * 0.5f;
        searchPaint.setColor(searchZone ? accent : muted);
        canvas.drawCircle(baseX, searchY, dp(5.4f), searchPaint);
        float handle = leftHanded ? -1f : 1f;
        canvas.drawLine(baseX + handle * dp(3.8f), searchY + dp(3.8f),
                baseX + handle * dp(8.4f), searchY + dp(8.4f), searchPaint);

        for (int i = 0; i < count; i++) {
            float influence = 0f;
            if (touchActive) {
                influence = Math.max(0f,
                        1f - Math.abs(i - focus) / BULGE_FALLOFF);
            }
            float scale = 1f + ACTIVE_SCALE * influence;
            paint.setColor(touchActive
                    ? blend(muted, accent, influence)
                    : (i == activeIndex ? accent : muted));

            float centerY = top + slot * (i + 1.5f);
            float bulge = touchActive ? dp(BULGE_MAX_DP) * influence : 0f;
            canvas.save();
            canvas.translate(leftHanded ? baseX + bulge : baseX - bulge, centerY);
            canvas.scale(scale, scale);
            canvas.drawText(letters.get(i), 0f, baseline, paint);
            canvas.restore();
        }

    }

    private boolean inSearchZone(float y) {
        float top = blockTop();
        return y >= top && y < top + slotHeight();
    }

    private boolean inScrubBlock(float y) {
        float top = blockTop();
        float bottom = top + slotHeight() * (letters.size() + 1);
        return y >= top && y <= bottom;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (letters.isEmpty() || getVisibility() != VISIBLE) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!inScrubBlock(event.getY())) return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                if (inSearchZone(event.getY())) {
                    searchZone = true;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    invalidate();
                    return true;
                }
                touching = true;
                scrubAt(event.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                getParent().requestDisallowInterceptTouchEvent(true);
                if (searchZone) return true;
                touching = true;
                scrubAt(event.getY());
                return true;
            case MotionEvent.ACTION_UP:
                getParent().requestDisallowInterceptTouchEvent(false);
                if (searchZone) {
                    searchZone = false;
                    invalidate();
                    if (listener != null) listener.onSearch();
                    return true;
                }
                endExternalScrub();
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                searchZone = false;
                endExternalScrub();
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private void scrubAt(float y) {
        int count = letters.size();
        float top = blockTop();
        float slot = slotHeight();
        if (slot <= 0f) return;

        float raw = (y - top) / slot;
        float position = Math.max(0f, Math.min(count - 1, raw - 1.5f));
        if (touching && Math.abs(position - touchPosition) < 0.0005f) return;
        touchPosition = position;

        int nearest = Math.max(0, Math.min(count - 1, Math.round(position)));
        touchIndex = nearest;
        if (hapticIndex < 0
                || (nearest != hapticIndex && Math.abs(position - hapticIndex) > 0.55f)) {
            hapticIndex = nearest;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }

        if (listener != null) listener.onScrub(position);
        invalidate();
    }

    private float dp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    private float sp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                getResources().getDisplayMetrics());
    }

    private static int blend(int from, int to, float amount) {
        float t = Math.max(0f, Math.min(1f, amount));
        int red = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int green = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int blue = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.rgb(red, green, blue);
    }
}
