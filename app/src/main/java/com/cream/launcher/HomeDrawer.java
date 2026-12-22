package com.cream.launcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/**
 * The frosted bottom dock and its chat-list drawer. Closed, only the frosted
 * peek and the orange voice mic are visible. Swiping up (or tapping the peek)
 * drags the chat sheet up over the home screen; dragging down from the header
 * or the open peek, tapping the scrim or pressing back closes it. The sheet
 * backdrop is the blurred snapshot of the home agenda captured by
 * {@link AgendaHomeView}.
 */
final class HomeDrawer extends FrameLayout {

    interface Listener {
        void onChatClick(String taskId);

        void onOpened();

        void onClosed();

        /** Called once the open/close animation has fully settled. */
        void onSettled();

        void onProactiveClick();

        void onRagMemClick();

        void onSettingsClick();

        void onArchiveClick();
    }

    static final class ChatItem {
        final String taskId;
        final String title;
        final String preview;

        ChatItem(String taskId, String title, String preview) {
            this.taskId = taskId == null ? "" : taskId;
            this.title = title == null ? "" : title;
            this.preview = preview == null ? "" : preview;
        }
    }

    private static final int COLOR_INK = 0xFF1C1816;
    private static final int COLOR_INK_SOFT = 0xFF6E6458;
    private static final int COLOR_MUTED = 0xFF8A7E70;
    private static final int COLOR_WARM = 0xFFF3E2CC;
    private static final int COLOR_TINT = 0x80FFFDF8;
    private static final int COLOR_MIC = 0xFFD95F3D;
    private static final int COLOR_WHITE = 0xFFFFFFFF;
    /** Visible height of the closed peek, excluding the system bottom inset. */
    private static final int PEEK_HEIGHT_DP = 88;

    private final View sheetShadow;
    private final int shadowExtentPx;
    private final View scrim;
    private final SheetLayout sheet;
    private final DrawerBlurView sheetBlur;
    private final LinearLayout content;
    private final RecyclerView list;
    private final TextView emptyView;
    private final TextView countBadge;
    private final FrameLayout micButton;
    private final ImageView micIcon;
    private final LoadingDotsView micDots;
    private final ChatAdapter adapter = new ChatAdapter();
    private final List<ChatItem> chats = new ArrayList<>();
    private final int touchSlop;
    private final int openAutoDistancePx;
    private final int closeAutoDistancePx;
    private final int rowBackgroundRes;

    @Nullable
    private Listener listener;
    @Nullable
    private ValueAnimator animator;
    @Nullable
    private VelocityTracker velocityTracker;
    @Nullable
    private Bitmap backdrop;

    private int bottomInsetPx;
    private int screenWidth;
    private int screenHeight;
    private int sheetHeightPx;
    private int peekHeightPx;
    private int travelPx;
    private float progress;
    private boolean open;
    private boolean dragging;
    private boolean moved;
    private boolean capturingTouch;
    private float downRawX;
    private float downRawY;
    private boolean downDragCandidate;
    private float startProgress;
    private float lastRawY;

    public HomeDrawer(Context context) {
        this(context, null);
    }

    public HomeDrawer(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public HomeDrawer(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        openAutoDistancePx = dp(48);
        closeAutoDistancePx = dp(48);
        screenWidth = getResources().getDisplayMetrics().widthPixels;
        screenHeight = getResources().getDisplayMetrics().heightPixels;
        bottomInsetPx = dp(12);
        peekHeightPx = dp(PEEK_HEIGHT_DP) + bottomInsetPx;
        sheetHeightPx = Math.max(peekHeightPx + dp(160), Math.round(screenHeight * 0.82f));
        travelPx = Math.max(dp(80), sheetHeightPx - peekHeightPx);

        TypedValue backgroundValue = new TypedValue();
        getContext().getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, backgroundValue, true);
        rowBackgroundRes = backgroundValue.resourceId;

        scrim = new View(context);
        scrim.setBackgroundColor(0x6B18110C);
        scrim.setAlpha(0f);
        scrim.setClickable(false);
        scrim.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setOnClickListener(v -> close());
        addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        shadowExtentPx = dp(36);
        sheetShadow = new SheetShadowView(context, shadowExtentPx, dp(30), dp(12), 0x998E8E8E);
        addView(sheetShadow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sheetHeightPx + shadowExtentPx, Gravity.BOTTOM));

        sheet = new SheetLayout(context);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setShape(GradientDrawable.RECTANGLE);
        sheetBg.setColor(0xFFFFFBF6);
        float sheetRadius = dp(30);
        sheetBg.setCornerRadii(new float[]{
                sheetRadius, sheetRadius, sheetRadius, sheetRadius, 0f, 0f, 0f, 0f});
        sheet.setBackground(sheetBg);
        sheet.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int width = view.getWidth();
                int height = view.getHeight();
                if (width <= 0 || height <= 0) {
                    outline.setEmpty();
                    return;
                }
                float radius = Math.min(dp(30), Math.min(width, height) / 2f);
                Path path = new Path();
                path.addRoundRect(0f, 0f, width, height,
                        new float[]{radius, radius, radius, radius, 0f, 0f, 0f, 0f},
                        Path.Direction.CW);
                outline.setPath(path);
            }
        });
        sheet.setClipToOutline(true);
        sheet.setElevation(dp(20));
        sheet.setOutlineAmbientShadowColor(0x00000000);
        sheet.setOutlineSpotShadowColor(0x00000000);
        addView(sheet, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sheetHeightPx, Gravity.BOTTOM));

        sheetBlur = new DrawerBlurView(context);
        sheetBlur.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheet.addView(sheetBlur, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View tint = new View(context);
        tint.setBackgroundColor(COLOR_TINT);
        tint.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheet.addView(tint, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(10), dp(12), dp(10), 0);
        sheet.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View handle = new View(context);
        handle.setBackground(rounded(0x331C1816, 2));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(64), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(8);
        content.addView(handle, handleLp);

        LinearLayout head = new LinearLayout(context);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));

        TextView title = new TextView(context);
        title.setText("聊天列表");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        title.setTypeface(Fonts.bold());
        title.setLetterSpacing(-0.01f);
        title.setTextColor(COLOR_INK);
        title.setIncludeFontPadding(false);
        head.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        countBadge = new TextView(context);
        countBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        countBadge.setTypeface(Fonts.bold());
        countBadge.setTextColor(0xFF3C2E20);
        countBadge.setBackground(rounded(COLOR_WARM, 9));
        countBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        countBadge.setIncludeFontPadding(false);
        countBadge.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countLp.leftMargin = dp(8);
        head.addView(countBadge, countLp);

        View headerSpacer = new View(context);
        head.addView(headerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        LinearLayout headerActions = new LinearLayout(context);
        headerActions.setOrientation(LinearLayout.HORIZONTAL);
        headerActions.setGravity(Gravity.CENTER_VERTICAL);
        addHeaderAction(headerActions, R.drawable.ic_report_proactive, "proactive",
                () -> {
                    if (listener != null) listener.onProactiveClick();
                });
        addHeaderAction(headerActions, R.drawable.ic_report_ragmem, "ragmem",
                () -> {
                    if (listener != null) listener.onRagMemClick();
                });
        addHeaderAction(headerActions, R.drawable.ic_report_settings, "settings",
                () -> {
                    if (listener != null) listener.onSettingsClick();
                });
        addHeaderAction(headerActions, R.drawable.ic_report_archive, "archive",
                () -> {
                    if (listener != null) listener.onArchiveClick();
                });
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        actionsLp.leftMargin = dp(4);
        actionsLp.rightMargin = -dp(5);
        head.addView(headerActions, actionsLp);

        list = new RecyclerView(context);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(adapter);
        list.setItemAnimator(null);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setClipToPadding(false);
        list.setPadding(0, dp(8), 0, dp(34) + bottomInsetPx);
        content.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        emptyView = new TextView(context);
        emptyView.setText("暂无聊天记录");
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        emptyView.setTextColor(COLOR_MUTED);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(0, dp(28), 0, dp(28));
        emptyView.setVisibility(View.GONE);
        content.addView(emptyView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        micButton = new FrameLayout(context);
        GradientDrawable micBg = new GradientDrawable();
        micBg.setShape(GradientDrawable.OVAL);
        micBg.setColor(COLOR_MIC);
        micButton.setBackground(micBg);
        // Keep the mic above the elevated drawer, but give it an empty outline
        // so the elevation does not cast a drop shadow.
        micButton.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setEmpty();
            }
        });
        micButton.setElevation(dp(24));
        micButton.setClickable(true);
        micButton.setFocusable(true);
        micButton.setContentDescription("语音输入");
        micIcon = new ImageView(context);
        micIcon.setImageResource(R.drawable.ic_mic);
        micIcon.setImageTintList(ColorStateList.valueOf(COLOR_WHITE));
        int pad = dp(25);
        micIcon.setPadding(pad, pad, pad, pad);
        micIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        micButton.addView(micIcon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        micDots = new LoadingDotsView(context);
        micDots.setDotColor(COLOR_WHITE);
        micDots.setVisibility(View.GONE);
        micButton.addView(micDots, new FrameLayout.LayoutParams(dp(44), dp(18), Gravity.CENTER));
        FrameLayout.LayoutParams micLp = new FrameLayout.LayoutParams(
                dp(78), dp(78), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        micLp.bottomMargin = Math.max(0, peekHeightPx - dp(53));
        addView(micButton, micLp);

        applyMetrics();
        applyChatList();
    }

    void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    void setBackdrop(@Nullable Bitmap bitmap) {
        backdrop = bitmap;
        sheetBlur.setWindow(bitmap, sheetTopOnScreen(), screenHeight);
    }

    View getMicButton() {
        return micButton;
    }

    boolean isMicInteractive() {
        return !dragging && progress < 0.55f;
    }

    boolean canStartMicDrag() {
        return !open && !dragging && progress < 0.05f;
    }

    /** Takes over a vertical swipe that started on the mic button. */
    void startDragFrom(float rawX, float rawY) {
        cancelAnimator();
        dragging = true;
        moved = true;
        downRawX = rawX;
        downRawY = rawY;
        lastRawY = rawY;
        startProgress = progress;
        recycleVelocityTracker();
        velocityTracker = VelocityTracker.obtain();
    }

    void drag(MotionEvent event) {
        updateDrag(event);
    }

    void endDragFromMic(MotionEvent event) {
        endDrag(event);
    }

    boolean isOpenOrDragging() {
        return open || dragging || progress > 0.01f;
    }

    void applySystemInsets(int bottomInset) {
        int newBottom = Math.max(dp(12), bottomInset);
        if (newBottom == bottomInsetPx) return;
        bottomInsetPx = newBottom;
        peekHeightPx = dp(PEEK_HEIGHT_DP) + bottomInsetPx;
        applyMetrics();
    }

    void setMicState(int state) {
        if (state == VoiceInput.STATE_TRANSCRIBING) {
            micIcon.setVisibility(View.GONE);
            micDots.setVisibility(View.VISIBLE);
            micDots.start();
            return;
        }
        micDots.stop();
        micDots.setVisibility(View.GONE);
        micIcon.setVisibility(View.VISIBLE);
        float scale = state == VoiceInput.STATE_RECORDING ? 1.08f : 1f;
        micIcon.setScaleX(scale);
        micIcon.setScaleY(scale);
    }

    void setChats(@Nullable List<ChatItem> items) {
        chats.clear();
        if (items != null) {
            for (ChatItem item : items) {
                if (item != null) chats.add(item);
            }
        }
        applyChatList();
    }

    private void applyChatList() {
        countBadge.setText(String.valueOf(chats.size()));
        adapter.notifyDataSetChanged();
        boolean empty = chats.isEmpty();
        list.setVisibility(empty ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    void close() {
        if (!isOpenOrDragging() && animator == null) return;
        settle(false);
    }

    void closeImmediately() {
        boolean changed = open || progress > 0.01f;
        cancelAnimator();
        dragging = false;
        moved = false;
        capturingTouch = false;
        downDragCandidate = false;
        recycleVelocityTracker();
        progress = 0f;
        open = false;
        applyVisuals();
        if (changed && listener != null) listener.onClosed();
        if (listener != null) listener.onSettled();
    }

    private void settle(boolean toOpen) {
        boolean changed = open != toOpen;
        open = toOpen;
        dragging = false;
        animateTo(toOpen ? 1f : 0f);
        if (changed && listener != null) {
            if (toOpen) listener.onOpened();
            else listener.onClosed();
        }
    }

    private void animateTo(float target) {
        cancelAnimator();
        final float from = progress;
        if (Math.abs(target - from) < 0.001f) {
            progress = target;
            applyVisuals();
            if (listener != null) listener.onSettled();
            return;
        }
        ValueAnimator animation = ValueAnimator.ofFloat(from, target);
        animation.setDuration((long) (190 + 130 * Math.abs(target - from)));
        animation.setInterpolator(new DecelerateInterpolator(1.6f));
        animation.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            applyVisuals();
        });
        animation.addListener(new AnimatorListenerAdapter() {
            private boolean canceled;

            @Override
            public void onAnimationCancel(Animator animation) {
                canceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (animator == animation) animator = null;
                if (canceled) return;
                progress = target;
                applyVisuals();
                if (listener != null) listener.onSettled();
            }
        });
        animator = animation;
        animation.start();
    }

    private void cancelAnimator() {
        if (animator != null) {
            ValueAnimator running = animator;
            animator = null;
            running.cancel();
        }
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    private float sheetTopOnScreen() {
        return screenHeight - sheetHeightPx + (1f - progress) * travelPx;
    }

    private void applyMetrics() {
        // Always trust the actual laid-out size once attached; cached display
        // metrics can be stale after an orientation / window-size change.
        if (getWidth() > 0) screenWidth = getWidth();
        if (getHeight() > 0) screenHeight = getHeight();
        sheetHeightPx = Math.max(peekHeightPx + dp(160), Math.round(screenHeight * 0.82f));
        travelPx = Math.max(dp(80), sheetHeightPx - peekHeightPx);
        ViewGroup.LayoutParams sheetLp = sheet.getLayoutParams();
        if (sheetLp.height != sheetHeightPx) {
            sheetLp.height = sheetHeightPx;
            sheet.setLayoutParams(sheetLp);
        }
        ViewGroup.LayoutParams shadowLp = sheetShadow.getLayoutParams();
        int shadowHeight = sheetHeightPx + shadowExtentPx;
        if (shadowLp.height != shadowHeight) {
            shadowLp.height = shadowHeight;
            sheetShadow.setLayoutParams(shadowLp);
        }
        FrameLayout.LayoutParams micLp = (FrameLayout.LayoutParams) micButton.getLayoutParams();
        int micBottom = Math.max(0, peekHeightPx - dp(53));
        if (micLp.bottomMargin != micBottom) {
            micLp.bottomMargin = micBottom;
            micButton.setLayoutParams(micLp);
        }
        int listBottom = dp(34) + bottomInsetPx;
        if (list.getPaddingBottom() != listBottom) {
            list.setPadding(0, dp(8), 0, listBottom);
        }
        applyVisuals();
    }

    private void applyVisuals() {
        float p = Math.max(0f, Math.min(1f, progress));
        float eased = p * p * (3f - 2f * p);
        scrim.setAlpha(eased);
        boolean scrimActive = p > 0.005f;
        if (scrim.isClickable() != scrimActive) scrim.setClickable(scrimActive);

        float translation = (1f - p) * travelPx;
        sheet.setTranslationY(translation);
        sheetShadow.setTranslationY(translation);
        float sheetTop = sheetTopOnScreen();
        sheetBlur.setWindow(backdrop, sheetTop, screenHeight);

        // The drawer header (title, count and the four shortcut icons) stays
        // visible on the closed peek like the prototype; only the chat list
        // fades in as the sheet rises.
        float contentAlpha = Math.max(0f, Math.min(1f, (p - 0.16f) / 0.52f));
        content.setAlpha(1f);
        list.setAlpha(contentAlpha);
        emptyView.setAlpha(contentAlpha);
        int contentAccessibility = p > 0.5f
                ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS;
        if (content.getImportantForAccessibility() != contentAccessibility) {
            content.setImportantForAccessibility(contentAccessibility);
        }

        micButton.setTranslationY(-travelPx * p);
        float micScale = 1f - 0.28f * p;
        micButton.setScaleX(micScale);
        micButton.setScaleY(micScale);
        micButton.setAlpha(Math.max(0f, Math.min(1f, 1f - p * 1.65f)));
        int micVisibility = p > 0.62f ? View.INVISIBLE : View.VISIBLE;
        if (micButton.getVisibility() != micVisibility) micButton.setVisibility(micVisibility);
    }

    // ------------------------------------------------------------------
    // Drag handling (peek / handle / header; the list scrolls when open)
    // ------------------------------------------------------------------

    private boolean canStartDrawerDrag(MotionEvent ev) {
        // The header strip (handle / title / actions) always starts a drawer
        // drag; over the chat list wait until it has scrolled back to the top.
        float yInSheet = ev.getY();
        if (yInSheet >= 0f && yInSheet <= dp(112)) return true;
        return list.getVisibility() != View.VISIBLE || !list.canScrollVertically(-1);
    }

    private void beginDrag(MotionEvent event) {
        cancelAnimator();
        dragging = true;
        moved = false;
        downRawX = event.getRawX();
        downRawY = event.getRawY();
        lastRawY = downRawY;
        startProgress = progress;
        recycleVelocityTracker();
        velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(event);
    }

    private void updateDrag(MotionEvent event) {
        if (!dragging) return;
        float rawY = event.getRawY();
        float dy = rawY - downRawY;
        if (Math.abs(dy) > touchSlop || Math.abs(event.getRawX() - downRawX) > touchSlop) {
            moved = true;
        }
        float next = Math.max(0f, Math.min(1f, startProgress - dy / Math.max(1f, travelPx)));
        if (next != progress) {
            progress = next;
            applyVisuals();
        }
        lastRawY = rawY;
        if (velocityTracker != null) velocityTracker.addMovement(event);
        if (dy <= -openAutoDistancePx) {
            // Lifting the sheet by a comfortable distance is enough: let it
            // spring open on its own instead of requiring a full-height swipe.
            downDragCandidate = false;
            settle(true);
        } else if (dy >= closeAutoDistancePx && progress < startProgress) {
            // Pulling down anywhere on the sheet by a comfortable distance
            // closes the drawer right away.
            downDragCandidate = false;
            settle(false);
        }
    }

    private void endDrag(@Nullable MotionEvent event) {
        capturingTouch = false;
        downDragCandidate = false;
        if (!dragging) {
            recycleVelocityTracker();
            return;
        }
        if (event != null && velocityTracker != null) velocityTracker.addMovement(event);
        float rawY = event != null ? event.getRawY() : lastRawY;
        float dy = rawY - downRawY;
        float velocityY = 0f;
        if (velocityTracker != null) {
            velocityTracker.computeCurrentVelocity(1000);
            velocityY = velocityTracker.getYVelocity();
        }
        boolean wasMoved = moved;
        float start = startProgress;
        float current = progress;
        boolean canceled = event != null && event.getActionMasked() == MotionEvent.ACTION_CANCEL;
        dragging = false;
        moved = false;
        recycleVelocityTracker();

        boolean shouldOpen;
        if (canceled) {
            shouldOpen = current > 0.5f;
        } else if (!wasMoved && start < 0.5f) {
            // A tap on the closed peek opens the drawer.
            shouldOpen = true;
        } else if (dy < -dp(24) && velocityY < -350f) {
            shouldOpen = true;
        } else if (dy > dp(24) && velocityY > 350f) {
            shouldOpen = false;
        } else {
            shouldOpen = current > 0.5f;
        }
        settle(shouldOpen);
    }

    /** Recomputes drawer geometry after a configuration / size change. */
    void refreshScreenMetrics() {
        if (getWidth() > 0) screenWidth = getWidth();
        if (getHeight() > 0) screenHeight = getHeight();
        applyMetrics();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        post(this::refreshScreenMetrics);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && (w != screenWidth || h != screenHeight)) {
            screenWidth = w;
            screenHeight = h;
            applyMetrics();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimator();
        recycleVelocityTracker();
        super.onDetachedFromWindow();
    }

    private final class SheetLayout extends FrameLayout {
        SheetLayout(Context context) {
            super(context);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downDragCandidate = false;
                capturingTouch = progress < 0.85f;
                if (capturingTouch) return true;
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                // While open, a downward drag from the header or anywhere on
                // the sheet (once the chat list is at its top) pulls it closed.
                downDragCandidate = true;
                return false;
            }
            if (downDragCandidate && action == MotionEvent.ACTION_MOVE) {
                float dy = ev.getRawY() - downRawY;
                float dx = ev.getRawX() - downRawX;
                if (dy > touchSlop && dy > Math.abs(dx) * 1.2f && canStartDrawerDrag(ev)) {
                    downDragCandidate = false;
                    capturingTouch = true;
                    // Anchor at the point of capture so the sheet follows the
                    // finger without jumping after the list scrolled to top.
                    startDragFrom(ev.getRawX(), ev.getRawY());
                    updateDrag(ev);
                    return true;
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                downDragCandidate = false;
            }
            if (capturingTouch
                    && (action == MotionEvent.ACTION_MOVE
                    || action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_CANCEL)) {
                return true;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (!dragging) beginDrag(event);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    updateDrag(event);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    endDrag(event);
                    return true;
                default:
                    return true;
            }
        }
    }

    // ------------------------------------------------------------------
    // Header actions and chat rows
    // ------------------------------------------------------------------

    private void addHeaderAction(LinearLayout parent, int iconRes, String label,
                                 Runnable action) {
        ImageView button = new ImageView(getContext());
        button.setImageResource(iconRes);
        button.setImageTintList(ColorStateList.valueOf(COLOR_INK));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(dp(5), dp(5), dp(5), dp(5));
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setBackground(null);
        button.setClickable(true);
        button.setFocusable(true);
        PressMotion.attach(button, 0.88f, 0.55f);
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(34));
        int count = parent.getChildCount();
        if (count > 0) lp.leftMargin = dp(2);
        parent.addView(button, lp);
    }

    private static final class RowTouchGuard implements View.OnTouchListener {
        private final int slop;
        private float downX;
        private float downY;
        boolean moved;

        RowTouchGuard(int slop) {
            this.slop = slop;
        }

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = event.getX();
                downY = event.getY();
                moved = false;
            } else if (action == MotionEvent.ACTION_MOVE && !moved) {
                if (Math.abs(event.getX() - downX) > slop
                        || Math.abs(event.getY() - downY) > slop) {
                    moved = true;
                }
            }
            return false;
        }
    }

    private static final class ChatHolder extends RecyclerView.ViewHolder {
        final LinearLayout wrapper;
        final RowTouchGuard touchGuard;
        final TextView titleView;
        final TextView previewView;

        ChatHolder(LinearLayout wrapper, RowTouchGuard touchGuard, TextView titleView,
                   TextView previewView) {
            super(wrapper);
            this.wrapper = wrapper;
            this.touchGuard = touchGuard;
            this.titleView = titleView;
            this.previewView = previewView;
        }
    }

    private final class ChatAdapter extends RecyclerView.Adapter<ChatHolder> {

        @NonNull
        @Override
        public ChatHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = getContext();
            LinearLayout wrapper = new LinearLayout(context);
            wrapper.setOrientation(LinearLayout.VERTICAL);
            wrapper.setPadding(0, dp(15), 0, dp(15));
            wrapper.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (rowBackgroundRes != 0) wrapper.setBackgroundResource(rowBackgroundRes);
            RowTouchGuard touchGuard = new RowTouchGuard(touchSlop);
            wrapper.setOnTouchListener(touchGuard);

            TextView titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
            titleView.setTypeface(Fonts.bold());
            titleView.setLetterSpacing(-0.02f);
            titleView.setTextColor(COLOR_INK);
            titleView.setIncludeFontPadding(false);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            wrapper.addView(titleView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView previewView = new TextView(context);
            previewView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            previewView.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            previewView.setTextColor(COLOR_INK_SOFT);
            previewView.setIncludeFontPadding(false);
            previewView.setLineSpacing(dp(1), 1.25f);
            previewView.setMaxLines(2);
            previewView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            previewLp.topMargin = dp(5);
            wrapper.addView(previewView, previewLp);

            return new ChatHolder(wrapper, touchGuard, titleView, previewView);
        }

        @Override
        public void onBindViewHolder(@NonNull ChatHolder holder, int position) {
            ChatItem item = chats.get(position);
            holder.titleView.setText(item.title);
            if (item.preview.isEmpty()) {
                holder.previewView.setVisibility(View.GONE);
            } else {
                holder.previewView.setVisibility(View.VISIBLE);
                holder.previewView.setText(item.preview);
            }
            holder.wrapper.setContentDescription(item.title);
            holder.wrapper.setOnClickListener(v -> {
                if (holder.touchGuard.moved) return;
                int adapterPosition = holder.getBindingAdapterPosition();
                if (adapterPosition == RecyclerView.NO_POSITION
                        || adapterPosition >= chats.size()) {
                    return;
                }
                if (listener != null) listener.onChatClick(chats.get(adapterPosition).taskId);
            });
        }

        @Override
        public int getItemCount() {
            return chats.size();
        }
    }

    /**
     * Soft light-gray shadow that follows the sheet's rounded top corners. The
     * shape matches the sheet outline and is blurred so the shadow wraps around
     * the corner curves instead of forming a straight full-width band.
     */
    private static final class SheetShadowView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final float[] radii = new float[8];
        private final float topPadPx;
        private final float cornerRadiusPx;

        SheetShadowView(Context context, float topPadPx, float cornerRadiusPx,
                        float blurRadiusPx, int color) {
            super(context);
            this.topPadPx = topPadPx;
            this.cornerRadiusPx = cornerRadiusPx;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setRenderEffect(RenderEffect.createBlurEffect(
                    blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int width = getWidth();
            int height = getHeight();
            float sheetHeight = height - topPadPx;
            if (width <= 0 || sheetHeight <= 0f) return;
            float r = Math.min(cornerRadiusPx, Math.min(width, sheetHeight) / 2f);
            radii[0] = r;
            radii[1] = r;
            radii[2] = r;
            radii[3] = r;
            radii[4] = 0f;
            radii[5] = 0f;
            radii[6] = 0f;
            radii[7] = 0f;
            shape.reset();
            shape.addRoundRect(0f, topPadPx, width, height, radii, Path.Direction.CW);
            canvas.drawPath(shape, paint);
        }
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        return bg;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
