package com.cream.launcher;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;

import java.util.Collections;

/**
 * Floating Skydive-style HUD for live sessions, hosted by the accessibility
 * service so it can sit above any third-party app. While collapsed it is a
 * draggable pill with a persistent STOP; tapping it opens the companion panel
 * with live subtitles, mode chips, mic control, text input, approvals and the
 * real-time model state. It hides on PRISM DIVE's own UI, the lock screen and
 * system overlays, and restores itself when the user returns to an app.
 */
final class LiveHudOverlay {
    private static final String TAG = "PrismLiveHud";
    private static final int CAPSULE_HEIGHT_DP = 64;
    private static final int CAPSULE_ESTIMATE_WIDTH_DP = 292;
    private static final int PANEL_MARGIN_DP = 6;
    private static final int PANEL_TOP_GAP_DP = 6;
    private static final long REFRESH_COALESCE_MS = 70L;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static boolean refreshPending;

    private static CreamAccessibilityService service;
    private static WindowManager wm;
    private static int touchSlop;
    private static int screenW;
    private static int screenH;
    private static boolean attached;
    private static boolean receiverRegistered;
    private static boolean overlayVisible;
    private static boolean panelExpanded;
    private static boolean lockedHidden;
    private static String lastForeignPackage = "";
    private static boolean ownUiNotified;

    private static View capsule;
    private static WindowManager.LayoutParams capsuleLp;
    private static boolean capsuleAdded;
    private static View panel;
    private static WindowManager.LayoutParams panelLp;
    private static boolean panelAdded;

    // Capsule drag state
    private static float downRawX;
    private static float downRawY;
    private static int startX;
    private static int startY;
    private static boolean dragging;
    private static int screenTouchSlop;

    private static final Runnable ownRecheckRunnable = () -> refreshFromActiveWindow();

    private static final Runnable coalescedRefreshRunnable = () -> {
        refreshPending = false;
        if (!attached || !LiveAgentSession.isSessionActive()) return;
        refreshState();
    };

    private static final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                hideForLock();
                LiveAgentSession.onScreenInteractive(false);
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                main.postDelayed(() -> {
                    lockedHidden = false;
                    LiveAgentSession.onScreenInteractive(true);
                    refresh();
                }, 350L);
            }
        }
    };

    private LiveHudOverlay() {
    }

    static void attach(CreamAccessibilityService svc) {
        service = svc;
        wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        screenTouchSlop = ViewConfiguration.get(svc).getScaledTouchSlop();
        screenW = svc.getResources().getDisplayMetrics().widthPixels;
        screenH = svc.getResources().getDisplayMetrics().heightPixels;
        Fonts.init(svc);
        attached = true;
        if (!receiverRegistered) {
            try {
                IntentFilter filter = new IntentFilter();
                filter.addAction(Intent.ACTION_SCREEN_OFF);
                filter.addAction(Intent.ACTION_USER_PRESENT);
                svc.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                receiverRegistered = true;
            } catch (Exception error) {
                Log.w(TAG, "Unable to register HUD screen receiver", error);
            }
        }
        if (LiveAgentSession.isSessionActive()) {
            main.postDelayed(LiveHudOverlay::onSessionStarted, 120L);
        }
    }

    static void detach() {
        if (service != null && receiverRegistered) {
            try {
                service.unregisterReceiver(screenReceiver);
            } catch (Exception ignored) {
            }
        }
        receiverRegistered = false;
        attached = false;
        main.removeCallbacks(ownRecheckRunnable);
        main.removeCallbacks(coalescedRefreshRunnable);
        refreshPending = false;
        main.post(() -> {
            removeAllWindows();
            LiveThoughtOverlay.setVisible(false);
            overlayVisible = false;
            panelExpanded = false;
            service = null;
            wm = null;
            lastForeignPackage = "";
            ownUiNotified = false;
        });
    }

    static boolean isPanelExpanded() {
        return panelExpanded && panelAdded;
    }

    /** If the panel is open when a non-proactive turn is about to start, collapse it. */
    static void collapsePanelForTurn() {
        if (!panelExpanded || !panelAdded) return;
        collapseToCapsule();
    }

    /** Keeps capsule/panel geometry in sync after rotation or window-metric changes. */
    static void onConfigurationChanged() {
        main.post(() -> {
            if (service == null || wm == null) return;
            refreshMetrics();
            if (capsuleAdded && capsule != null && capsuleLp != null) {
                clampCapsulePosition(false);
                try {
                    wm.updateViewLayout(capsule, capsuleLp);
                } catch (Exception ignored) {
                }
            }
            if (panelAdded && panel != null && panelLp != null) {
                panelLp.width = panelWidthPx();
                panelLp.y = panelTopPx();
                try {
                    wm.updateViewLayout(panel, panelLp);
                } catch (Exception ignored) {
                }
                panel.post(LiveHudOverlay::applyPanelHeightCap);
            }
            refreshState();
        });
    }

    /**
     * Makes the HUD windows temporarily touch-through while the agent injects a
     * gesture, so a tap on screen coordinates underneath the HUD reaches the app
     * instead of hitting our capsule/panel. Called from the action worker and
     * applied synchronously on the main thread (bounded wait).
     */
    static void setGesturePassThrough(boolean passThrough) {
        if (service == null || wm == null) return;
        Runnable apply = () -> applyGesturePassThrough(passThrough);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply.run();
            return;
        }
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        main.post(() -> {
            try {
                apply.run();
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(450L, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void applyGesturePassThrough(boolean passThrough) {
        if (service == null || wm == null) return;
        int flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (capsuleLp != null && capsule != null && capsuleAdded) {
            if (passThrough) capsuleLp.flags |= flag;
            else capsuleLp.flags &= ~flag;
            try {
                wm.updateViewLayout(capsule, capsuleLp);
            } catch (Exception ignored) {
            }
        }
        if (panelLp != null && panel != null && panelAdded) {
            if (passThrough) panelLp.flags |= flag;
            else panelLp.flags &= ~flag;
            try {
                wm.updateViewLayout(panel, panelLp);
            } catch (Exception ignored) {
            }
        }
    }

    /** Tapping the ongoing notification opens the HUD panel without leaving the current app. */
    static void expandFromNotification() {
        main.post(() -> {
            if (service == null || !attached || !LiveAgentSession.isSessionActive()) return;
            if (isLocked(service) || isOwnRealUiForeground()) return;
            refreshMetrics();
            lockedHidden = false;
            overlayVisible = true;
            notifyOwnUi(false);
            LiveAnnotationOverlay.setVisible(true);
            LiveThoughtOverlay.setVisible(true);
            panelExpanded = true;
            showPanel();
            LiveAgentSession.onHudPanelChanged(true);
        });
    }

    static void onForegroundPackage(String packageName) {
        if (packageName == null) return;
        String pkg = packageName.trim();
        if (pkg.isEmpty()) return;
        if (Looper.myLooper() == Looper.getMainLooper()) handleForeground(pkg);
        else main.post(() -> handleForeground(pkg));
    }

    private static boolean isOwnRealUiForeground() {
        return MainActivity.isShowing() || AgentOverlayActivity.isShowing()
                || LiveStartActivity.isShowing() || ProviderSettingsActivity.isShowing();
    }

    private static void refreshMetrics() {
        if (service == null) return;
        screenW = service.getResources().getDisplayMetrics().widthPixels;
        screenH = service.getResources().getDisplayMetrics().heightPixels;
    }

    private static void handleForeground(String pkg) {
        if (service == null || wm == null) return;
        refreshMetrics();
        if (pkg.equals(service.getPackageName())) {
            // Our own overlay windows (including the focusable expanded panel) also
            // emit package events. Only a real resumed PRISM DIVE activity means
            // the user actually left the underlying app.
            if (isOwnRealUiForeground()) {
                onOwnUiForeground();
            } else if (LiveAgentSession.isSessionActive()) {
                main.removeCallbacks(ownRecheckRunnable);
                main.postDelayed(ownRecheckRunnable, 280L);
            }
            return;
        }
        if ("com.android.systemui".equals(pkg) || "android".equals(pkg)) {
            // Transient system windows (status bar, volume, consent dialog) do not
            // detach the HUD from the app underneath.
            return;
        }
        lastForeignPackage = pkg;
        if (!LiveAgentSession.isSessionActive()) return;
        if (isLocked(service)) {
            hideForLock();
            return;
        }
        if (!attached) return;
        lockedHidden = false;
        overlayVisible = true;
        notifyOwnUi(false);
        showCurrentOverlay();
    }

    private static void onOwnUiForeground() {
        if (!LiveAgentSession.isSessionActive()) return;
        hideAllOverlays();
        notifyOwnUi(true);
    }

    private static void refreshFromActiveWindow() {
        if (service == null || wm == null) return;
        refreshMetrics();
        if (!LiveAgentSession.isSessionActive()) {
            removeAllWindows();
            return;
        }
        if (isLocked(service)) {
            hideForLock();
            return;
        }
        if (isOwnRealUiForeground()) {
            onOwnUiForeground();
            return;
        }
        String active = activeRootPackage();
        if (active.equals(service.getPackageName())) {
            // A focusable HUD panel can become the accessibility active window while
            // the app underneath is still what the user is looking at. Keep the HUD.
            if (overlayVisible) return;
            active = lastForeignPackage;
        }
        if (active.isEmpty() || "com.android.systemui".equals(active) || "android".equals(active)) {
            active = lastForeignPackage;
        }
        if (active == null || active.isEmpty() || active.equals(service.getPackageName())) return;
        lastForeignPackage = active;
        if (!attached) return;
        lockedHidden = false;
        overlayVisible = true;
        notifyOwnUi(false);
        showCurrentOverlay();
    }

    private static void refresh() {
        refreshFromActiveWindow();
    }

    private static void notifyOwnUi(boolean ownUi) {
        if (ownUiNotified == ownUi) return;
        ownUiNotified = ownUi;
        try {
            LiveAgentSession.setOwnUiForeground(ownUi);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ session callbacks

    /** Called when one of PRISM DIVE's own activities closes; restores the HUD over the app. */
    static void onOwnActivityClosed() {
        main.postDelayed(() -> {
            if (service == null || !attached || !LiveAgentSession.isSessionActive()) return;
            if (isLocked(service) || isOwnRealUiForeground()) return;
            lockedHidden = false;
            overlayVisible = true;
            notifyOwnUi(false);
            LiveAnnotationOverlay.setVisible(true);
            LiveThoughtOverlay.setVisible(true);
            showCurrentOverlay();
        }, 220L);
    }

    static void onSessionStarted() {
        main.post(() -> {
            if (service == null || !LiveAgentSession.isSessionActive()) return;
            if (overlayVisible && capsuleAdded && !panelExpanded) {
                refreshState();
                return;
            }
            if (overlayVisible && panelAdded && panelExpanded) {
                refreshState();
                return;
            }
            panelExpanded = false;
            removePanelWindow();
            removeCapsuleWindow();
            overlayVisible = false;
            lockedHidden = isLocked(service);
            if (lockedHidden) {
                LiveAnnotationOverlay.setVisible(false);
                LiveThoughtOverlay.setVisible(false);
                return;
            }
            // The invisible launch activity just closed; prefer the remembered app if the
            // active window is still settling on our own package.
            String active = activeRootPackage();
            if (!active.isEmpty() && !active.equals(service.getPackageName())
                    && !"com.android.systemui".equals(active) && !"android".equals(active)) {
                lastForeignPackage = active;
            }
            ownUiNotified = false;
            overlayVisible = true;
            notifyOwnUi(false);
            LiveAnnotationOverlay.setVisible(true);
            LiveThoughtOverlay.setVisible(true);
            showCurrentOverlay();
            // Re-check after the transition settles.
            main.removeCallbacks(ownRecheckRunnable);
            main.postDelayed(ownRecheckRunnable, 520L);
        });
    }

    static void onSessionEnded() {
        main.post(() -> {
            main.removeCallbacks(coalescedRefreshRunnable);
            refreshPending = false;
            panelExpanded = false;
            hideAllOverlays();
            LiveAnnotationOverlay.clear();
            LiveAnnotationOverlay.setVisible(false);
            LiveThoughtOverlay.clear();
            LiveThoughtOverlay.setVisible(false);
            ownUiNotified = false;
            AgentLauncherOverlay.onOwnUiHidden();
        });
    }

    static void notifySessionChanged() {
        main.post(() -> {
            if (!attached || !LiveAgentSession.isSessionActive()) return;
            LiveAgentSession session = LiveAgentSession.current();
            if (session == null) return;
            if (session.isApprovalPending() && overlayVisible && !panelExpanded && !lockedHidden) {
                expandPanel();
            }
            if (!refreshPending) {
                refreshPending = true;
                main.postDelayed(coalescedRefreshRunnable, REFRESH_COALESCE_MS);
            }
        });
    }

    private static void hideForLock() {
        lockedHidden = true;
        hideAllOverlays();
        LiveAnnotationOverlay.setVisible(false);
    }

    private static void hideAllOverlays() {
        removePanelWindow();
        removeCapsuleWindow();
        panelExpanded = false;
        overlayVisible = false;
        LiveAnnotationOverlay.setVisible(false);
        LiveThoughtOverlay.setVisible(false);
    }

    private static void showCurrentOverlay() {
        if (!overlayVisible || lockedHidden || !LiveAgentSession.isSessionActive()) return;
        if (panelExpanded) showPanel();
        else showCapsule();
    }

    private static void refreshStateNow() {
        main.removeCallbacks(coalescedRefreshRunnable);
        refreshPending = false;
        refreshState();
    }

    // ------------------------------------------------------------------ capsule

    private static void showCapsule() {
        if (!attached || service == null || wm == null) return;
        removePanelWindow();
        if (!capsuleAdded) {
            if (capsule == null) capsule = buildCapsule();
            if (capsule == null) return;
            SharedPreferences prefs = LiveAgentConfig.prefs(service);
            final boolean hasSavedPosition = prefs.contains("hud_x");
            int defaultX = Math.max(dp(4), screenW - dp(CAPSULE_ESTIMATE_WIDTH_DP) - dp(4));
            int defaultY = Math.max(dp(6), Math.round(screenH * 0.55f));
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = hasSavedPosition
                    ? clamp(prefs.getInt("hud_x", defaultX), 0,
                            Math.max(0, screenW - dp(CAPSULE_ESTIMATE_WIDTH_DP)))
                    : defaultX;
            lp.y = clamp(prefs.getInt("hud_y", defaultY), 0,
                    Math.max(0, screenH - dp(CAPSULE_HEIGHT_DP)));
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                    .LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            lp.setFitInsetsTypes(0);
            lp.setFitInsetsSides(0);
            capsuleLp = lp;
            try {
                wm.addView(capsule, lp);
                capsuleAdded = true;
                animateCapsuleIn();
                capsule.post(() -> {
                    if (!capsuleAdded || capsule == null || capsuleLp == null) return;
                    if (!hasSavedPosition) {
                        capsuleLp.x = Math.max(dp(4), screenW - Math.max(1, capsule.getWidth()) - dp(4));
                        try {
                            wm.updateViewLayout(capsule, capsuleLp);
                        } catch (Exception ignored) {
                        }
                    }
                    clampCapsulePosition(true);
                });
            } catch (Exception error) {
                Log.w(TAG, "Unable to add live capsule", error);
                capsuleAdded = false;
            }
        } else {
            clampCapsulePosition(false);
            try {
                wm.updateViewLayout(capsule, capsuleLp);
            } catch (Exception ignored) {
            }
        }
        refreshStateNow();
        LiveAnnotationOverlay.setVisible(true);
        LiveThoughtOverlay.setVisible(true);
    }

    private static View buildCapsule() {
        try {
            View root = LayoutInflater.from(service).inflate(R.layout.live_hud_capsule, null);
            View stop = root.findViewById(R.id.live_capsule_stop);
            if (stop != null) {
                stop.setOnClickListener(v -> {
                    LiveAgentSession session = LiveAgentSession.current();
                    if (session != null) session.stopByUser("hud_stop");
                });
            }
            root.setOnTouchListener((v, event) -> onCapsuleTouch(v, event));
            disableSoundEffects(root);
            return root;
        } catch (Exception error) {
            Log.w(TAG, "Unable to inflate live capsule", error);
            return null;
        }
    }

    private static boolean onCapsuleTouch(View view, MotionEvent event) {
        if (capsuleLp == null || wm == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startX = capsuleLp.x;
                startY = capsuleLp.y;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (!dragging && (Math.abs(dx) > screenTouchSlop || Math.abs(dy) > screenTouchSlop)) {
                    dragging = true;
                }
                if (dragging) {
                    int viewW = capsuleWidthPx();
                    int viewH = capsuleHeightPx();
                    capsuleLp.x = clamp(startX + Math.round(dx), 0, Math.max(0, screenW - viewW));
                    capsuleLp.y = clamp(startY + Math.round(dy), 0, Math.max(0, screenH - viewH));
                    try {
                        wm.updateViewLayout(capsule, capsuleLp);
                    } catch (Exception ignored) {
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    dragging = false;
                    snapCapsuleToEdge();
                } else {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    expandPanel();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    snapCapsuleToEdge();
                }
                return true;
            default:
                return true;
        }
    }

    private static void clampCapsulePosition(boolean persist) {
        if (capsuleLp == null || capsule == null) return;
        int w = capsuleWidthPx();
        int h = capsuleHeightPx();
        int nx = clamp(capsuleLp.x, 0, Math.max(0, screenW - w));
        int ny = clamp(capsuleLp.y, 0, Math.max(0, screenH - h));
        if (nx != capsuleLp.x || ny != capsuleLp.y) {
            capsuleLp.x = nx;
            capsuleLp.y = ny;
            try {
                wm.updateViewLayout(capsule, capsuleLp);
            } catch (Exception ignored) {
            }
        }
        if (persist) saveCapsulePosition();
    }

    private static void snapCapsuleToEdge() {
        if (capsuleLp == null || capsule == null) return;
        int w = capsuleWidthPx();
        int h = capsuleHeightPx();
        int margin = dp(4);
        capsuleLp.x = capsuleLp.x + w / 2 < screenW / 2 ? margin : Math.max(margin, screenW - w - margin);
        capsuleLp.y = clamp(capsuleLp.y, 0, Math.max(0, screenH - h));
        try {
            wm.updateViewLayout(capsule, capsuleLp);
        } catch (Exception ignored) {
        }
        saveCapsulePosition();
    }

    private static void saveCapsulePosition() {
        if (service == null || capsuleLp == null) return;
        LiveAgentConfig.prefs(service).edit()
                .putInt("hud_x", capsuleLp.x)
                .putInt("hud_y", capsuleLp.y).apply();
    }

    private static void removeCapsuleWindow() {
        if (!capsuleAdded) return;
        try {
            if (capsule != null) capsule.animate().cancel();
            if (wm != null && capsule != null) wm.removeView(capsule);
        } catch (Exception ignored) {
        }
        capsuleAdded = false;
    }

    private static void animateCapsuleIn() {
        if (capsule == null) return;
        capsule.animate().cancel();
        capsule.setScaleX(0.86f);
        capsule.setScaleY(0.86f);
        capsule.setAlpha(0f);
        capsule.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(210L)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();
    }

    // ------------------------------------------------------------------ panel

    private static void expandPanel() {
        if (!attached || service == null || wm == null) return;
        if (!overlayVisible) return;
        boolean changed = !panelExpanded;
        panelExpanded = true;
        showPanel();
        if (changed) LiveAgentSession.onHudPanelChanged(true);
    }

    private static void collapseToCapsule() {
        boolean wasExpanded = panelExpanded && panelAdded;
        hideKeyboard(panel);
        removePanelWindow();
        panelExpanded = false;
        if (wasExpanded) {
            LiveAgentSession s = LiveAgentSession.current();
            if (s != null) s.markHudCollapsedForCleanFrame();
            LiveAgentSession.onHudPanelChanged(false);
        }
        if (overlayVisible && LiveAgentSession.isSessionActive()) showCapsule();
    }

    private static void showPanel() {
        if (!attached || service == null || wm == null) return;
        removeCapsuleWindow();
        if (!panelAdded) {
            if (panel == null) panel = buildPanel();
            if (panel == null) return;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    panelWidthPx(),
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = panelTopPx();
            lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                    .LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            lp.setFitInsetsTypes(0);
            lp.setFitInsetsSides(0);
            panelLp = lp;
            try {
                wm.addView(panel, lp);
                panelAdded = true;
                animatePanelIn();
                panel.post(() -> {
                    applyPanelHeightCap();
                    applyGestureExclusion(panel);
                });
            } catch (Exception error) {
                Log.w(TAG, "Unable to add live panel", error);
                panelAdded = false;
            }
        } else {
            panelLp.width = panelWidthPx();
            panelLp.y = panelTopPx();
            try {
                wm.updateViewLayout(panel, panelLp);
            } catch (Exception ignored) {
            }
        }
        refreshStateNow();
        panel.post(() -> {
            applyPanelHeightCap();
            applyGestureExclusion(panel);
        });
        LiveAnnotationOverlay.setVisible(true);
        LiveThoughtOverlay.setVisible(true);
    }

    private static void applyPanelHeightCap() {
        if (!panelAdded || panel == null || panelLp == null || wm == null) return;
        int contentHeight = 0;
        try {
            if (panel instanceof ViewGroup && ((ViewGroup) panel).getChildCount() > 0) {
                contentHeight = ((ViewGroup) panel).getChildAt(0).getHeight();
            }
        } catch (Throwable ignored) {
        }
        if (contentHeight <= 0) return;
        int maxHeight = maxPanelHeightPx();
        int wanted = contentHeight > maxHeight ? maxHeight : WindowManager.LayoutParams.WRAP_CONTENT;
        if (panelLp.height != wanted) {
            panelLp.height = wanted;
            try {
                wm.updateViewLayout(panel, panelLp);
            } catch (Exception ignored) {
            }
        }
    }

    private static int maxPanelHeightPx() {
        int available = Math.max(dp(220), screenH - statusBarHeight() - dp(24));
        int cap = Math.max(dp(200), Math.round(screenH * 0.64f));
        return Math.min(available, cap);
    }

    private static View buildPanel() {
        try {
            View root = LayoutInflater.from(service).inflate(R.layout.live_hud_panel, null);
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> applyPanelHeightCap());
            View content = root.findViewById(R.id.live_panel_root);
            if (content != null) {
                content.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> applyPanelHeightCap());
            }
            View collapse = root.findViewById(R.id.live_panel_collapse);
            if (collapse != null) collapse.setOnClickListener(v -> collapseToCapsule());
            View modelView = root.findViewById(R.id.live_panel_model);
            if (modelView != null) modelView.setOnClickListener(v -> toggleModelPicker());
            View presetKimi = root.findViewById(R.id.live_model_preset_kimi);
            if (presetKimi != null) presetKimi.setOnClickListener(v -> applyModel(presetAt(0)));
            View presetQwen = root.findViewById(R.id.live_model_preset_qwen);
            if (presetQwen != null) presetQwen.setOnClickListener(v -> applyModel(presetAt(1)));
            View saveModel = root.findViewById(R.id.live_model_custom_save);
            if (saveModel != null) saveModel.setOnClickListener(v -> applyCustomModel());
            EditText modelInput = root.findViewById(R.id.live_model_custom_input);
            if (modelInput != null) {
                modelInput.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_DONE
                            || (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER
                            && event.getAction() == android.view.KeyEvent.ACTION_DOWN)) {
                        applyCustomModel();
                        return true;
                    }
                    return false;
                });
            }
            View drive = root.findViewById(R.id.live_chip_drive);
            if (drive != null) drive.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.setMode(LiveAgentConfig.MODE_DRIVE);
            });
            View guide = root.findViewById(R.id.live_chip_guide);
            if (guide != null) guide.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.setMode(LiveAgentConfig.MODE_GUIDE);
            });
            View annotations = root.findViewById(R.id.live_chip_annotations);
            if (annotations != null) annotations.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.toggleAnnotations();
            });
            View proactive = root.findViewById(R.id.live_chip_proactive);
            if (proactive != null) proactive.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.toggleProactive();
            });
            View tts = root.findViewById(R.id.live_chip_tts);
            if (tts != null) tts.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.toggleTts();
            });
            View thinking = root.findViewById(R.id.live_chip_thinking);
            if (thinking != null) thinking.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.toggleThinking();
            });
            View send = root.findViewById(R.id.live_btn_send);
            if (send != null) send.setOnClickListener(v -> submitInput());
            EditText input = root.findViewById(R.id.live_panel_input);
            if (input != null) {
                input.setOnClickListener(v -> {
                    input.requestFocus();
                    try {
                        InputMethodManager imm = (InputMethodManager) service
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
                    } catch (Throwable ignored) {
                    }
                });
                input.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_SEND
                            || (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER
                            && event.getAction() == android.view.KeyEvent.ACTION_DOWN)) {
                        submitInput();
                        return true;
                    }
                    return false;
                });
            }
            View mic = root.findViewById(R.id.live_btn_mic);
            if (mic != null) mic.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.onMicButtonPressed();
            });
            View interrupt = root.findViewById(R.id.live_btn_interrupt);
            if (interrupt != null) interrupt.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.interruptByUser("hud_interrupt");
            });
            View stop = root.findViewById(R.id.live_btn_stop);
            if (stop != null) stop.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                if (s != null) s.stopByUser("hud_stop");
            });
            View config = root.findViewById(R.id.live_btn_config);
            if (config != null) config.setOnClickListener(v -> {
                // Hide the HUD before opening the real Activity so our overlay never sits
                // above the key dialog; onOwnActivityClosed() brings it back afterwards.
                onOwnUiForeground();
                LiveStartActivity.openConfig(service);
            });
            View cancel = root.findViewById(R.id.live_btn_cancel);
            if (cancel != null) cancel.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                // Collapse first so the post-approval observation sees the real app.
                collapseToCapsule();
                if (s != null) s.approve(false);
            });
            View allow = root.findViewById(R.id.live_btn_allow);
            if (allow != null) allow.setOnClickListener(v -> {
                LiveAgentSession s = LiveAgentSession.current();
                collapseToCapsule();
                if (s != null) s.approve(true);
            });
            disableSoundEffects(root);
            return root;
        } catch (Exception error) {
            Log.w(TAG, "Unable to inflate live panel", error);
            return null;
        }
    }

    private static String presetAt(int index) {
        String[] presets = service == null
                ? LiveAgentConfig.PRESET_MODEL_IDS
                : LiveAgentConfig.presetModelIds(service);
        if (presets == null || presets.length == 0) return "";
        return presets[Math.max(0, Math.min(index, presets.length - 1))];
    }

    private static boolean isPresetModel(String modelId) {
        if (modelId == null || service == null) return false;
        for (String preset : LiveAgentConfig.presetModelIds(service)) {
            if (preset.equals(modelId)) return true;
        }
        return false;
    }

    private static void toggleModelPicker() {
        if (panel == null) return;
        View picker = panel.findViewById(R.id.live_model_picker);
        if (picker == null) return;
        boolean show = picker.getVisibility() != View.VISIBLE;
        picker.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            LiveAgentSession session = LiveAgentSession.current();
            String current = session == null ? "" : session.currentModelId();
            EditText input = panel.findViewById(R.id.live_model_custom_input);
            if (input != null && !current.isEmpty() && !isPresetModel(current)) {
                input.setText(current);
                input.setSelection(input.length());
            }
            TextView hint = panel.findViewById(R.id.live_model_picker_hint);
            if (hint != null) {
                LiveAgentConfig.Config cfg = LiveAgentConfig.resolve(service);
                hint.setText(cfg.isGoogle()
                        ? "切换后下一轮生效；模型来自 设置 → Live Provider（Google Gemini）"
                        : "切换后下一轮生效；模型来自 设置 → Live Provider");
                hint.setTextColor(service.getColor(R.color.muted));
            }
            refreshModelPickerState();
            panel.post(LiveHudOverlay::applyPanelHeightCap);
        }
    }

    private static void applyCustomModel() {
        if (panel == null) return;
        EditText input = panel.findViewById(R.id.live_model_custom_input);
        String raw = input == null || input.getText() == null ? "" : input.getText().toString().trim();
        String normalized = LiveAgentConfig.normalizeModel(raw);
        TextView hint = panel.findViewById(R.id.live_model_picker_hint);
        if (normalized.isEmpty()) {
            if (hint != null) {
                hint.setText("模型 ID 不能为空，且只能包含字母、数字、点、横线、下划线、斜杠或冒号");
                hint.setTextColor(service.getColor(R.color.agent_error_text));
            }
            return;
        }
        applyModel(normalized);
    }

    private static void applyModel(String modelId) {
        String normalized = LiveAgentConfig.normalizeModel(modelId);
        if (normalized.isEmpty() || service == null) return;
        LiveAgentConfig.setModel(service, normalized);
        LiveAgentSession.reloadConfigFromPrefs();
        if (panel != null) {
            View picker = panel.findViewById(R.id.live_model_picker);
            if (picker != null) picker.setVisibility(View.GONE);
            EditText input = panel.findViewById(R.id.live_model_custom_input);
            if (input != null) {
                input.setText("");
                input.clearFocus();
            }
            hideKeyboard(panel);
            refreshStateNow();
            panel.post(LiveHudOverlay::applyPanelHeightCap);
        }
    }

    private static void refreshModelPickerState() {
        if (panel == null || service == null) return;
        LiveAgentSession session = LiveAgentSession.current();
        String current = session == null ? "" : session.currentModelId();
        String[] presets = LiveAgentConfig.presetModelIds(service);
        String first = presets.length > 0 ? presets[0] : "";
        String second = presets.length > 1 ? presets[1] : "";
        TextView firstChip = panel.findViewById(R.id.live_model_preset_kimi);
        if (firstChip != null && !first.isEmpty()) firstChip.setText(LiveAgentConfig.modelLabel(first));
        TextView secondChip = panel.findViewById(R.id.live_model_preset_qwen);
        if (secondChip != null && !second.isEmpty()) secondChip.setText(LiveAgentConfig.modelLabel(second));
        styleModelPreset(panel, R.id.live_model_preset_kimi, !first.isEmpty() && first.equals(current));
        styleModelPreset(panel, R.id.live_model_preset_qwen, !second.isEmpty() && second.equals(current));
    }

    private static void styleModelPreset(View root, int id, boolean on) {
        TextView chip = root.findViewById(id);
        if (chip == null) return;
        chip.setBackgroundResource(on ? R.drawable.live_chip_on_bg : R.drawable.live_chip_bg);
        chip.setTextColor(service.getColor(on ? R.color.cream : R.color.ink_soft));
    }

    /** HUD controls stay silent even when system touch/click sounds are enabled. */
    private static void disableSoundEffects(View view) {
        if (view == null) return;
        try {
            view.setSoundEffectsEnabled(false);
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    disableSoundEffects(group.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void submitInput() {
        if (panel == null) return;
        EditText input = panel.findViewById(R.id.live_panel_input);
        if (input == null) return;
        String text = input.getText() == null ? "" : input.getText().toString().trim();
        if (text.isEmpty()) return;
        LiveAgentSession s = LiveAgentSession.current();
        if (s == null) return;
        input.setText("");
        hideKeyboard(panel);
        input.clearFocus();
        // Collapse before the turn so the model receives a panel-free screen frame.
        collapseToCapsule();
        s.submitText(text);
    }

    private static void applyGestureExclusion(View root) {
        if (root == null || Build.VERSION.SDK_INT < 29) return;
        int width = root.getWidth();
        int height = root.getHeight();
        if (width <= 0 || height <= 0) return;
        try {
            Rect rect = new Rect(0, 0, width, height);
            root.setSystemGestureExclusionRects(Collections.singletonList(rect));
        } catch (Throwable ignored) {
        }
    }

    private static void removePanelWindow() {
        hideKeyboard(panel);
        if (panel != null) {
            View picker = panel.findViewById(R.id.live_model_picker);
            if (picker != null) picker.setVisibility(View.GONE);
        }
        if (!panelAdded) return;
        try {
            if (panel != null) {
                panel.animate().cancel();
                panel.setAlpha(1f);
                panel.setScaleX(1f);
                panel.setScaleY(1f);
            }
            if (wm != null && panel != null) wm.removeView(panel);
        } catch (Exception ignored) {
        }
        panelAdded = false;
    }

    /** Opening the capsule visibly enlarges the panel into place. */
    private static void animatePanelIn() {
        if (panel == null) return;
        panel.animate().cancel();
        panel.setScaleX(0.78f);
        panel.setScaleY(0.78f);
        panel.setAlpha(0f);
        panel.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(260L)
                .setInterpolator(new DecelerateInterpolator(1.7f))
                .start();
    }

    private static int panelWidthPx() {
        return Math.max(dp(280), screenW - dp(PANEL_MARGIN_DP) * 2);
    }

    private static int panelTopPx() {
        return statusBarHeight() + dp(PANEL_TOP_GAP_DP);
    }

    private static int capsuleWidthPx() {
        if (capsule != null) {
            int width = capsule.getWidth();
            if (width > 0) return width;
        }
        return dp(CAPSULE_ESTIMATE_WIDTH_DP);
    }

    private static int capsuleHeightPx() {
        if (capsule != null) {
            int height = capsule.getHeight();
            if (height > 0) return height;
        }
        return dp(CAPSULE_HEIGHT_DP);
    }

    private static void removeAllWindows() {
        removePanelWindow();
        removeCapsuleWindow();
    }

    // ------------------------------------------------------------------ state binding

    private static void refreshState() {
        LiveAgentSession session = LiveAgentSession.current();
        if (session == null) return;
        if (capsuleAdded && capsule != null) {
            TextView status = capsule.findViewById(R.id.live_capsule_status);
            if (status != null) status.setText(session.capsuleLabel());
            View dot = capsule.findViewById(R.id.live_capsule_dot);
            if (dot != null) dot.setBackgroundTintList(ColorStateList.valueOf(stateColor(session)));
        }
        if (!panelAdded || panel == null) return;
        int color = stateColor(session);
        View dot = panel.findViewById(R.id.live_panel_dot);
        if (dot != null) dot.setBackgroundTintList(ColorStateList.valueOf(color));

        setText(panel, R.id.live_panel_title, "棱跃 · " + session.statusLabel());
        setText(panel, R.id.live_panel_model, session.modelLine());
        refreshModelPickerState();
        setText(panel, R.id.live_panel_latency, session.latencyLabel());
        setText(panel, R.id.live_panel_context, session.contextLine());

        styleChip(panel, R.id.live_chip_drive, session.getMode() == LiveAgentConfig.MODE_DRIVE, false, "操控");
        styleChip(panel, R.id.live_chip_guide, session.getMode() == LiveAgentConfig.MODE_GUIDE, false, "讲解");
        styleChip(panel, R.id.live_chip_annotations, session.isAnnotationsEnabled(), false,
                session.isAnnotationsEnabled() ? "注释 ON" : "注释 OFF");
        styleChip(panel, R.id.live_chip_proactive, session.isProactiveEnabled(), false,
                session.isProactiveEnabled() ? "主动陪伴 ON" : "主动陪伴 OFF");
        styleChip(panel, R.id.live_chip_tts, session.isTtsEnabled(), false,
                session.isTtsEnabled() ? "语音回复 ON" : "语音 OFF");
        styleChip(panel, R.id.live_chip_thinking, session.isThinkingEnabled(), false,
                session.isThinkingEnabled() ? "思考 ON" : "思考 OFF");

        TextView user = panel.findViewById(R.id.live_panel_user);
        String userText = session.getUserText();
        if (user != null) {
            if (!TextUtils.isEmpty(userText)) {
                user.setText("你说 · " + userText);
                user.setVisibility(View.VISIBLE);
            } else {
                user.setVisibility(View.GONE);
            }
        }
        TextView say = panel.findViewById(R.id.live_panel_say);
        String companion = session.getCompanionText();
        if (say != null) {
            say.setText(TextUtils.isEmpty(companion)
                    ? "我在。直接说你要做什么，我会边操作边圈出重点。" : companion);
        }
        TextView partial = panel.findViewById(R.id.live_panel_partial);
        String partialText = session.getPartialText();
        if (partial != null) {
            if (!TextUtils.isEmpty(partialText)) {
                partial.setText("正在听 · " + partialText);
                partial.setVisibility(View.VISIBLE);
            } else {
                partial.setVisibility(View.GONE);
            }
        }
        setText(panel, R.id.live_panel_status, session.detailLine());

        TextView error = panel.findViewById(R.id.live_panel_error);
        String errorText = session.getErrorText();
        if (error != null) {
            if (!TextUtils.isEmpty(errorText)) {
                error.setText(errorText);
                error.setVisibility(View.VISIBLE);
            } else {
                error.setVisibility(View.GONE);
            }
        }
        View config = panel.findViewById(R.id.live_btn_config);
        if (config != null) {
            config.setVisibility(session.needsKey() ? View.VISIBLE : View.GONE);
        }

        View approval = panel.findViewById(R.id.live_panel_approval);
        if (approval != null) {
            if (session.isApprovalPending()) {
                approval.setVisibility(View.VISIBLE);
                TextView approvalText = panel.findViewById(R.id.live_panel_approval_text);
                if (approvalText != null) {
                    approvalText.setText("需要你确认\n" + session.getApprovalText());
                }
            } else {
                approval.setVisibility(View.GONE);
            }
        }

        TextView mic = panel.findViewById(R.id.live_btn_mic);
        if (mic != null) {
            String label = session.getMicLabel();
            mic.setText(label);
            boolean on = session.isVoiceActive();
            mic.setBackgroundResource(on ? R.drawable.live_chip_on_bg : R.drawable.live_chip_bg);
            mic.setTextColor(service.getColor(on ? R.color.cream : R.color.ink_soft));
        }
        TextView interrupt = panel.findViewById(R.id.live_btn_interrupt);
        if (interrupt != null) {
            boolean working = session.isTurnActive();
            interrupt.setAlpha(working ? 1f : 0.55f);
            interrupt.setText(working ? "打断" : "待命");
        }
    }

    private static void setText(View root, int id, String value) {
        TextView view = root.findViewById(id);
        if (view != null) view.setText(value == null ? "" : value);
    }

    private static void styleChip(View root, int id, boolean on, boolean alert, String text) {
        TextView chip = root.findViewById(id);
        if (chip == null) return;
        chip.setText(text);
        chip.setBackgroundResource(on ? R.drawable.live_chip_on_bg
                : (alert ? R.drawable.live_chip_alert_bg : R.drawable.live_chip_bg));
        chip.setTextColor(service.getColor(on ? R.color.cream
                : (alert ? R.color.agent_error_text : R.color.ink_soft)));
    }

    private static int stateColor(LiveAgentSession session) {
        switch (session.getUiState()) {
            case LiveAgentSession.UI_LISTENING:
                return service.getColor(R.color.agent_ok);
            case LiveAgentSession.UI_THINKING:
            case LiveAgentSession.UI_ACTING:
            case LiveAgentSession.UI_OBSERVING:
                return service.getColor(R.color.accent);
            case LiveAgentSession.UI_APPROVAL:
                return 0xFFC07A14;
            case LiveAgentSession.UI_ERROR:
                return service.getColor(R.color.agent_error_text);
            case LiveAgentSession.UI_PAUSED:
            case LiveAgentSession.UI_CONNECTING:
            default:
                return service.getColor(R.color.muted);
        }
    }

    private static String activeRootPackage() {
        if (service == null) return "";
        try {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                return root.getPackageName().toString();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static boolean isLocked(Context context) {
        try {
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Exception error) {
            return false;
        }
    }

    private static void hideKeyboard(View root) {
        if (service == null || root == null) return;
        try {
            InputMethodManager imm = (InputMethodManager) service.getSystemService(Context.INPUT_METHOD_SERVICE);
            View focus = root.findFocus();
            if (imm != null && focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int statusBarHeight() {
        if (service == null) return dp(28);
        int id = service.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? service.getResources().getDimensionPixelSize(id) : dp(28);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int dp(float value) {
        if (service == null) return Math.round(value * 2f);
        return Math.round(value * service.getResources().getDisplayMetrics().density);
    }
}
