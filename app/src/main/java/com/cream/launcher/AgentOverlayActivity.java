package com.cream.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.UUID;

/**
 * Floating agent conversation summoned from any app through the accessibility
 * bubble. It uses a translucent host window and renders the conversation inside
 * a rounded card with visible margins, so the app underneath stays visible
 * around it and closing returns straight to that app.
 *
 * <p>Every launch owns a fresh backend conversation displayed by the same
 * database-driven viewer used by the launcher page. An untouched conversation
 * is discarded on close.</p>
 */
public final class AgentOverlayActivity extends Activity {
    private static final String TAG = "CreamAgentOverlay";
    private static volatile boolean showing;

    static boolean isShowing() {
        return showing;
    }

    @Override
    protected void onResume() {
        super.onResume();
        showing = true;
    }

    @Override
    protected void onPause() {
        showing = false;
        super.onPause();
    }

    private String taskId = "";
    @Nullable
    private AgentRun run;
    @Nullable
    private AgentChatController controller;
    private FrameLayout stage;
    private FrameLayout card;
    private int statusBarInsetPx;

    /** Opens a fresh floating conversation over the current app. */
    static void open(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, AgentOverlayActivity.class);
            // Always replace any previous overlay conversation with a fresh one;
            // the overlay lives in its own task so this never touches the
            // launcher or the app underneath.
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            context.startActivity(intent);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to open agent overlay", error);
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setDecorFitsSystemWindows(false);
        try {
            window.setNavigationBarContrastEnforced(false);
        } catch (Throwable ignored) {
        }
        try {
            WindowInsetsController bars = window.getInsetsController();
            if (bars != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                bars.setSystemBarsAppearance(light, light);
            }
        } catch (Throwable ignored) {
        }

        setContentView(R.layout.agent_overlay_page);
        final View root = findViewById(R.id.agent_overlay_root);
        final View scrim = findViewById(R.id.agent_overlay_scrim);
        stage = findViewById(R.id.agent_overlay_stage);
        card = findViewById(R.id.agent_overlay_card);

        View pageRoot = getLayoutInflater().inflate(R.layout.agent_page, card, false);
        pageRoot.setBackgroundColor(Color.TRANSPARENT);
        card.addView(pageRoot);

        scrim.setOnClickListener(v -> finish());

        stage.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop,
                                          oldRight, oldBottom) -> updateCardBounds());
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            statusBarInsetPx = bars.top;
            if (stage != null) stage.setPadding(0, 0, 0, bars.bottom);
            updateCardBounds();
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();

        final AgentRuntime runtime = AgentRuntime.get(this);
        taskId = UUID.randomUUID().toString();
        run = runtime.getOrCreateRun(taskId, "");
        final AgentRun activeRun = run;

        final TextView headerTitle = pageRoot.findViewById(R.id.agent_header_title);
        headerTitle.setText("快捷对话");

        controller = new AgentChatController(this, pageRoot, runtime.host(), taskId, "",
                () -> {
                    // CLEAR: end this conversation and drop the run.
                    if (activeRun != null) activeRun.stopByUser("clear");
                    run = null;
                    runtime.removeRun(taskId);
                    finish();
                },
                this::finish,
                reply -> {
                },
                () -> {
                });
        controller.setOnWorkStateChanged(() -> {
            if (isFinishing() || isDestroyed()) return;
            boolean working = activeRun != null && activeRun.isWorking();
            if (working) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });

        View back = pageRoot.findViewById(R.id.agent_back);
        if (back != null) back.setOnClickListener(v -> finish());

        final EditText input = pageRoot.findViewById(R.id.agent_input);
        if (input != null) {
            input.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    if (activeRun == null || !activeRun.getTitle().isEmpty()) return;
                    String text = s == null ? "" : s.toString().replaceAll("\\s+", " ").trim();
                    if (text.isEmpty()) return;
                    if (text.length() > 80) text = text.substring(0, 80) + "…";
                    String labeled = HistoryLabels.self(text);
                    activeRun.ensureTitle(labeled);
                    headerTitle.setText(labeled);
                }
            });
            input.requestFocus();
            input.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                try {
                    InputMethodManager imm =
                            (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
                } catch (Throwable ignored) {
                }
            }, 220L);
        }

        controller.setVisible(true);
    }

    /** Sizes the floating card with clear margins around the app underneath. */
    private void updateCardBounds() {
        if (stage == null || card == null) return;
        int availW = stage.getWidth() - stage.getPaddingLeft() - stage.getPaddingRight();
        int availH = stage.getHeight() - stage.getPaddingTop() - stage.getPaddingBottom();
        if (availW <= 0 || availH <= 0) return;

        int side = dp(14);
        int bottom = dp(14);
        int top = Math.max(statusBarInsetPx + dp(18), Math.round(availH * 0.17f));
        if (availH - top - bottom < dp(240)) {
            top = Math.max(statusBarInsetPx + dp(8), Math.round(availH * 0.06f));
        }
        int width = Math.max(dp(240), availW - side * 2);
        int height = Math.max(1, availH - top - bottom);

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        if (lp.width == width && lp.height == height
                && lp.bottomMargin == bottom && lp.gravity == (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL)) {
            return;
        }
        lp.width = width;
        lp.height = height;
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.leftMargin = 0;
        lp.rightMargin = 0;
        lp.bottomMargin = bottom;
        card.setLayoutParams(lp);
    }

    @Override
    protected void onStop() {
        // Leaving an untouched conversation (e.g. pressing Home) discards the
        // empty run instead of leaving a blank entry in the chat list.
        if (!isFinishing() && run != null && !run.isWorking() && !run.hasMessages()) {
            finish();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (controller != null) controller.destroy();
        controller = null;
        if (run != null && !run.isWorking() && !run.hasMessages()) {
            AgentRuntime.get(this).removeRun(taskId);
        }
        run = null;
        AgentLauncherOverlay.onOwnUiHidden();
        LiveHudOverlay.onOwnActivityClosed();
        super.onDestroy();
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
