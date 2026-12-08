package com.cream.launcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

/**
 * The cream canvas with the full-screen app index on top.
 *
 * <p>The index is opened by a vertical drag from the left or right screen
 * edge, and that same drag scrubs the alphabet. The pull gesture is off;
 * progress fades the home away and reveals the index.</p>
 */
public class SearchOverlayLayout extends FrameLayout {

    public interface Listener {
        void onProgress(float progress);

        /**
         * Return true when the upward swipe was used to open the app index.
         * Coordinates are relative to this layout at the gesture's start.
         */
        boolean onSwipeUp(float startX, float startY);

        /** A vertical drag from the left or right screen edge. The index opens
         * on start and follows the finger until the drag ends. */
        boolean onEdgeSeekStart(boolean leftSide, float rawY);

        void onEdgeSeekMove(boolean leftSide, float rawY);

        void onEdgeSeekEnd(boolean leftSide, float rawY);

        void onOpened();

        void onClosed();
    }

    private int pullStartMaxY = Integer.MAX_VALUE;
    private boolean pullEnabled = true;

    private static final float OPEN_THRESHOLD = 0.08f;
    private static final float FLING_VELOCITY = 650f;
    private static final float CLOSED_EPSILON = 0.001f;

    private View homeView;
    private View scrimView;
    private View searchLayer;

    @Nullable
    private Listener listener;

    private int touchSlop;
    private int edgePx;
    private float progress;
    private boolean dragging;
    private boolean swipeUpChecked;
    private boolean edgeZone;
    private boolean edgeSeeking;
    private boolean edgeSeekLeft;

    private float downX;
    private float downY;
    private float dragStartY;
    private float dragStartProgress;

    @Nullable
    private ValueAnimator animator;
    @Nullable
    private VelocityTracker velocityTracker;

    public SearchOverlayLayout(Context context) {
        super(context);
        init(context);
    }

    public SearchOverlayLayout(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public SearchOverlayLayout(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        edgePx = Math.round(48f * getResources().getDisplayMetrics().density);
        setWillNotDraw(true);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        homeView = findViewById(R.id.home_layer);
        scrimView = findViewById(R.id.scrim);
        searchLayer = findViewById(R.id.search_layer);
        if (homeView == null || scrimView == null || searchLayer == null) {
            throw new IllegalStateException("SearchOverlayLayout is missing home, scrim or search layer");
        }

        // A clickable surface keeps the DOWN event long enough for the
        // parent to intercept a pull that starts on empty canvas.
        homeView.setClickable(true);
        scrimView.setAlpha(0f);
        scrimView.setClickable(false);
        searchLayer.setVisibility(INVISIBLE);
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
        if (listener != null) listener.onProgress(progress);
    }

    /** Limit where a pull may start, in this view's coordinates. */
    public void setPullStartMaxY(int maxY) {
        pullStartMaxY = maxY;
    }

    /** The pull-down gesture can be switched off when search has its own text line. */
    public void setPullEnabled(boolean enabled) {
        pullEnabled = enabled;
    }

    public float getProgress() {
        return progress;
    }

    public boolean isOpen() {
        return progress > CLOSED_EPSILON;
    }

    public void openOverlay() {
        if (progress >= 1f && animator == null) return;
        searchLayer.setVisibility(VISIBLE);
        applyVisual(0f);
        animateTo(1f, true);
    }

    /** An edge drag reveals the index as a crossfade. */
    public void openFade() {
        cancelAnimator();
        dragging = false;
        recycleVelocityTracker();
        searchLayer.setVisibility(VISIBLE);
        applyVisual(0f);
        animateTo(1f, true);
    }

    /** No entrance animation: the index is simply there, ready to type. */
    public void openImmediately() {
        cancelAnimator();
        dragging = false;
        recycleVelocityTracker();
        searchLayer.setVisibility(VISIBLE);
        applyVisual(1f);
        if (listener != null) listener.onOpened();
    }

    public void closeOverlay() {
        if (progress <= CLOSED_EPSILON) {
            searchLayer.setVisibility(INVISIBLE);
            if (listener != null) listener.onClosed();
            return;
        }
        animateTo(0f, false);
    }

    /** Used when launching an app: no exit animation is visible behind the target app. */
    public void closeImmediately() {
        cancelAnimator();
        dragging = false;
        recycleVelocityTracker();
        applyVisual(0f);
        searchLayer.setVisibility(INVISIBLE);
        if (listener != null) listener.onClosed();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (searchLayer == null) return;
        if (!dragging && animator == null) {
            applyVisual(progress);
        }
    }

    private void applyVisual(float rawProgress) {
        float clamped = Math.max(0f, Math.min(1f, rawProgress));
        progress = clamped;

        if (searchLayer != null) {
            if (rawProgress > CLOSED_EPSILON) {
                searchLayer.setVisibility(VISIBLE);
            }
            searchLayer.setTranslationY(0f);
            searchLayer.setAlpha(clamped);
            searchLayer.setImportantForAccessibility(clamped > 0.5f
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        if (homeView != null) {
            homeView.setAlpha(1f - clamped);
        }

        if (scrimView != null) {
            // The dot board must stay exactly the same while the search is
            // open: use an invisible touch-catcher instead of a dim scrim.
            scrimView.setAlpha(0f);
            boolean active = clamped > 0.02f;
            scrimView.setClickable(active);
            scrimView.setImportantForAccessibility(active
                    ? IMPORTANT_FOR_ACCESSIBILITY_YES
                    : IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        if (clamped <= CLOSED_EPSILON && !dragging && animator == null && searchLayer != null) {
            searchLayer.setVisibility(INVISIBLE);
        }

        if (listener != null) listener.onProgress(clamped);
    }

    /** How far the sheet travels from fully hidden to fully on screen. */
    private float hiddenOffset() {
        float travel = getHeight() - searchLayer.getTop();
        if (travel <= 0f) {
            travel = Math.max(searchLayer.getHeight(), getHeight());
        }
        return Math.max(1f, travel);
    }

    private void animateTo(float target, boolean opening) {
        cancelAnimator();
        searchLayer.setVisibility(VISIBLE);

        if (Math.abs(target - progress) <= CLOSED_EPSILON) {
            applyVisual(target);
            notifyEndState(target >= 1f);
            return;
        }

        ValueAnimator animation = ValueAnimator.ofFloat(progress, target);
        animation.setDuration(opening ? 300L : 240L);
        animation.setInterpolator(opening
                ? new DecelerateInterpolator(1.15f)
                : new AccelerateInterpolator(1.15f));
        animation.addUpdateListener(
                valueAnimator -> applyVisual((float) valueAnimator.getAnimatedValue()));
        animation.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator ignored) {
                if (animator != animation) return;
                animator = null;
                applyVisual(target);
                notifyEndState(target >= 1f);
            }
        });
        animator = animation;
        animation.start();
    }

    private void notifyEndState(boolean opened) {
        if (listener == null) return;
        if (opened) {
            listener.onOpened();
        } else {
            searchLayer.setVisibility(INVISIBLE);
            listener.onClosed();
        }
    }

    private void cancelAnimator() {
        if (animator == null) return;
        ValueAnimator old = animator;
        animator = null;
        old.cancel();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                dragStartProgress = progress;
                dragging = false;
                swipeUpChecked = false;
                edgeSeekLeft = downX <= edgePx;
                edgeZone = progress <= CLOSED_EPSILON
                        && (edgeSeekLeft || downX >= getWidth() - edgePx);
                edgeSeeking = false;
                if (velocityTracker == null) {
                    velocityTracker = VelocityTracker.obtain();
                } else {
                    velocityTracker.clear();
                }
                velocityTracker.addMovement(event);
                return false;

            case MotionEvent.ACTION_MOVE:
                if (velocityTracker != null) velocityTracker.addMovement(event);
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;

                if (edgeZone && !edgeSeeking && progress <= CLOSED_EPSILON
                        && Math.abs(dy) > touchSlop * 1.1f
                        && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                    edgeZone = false;
                    if (listener != null
                            && listener.onEdgeSeekStart(edgeSeekLeft, event.getRawY())) {
                        edgeSeeking = true;
                        return true;
                    }
                }

                if (!swipeUpChecked
                        && progress <= CLOSED_EPSILON
                        && dy < -touchSlop * 4f
                        && Math.abs(dy) > Math.abs(dx) * 1.5f) {
                    swipeUpChecked = true;
                    if (listener != null && listener.onSwipeUp(downX, downY)) {
                        beginSwipeUpDrag(event.getY());
                        return true;
                    }
                }

                if (!pullEnabled) return false;
                if (dragging) return true;
                if (animator != null) return false;

                if (progress <= CLOSED_EPSILON
                        && downY <= pullStartMaxY
                        && dy > touchSlop
                        && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                    beginDrag();
                    return true;
                }
                return false;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                swipeUpChecked = false;
                edgeZone = false;
                edgeSeeking = false;
                if (!dragging && velocityTracker != null) {
                    velocityTracker.clear();
                }
                return false;

            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (edgeSeeking) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    if (listener != null) {
                        listener.onEdgeSeekMove(edgeSeekLeft, event.getRawY());
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (listener != null) {
                        listener.onEdgeSeekEnd(edgeSeekLeft, event.getRawY());
                    }
                    edgeSeeking = false;
                    return true;
                default:
                    return true;
            }
        }
        if (!dragging) return false;
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(event);

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                float value = dragStartProgress
                        + (event.getY() - dragStartY) / hiddenOffset();
                applyVisual(Math.max(0f, Math.min(1f, value)));
                return true;

            case MotionEvent.ACTION_UP:
                finishDrag(true);
                return true;

            case MotionEvent.ACTION_CANCEL:
                finishDrag(false);
                return true;

            default:
                return true;
        }
    }

    private void beginDrag() {
        cancelAnimator();
        dragging = true;
        dragStartProgress = progress;
        dragStartY = downY;
        searchLayer.setVisibility(VISIBLE);
        applyVisual(progress);
    }

    /**
     * The index follows the finger from the moment the upward swipe passes
     * the slop, so it is pulled up over the home instead of snapping open.
     */
    private void beginSwipeUpDrag(float currentY) {
        cancelAnimator();
        dragging = true;
        dragStartProgress = progress;
        dragStartY = downY;
        searchLayer.setVisibility(VISIBLE);
        applyVisual(progress + (currentY - dragStartY) / hiddenOffset());
    }

    private void finishDrag(boolean fromUp) {
        float velocity = 0f;
        if (fromUp && velocityTracker != null) {
            velocityTracker.computeCurrentVelocity(1000, 12000f);
            velocity = velocityTracker.getYVelocity();
        }
        recycleVelocityTracker();

        // This panel is pulled upward: a fast flick ends with negative Y velocity.
        boolean shouldOpen = progress > OPEN_THRESHOLD || velocity < -FLING_VELOCITY;
        dragging = false;
        animateTo(shouldOpen ? 1f : 0f, shouldOpen);
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimator();
        recycleVelocityTracker();
        super.onDetachedFromWindow();
    }
}
