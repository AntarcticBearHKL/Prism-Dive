package com.cream.launcher;

import android.content.Context;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The home surface deck: one flat page at a time, filling the body area and
 * swiped left/right. A tiny count and hollow rings sit underneath.
 */
public final class SurfaceDeckView extends LinearLayout {

    public interface Host {
        View createContent(AgentSurface surface);

        default boolean isFullCard(AgentSurface surface) {
            return false;
        }

        boolean canReply(AgentSurface surface);

        void onReply(AgentSurface surface);

        void onClose(AgentSurface surface);

        void onPageSelected(AgentSurface surface, int index);
    }

    private final List<AgentSurface> surfaces = new ArrayList<>();
    private final FrameLayout cardHost;
    private final LinearLayout dotsRow;
    private final SurfaceDotsView dots;
    private final TextView pageCount;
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

        dotsRow = new LinearLayout(context);
        dotsRow.setOrientation(HORIZONTAL);
        dotsRow.setGravity(Gravity.CENTER);
        dotsRow.setVisibility(GONE);
        LayoutParams rowParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rowParams.gravity = Gravity.CENTER_HORIZONTAL;
        rowParams.topMargin = dp(10);
        rowParams.bottomMargin = dp(2);
        addView(dotsRow, rowParams);

        dots = new SurfaceDotsView(context);
        dotsRow.addView(dots, new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        pageCount = new TextView(context);
        pageCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        pageCount.setTextColor(context.getColor(R.color.muted));
        pageCount.setTypeface(android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL));
        pageCount.setLetterSpacing(0.16f);
        pageCount.setIncludeFontPadding(false);
        pageCount.setPadding(dp(10), 0, 0, 0);
        dotsRow.addView(pageCount, new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    public void setSurfaces(List<AgentSurface> next, int start, Host host) {
        this.host = host;
        surfaces.clear();
        if (next != null) surfaces.addAll(next);
        if (surfaces.isEmpty()) {
            cardHost.removeAllViews();
            cardView = null;
            dots.setDots(0, 0);
            dotsRow.setVisibility(GONE);
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        index = Math.max(0, Math.min(surfaces.size() - 1, start));
        dots.setDots(surfaces.size(), index);
        dotsRow.setVisibility(surfaces.size() > 0 ? VISIBLE : GONE);
        updatePageCount();
        showCard(index, false);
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

        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        card.setPadding(0, dp(2), 0, 0);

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
        card.addView(scroll, new LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));

        View topRule = new View(getContext());
        topRule.setBackgroundColor(getContext().getColor(R.color.line));
        LayoutParams topRuleParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(1));
        topRuleParams.topMargin = dp(12);
        card.addView(topRule, topRuleParams);

        LinearLayout actions = new LinearLayout(getContext());
        actions.setOrientation(HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        boolean canReply = host != null && host.canReply(surface);

        if (canReply) {
            actions.addView(lineAction("REPLY", true,
                    () -> host.onReply(surface)), new LayoutParams(
                    0, dp(60), 1f));
            View divider = new View(getContext());
            divider.setBackgroundColor(getContext().getColor(R.color.line));
            LayoutParams dividerParams = new LayoutParams(dp(1), dp(24));
            dividerParams.gravity = Gravity.CENTER_VERTICAL;
            actions.addView(divider, dividerParams);
        }

        actions.addView(lineAction("CLOSE", false,
                () -> host.onClose(surface)), new LayoutParams(
                0, dp(60), 1f));

        card.addView(actions, new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(60)));

        View bottomRule = new View(getContext());
        bottomRule.setBackgroundColor(getContext().getColor(R.color.line));
        card.addView(bottomRule, new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(1)));
        return card;
    }

    private View lineAction(String labelText, boolean primary,
                            Runnable action) {
        LinearLayout cell = new LinearLayout(getContext());
        cell.setOrientation(HORIZONTAL);
        cell.setGravity(Gravity.CENTER);
        cell.setBackgroundResource(R.drawable.deck_action_line_bg);
        cell.setClickable(true);

        int color = getContext().getColor(
                primary ? R.color.accent : R.color.ink_soft);

        TextView labelView = actionLabel(labelText, color);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        labelView.setLetterSpacing(0.18f);
        cell.addView(labelView);

        cell.setOnClickListener(target -> {
            target.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        });
        PressMotion.attach(cell, 0.985f, 0.55f);
        return cell;
    }

    private TextView actionLabel(String value, int color) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        view.setTextColor(color);
        view.setTypeface(android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL));
        view.setLetterSpacing(0.18f);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private void updatePageCount() {
        if (pageCount == null) return;
        boolean show = surfaces.size() > 0;
        pageCount.setVisibility(show ? VISIBLE : GONE);
        if (show) {
            pageCount.setText(String.format(Locale.ENGLISH, "%02d / %02d",
                    index + 1, surfaces.size()));
        }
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
                    dots.setSelected(index);
                    updatePageCount();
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
