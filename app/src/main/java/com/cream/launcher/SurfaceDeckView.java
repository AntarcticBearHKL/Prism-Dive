package com.cream.launcher;

import android.content.Context;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/**
 * The home surface deck: one flat page at a time, filling the stage between
 * the pager strip and the dock, swiped left/right. The stage height is fixed
 * by the poster; each page scrolls only its own content.
 */
public final class SurfaceDeckView extends LinearLayout {

    public interface Host {
        View createContent(AgentSurface surface);

        default boolean isFullCard(AgentSurface surface) {
            return false;
        }

        void onPageSelected(AgentSurface surface, int index);
    }

    private final List<AgentSurface> surfaces = new ArrayList<>();
    private final FrameLayout cardHost;
    private final int touchSlop;
    private Host host;
    private int index;
    private View cardView;
    private float downX;
    private float downY;
    private boolean dragging;
    private boolean animating;
    private VelocityTracker velocityTracker;

    public SurfaceDeckView(Context context) {
        this(context, null);
    }

    public SurfaceDeckView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        cardHost = new FrameLayout(context);
        cardHost.setClipChildren(false);
        addView(cardHost, new LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));
    }

    public void setSurfaces(List<AgentSurface> next, int start, Host host) {
        this.host = host;
        surfaces.clear();
        if (next != null) surfaces.addAll(next);
        if (surfaces.isEmpty()) {
            cardHost.removeAllViews();
            cardView = null;
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        index = Math.max(0, Math.min(surfaces.size() - 1, start));
        showCard(index, false);
    }

    public AgentSurface getCurrentSurface() {
        if (index < 0 || index >= surfaces.size()) return null;
        return surfaces.get(index);
    }

    private void showCard(int position, boolean animateIn) {
        cardHost.removeAllViews();
        View card = buildCard(surfaces.get(position));
        cardView = card;
        cardHost.addView(card, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (animateIn) {
            card.setAlpha(0f);
            card.setTranslationX(dp(22));
            card.animate().alpha(1f).translationX(0f)
                    .setDuration(190L).start();
        }
    }

    private View buildCard(AgentSurface surface) {
        if (host != null && host.isFullCard(surface)) {
            View full = host.createContent(surface);
            if (full != null) return full;
        }

        ScrollView scroll = new ScrollView(getContext());
        scroll.setFillViewport(false);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        if (host != null) {
            View content = host.createContent(surface);
            if (content != null) {
                scroll.addView(content, new ScrollView.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            }
        }
        return scroll;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (cardView == null || surfaces.size() <= 1 || animating) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                beginGesture(event);
                return false;
            case MotionEvent.ACTION_MOVE:
                if (velocityTracker != null) velocityTracker.addMovement(event);
                if (!dragging && horizontalDrag(event)) {
                    beginDrag();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                endGestureTracking();
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (cardView == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                beginGesture(event);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (velocityTracker != null) velocityTracker.addMovement(event);
                if (!dragging && horizontalDrag(event)) {
                    beginDrag();
                }
                if (dragging) {
                    dragTo(event.getX() - downX);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                float velocity = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000, 8000f);
                    velocity = velocityTracker.getXVelocity();
                }
                getParent().requestDisallowInterceptTouchEvent(false);
                endGestureTracking();
                if (dragging) {
                    dragging = false;
                    finishDrag(dx, dy, velocity);
                }
                return true;
            default:
                return true;
        }
    }

    private void beginGesture(MotionEvent event) {
        downX = event.getX();
        downY = event.getY();
        dragging = false;
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        } else {
            velocityTracker.clear();
        }
        velocityTracker.addMovement(event);
    }

    private boolean horizontalDrag(MotionEvent event) {
        float dx = event.getX() - downX;
        float dy = event.getY() - downY;
        return Math.abs(dx) > touchSlop
                && Math.abs(dx) > Math.abs(dy) * 1.2f;
    }

    private void beginDrag() {
        dragging = true;
        getParent().requestDisallowInterceptTouchEvent(true);
        if (cardView != null) {
            cardView.setPivotX(cardView.getWidth() / 2f);
            cardView.setPivotY(cardView.getHeight() / 2f);
        }
    }

    private void dragTo(float rawDx) {
        if (cardView == null) return;
        float dx = rawDx;
        if ((index == 0 && dx > 0f)
                || (index == surfaces.size() - 1 && dx < 0f)) {
            dx *= 0.32f;
        }
        float width = Math.max(1f, getWidth());
        float progress = Math.min(1f, Math.abs(dx) / width);
        cardView.setTranslationX(dx);
        cardView.setAlpha(1f - progress * 0.45f);
        cardView.setScaleX(1f - progress * 0.03f);
        cardView.setScaleY(1f - progress * 0.03f);
    }

    private void finishDrag(float dx, float dy, float velocity) {
        boolean horizontal = Math.abs(dx) > Math.abs(dy) * 1.2f;
        float width = Math.max(1f, getWidth());
        boolean next = horizontal && index < surfaces.size() - 1
                && (dx < -width * 0.22f || velocity < -650f);
        boolean previous = horizontal && index > 0
                && (dx > width * 0.22f || velocity > 650f);
        if (next) {
            switchTo(index + 1, -1f);
        } else if (previous) {
            switchTo(index - 1, 1f);
        } else {
            settleBack();
        }
    }

    private void settleBack() {
        if (cardView == null) return;
        cardView.animate()
                .translationX(0f)
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160L)
                .start();
    }

    private void switchTo(int next, float direction) {
        if (animating || next < 0 || next >= surfaces.size() || cardView == null) {
            settleBack();
            return;
        }
        animating = true;
        final View outgoing = cardView;
        outgoing.animate()
                .translationX(direction * Math.max(1f, getWidth()))
                .alpha(0f)
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(150L)
                .withEndAction(() -> {
                    index = next;
                    if (host != null) host.onPageSelected(surfaces.get(index), index);
                    View incoming = buildCard(surfaces.get(index));
                    cardView = incoming;
                    cardHost.removeAllViews();
                    cardHost.addView(incoming, new FrameLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
                    incoming.setAlpha(0f);
                    incoming.setTranslationX(-direction * dp(24));
                    incoming.setScaleX(0.97f);
                    incoming.setScaleY(0.97f);
                    incoming.animate()
                            .alpha(1f)
                            .translationX(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(190L)
                            .withEndAction(() -> animating = false)
                            .start();
                })
                .start();
    }

    private void endGestureTracking() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
