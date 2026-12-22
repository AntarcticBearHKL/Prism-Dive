package com.cream.launcher;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Global floating bubble shown over other apps through the accessibility
 * overlay window. It is draggable along the screen and a tap summons the agent
 * conversation on top of whatever app is currently open. The bubble stays
 * hidden while Cream Launcher (including the summoned conversation) is in the
 * foreground and while the lock screen is showing.
 */
final class AgentLauncherOverlay {
    private static final String TAG = "CreamAgentBubble";

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static CreamAccessibilityService service;
    private static WindowManager wm;
    private static View bubble;
    private static WindowManager.LayoutParams lp;
    private static boolean added;
    private static boolean receiverRegistered;
    private static String lastForeignPackage = "";
    private static int sizePx;
    private static int marginPx;
    private static int touchSlop;
    private static float downRawX;
    private static float downRawY;
    private static int startX;
    private static int startY;
    private static boolean dragging;
    private static boolean longPressed;
    private static final Runnable longPressRunnable = () -> {
        if (dragging || service == null) return;
        longPressed = true;
        if (bubble != null) bubble.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        AgentOverlayActivity.open(service);
    };

    private static final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                hide();
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                main.postDelayed(AgentLauncherOverlay::refresh, 350L);
            }
        }
    };

    private AgentLauncherOverlay() {
    }

    static void attach(CreamAccessibilityService svc) {
        service = svc;
        wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        touchSlop = ViewConfiguration.get(svc).getScaledTouchSlop();
        sizePx = dp(svc, 44);
        marginPx = dp(svc, 3);
        if (!receiverRegistered) {
            try {
                IntentFilter filter = new IntentFilter();
                filter.addAction(Intent.ACTION_SCREEN_OFF);
                filter.addAction(Intent.ACTION_USER_PRESENT);
                svc.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                receiverRegistered = true;
            } catch (Exception error) {
                Log.w(TAG, "Unable to register bubble receiver", error);
            }
        }
        // If the service (re)connects while a foreign app is already open,
        // ask the active window who is in front so the bubble appears at once.
        main.postDelayed(() -> {
            if (service == null) return;
            try {
                AccessibilityNodeInfo root = service.getRootInActiveWindow();
                if (root != null && root.getPackageName() != null) {
                    onForegroundPackage(root.getPackageName().toString());
                }
            } catch (Throwable ignored) {
            }
        }, 650L);
    }

    static void detach() {
        if (service != null && receiverRegistered) {
            try {
                service.unregisterReceiver(screenReceiver);
            } catch (Exception ignored) {
            }
        }
        receiverRegistered = false;
        main.removeCallbacks(ownRecheckRunnable);
        main.removeCallbacks(longPressRunnable);
        main.post(() -> {
            hide();
            service = null;
            wm = null;
            lastForeignPackage = "";
        });
    }

    private static final Runnable ownRecheckRunnable = AgentLauncherOverlay::refresh;

    /** Fed with every window-state-change package from the accessibility service. */
    static void onForegroundPackage(String packageName) {
        if (packageName == null) return;
        String pkg = packageName.trim();
        if (pkg.isEmpty()) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            handleForeground(pkg);
        } else {
            main.post(() -> handleForeground(pkg));
        }
    }

    private static void handleForeground(String pkg) {
        if (service == null || wm == null) return;
        if (pkg.equals(service.getPackageName())) {
            // Adding our own accessibility overlay also produces window events
            // tagged with our package. Only hide when our real UI (launcher or
            // the summoned conversation) is actually the active window; during
            // transitions re-check shortly instead of guessing.
            String active = activeRootPackage();
            if (active.equals(service.getPackageName())) {
                hide();
                return;
            }
            main.removeCallbacks(ownRecheckRunnable);
            main.postDelayed(ownRecheckRunnable, 240L);
            return;
        }
        if ("com.android.systemui".equals(pkg) || "android".equals(pkg)) {
            // Transient system UI windows (status bar, volume, shade) should
            // not clear the bubble; it stays tied to the app underneath.
            return;
        }
        lastForeignPackage = pkg;
        if (isLocked(service)) {
            hide();
            return;
        }
        show();
    }

    /** Called when our own overlay conversation closes: bring the bubble back. */
    static void onOwnUiHidden() {
        main.postDelayed(AgentLauncherOverlay::refresh, 280L);
    }

    private static void refresh() {
        if (service == null || wm == null) return;
        if (LiveAgentSession.isSessionActive()) {
            hide();
            return;
        }
        if (isLocked(service)) {
            hide();
            return;
        }
        String pkg = lastForeignPackage;
        try {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                pkg = root.getPackageName().toString();
            }
        } catch (Throwable ignored) {
        }
        if (pkg == null || pkg.isEmpty() || pkg.equals(service.getPackageName())
                || "com.android.systemui".equals(pkg) || "android".equals(pkg)) {
            hide();
            return;
        }
        lastForeignPackage = pkg;
        show();
    }

    private static boolean isLocked(Context context) {
        try {
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Exception error) {
            return false;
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

    /** Live mode replaces the bubble with the real-time HUD. */
    static void onLiveSessionStarted() {
        main.post(AgentLauncherOverlay::hide);
    }

    private static void show() {
        if (service == null || wm == null || added || isLocked(service)) return;
        if (LiveAgentSession.isSessionActive()) return;
        if (bubble == null) bubble = buildBubble(service);
        if (bubble == null) return;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        int screenW = service.getResources().getDisplayMetrics().widthPixels;
        int screenH = service.getResources().getDisplayMetrics().heightPixels;
        params.x = Math.max(marginPx, screenW - sizePx - marginPx);
        params.y = Math.max(marginPx, Math.round(screenH * 0.55f));
        lp = params;
        try {
            wm.addView(bubble, params);
            added = true;
        } catch (Exception error) {
            Log.w(TAG, "Unable to show agent bubble", error);
            added = false;
        }
    }

    private static void hide() {
        if (!added) return;
        try {
            if (wm != null && bubble != null) wm.removeView(bubble);
        } catch (Exception ignored) {
        }
        added = false;
    }

    private static View buildBubble(Context context) {
        int size = sizePx;
        FrameLayout root = new FrameLayout(context);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xF5FFFBF5);
        bg.setStroke(Math.max(1, dp(context, 1)), 0x30000000);
        root.setBackground(bg);
        root.setContentDescription("开始实时接管；长按打开快捷对话");
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ic_report_proactive);
        icon.setImageTintList(ColorStateList.valueOf(0xFFD95F3D));
        int pad = dp(context, 10);
        icon.setPadding(pad, pad, pad, pad);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(icon, new FrameLayout.LayoutParams(size, size));
        root.setOnTouchListener(AgentLauncherOverlay::onBubbleTouch);
        return root;
    }

    private static boolean onBubbleTouch(View view, MotionEvent event) {
        if (lp == null || wm == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startX = lp.x;
                startY = lp.y;
                dragging = false;
                longPressed = false;
                main.removeCallbacks(longPressRunnable);
                main.postDelayed(longPressRunnable, 520L);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (longPressed) return true;
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (!dragging && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                    dragging = true;
                    main.removeCallbacks(longPressRunnable);
                }
                if (dragging) {
                    int screenW = service == null
                            ? view.getResources().getDisplayMetrics().widthPixels
                            : service.getResources().getDisplayMetrics().widthPixels;
                    int screenH = service == null
                            ? view.getResources().getDisplayMetrics().heightPixels
                            : service.getResources().getDisplayMetrics().heightPixels;
                    int nx = Math.max(0, Math.min(screenW - sizePx, startX + Math.round(dx)));
                    int ny = Math.max(0, Math.min(screenH - sizePx, startY + Math.round(dy)));
                    if (nx != lp.x || ny != lp.y) {
                        lp.x = nx;
                        lp.y = ny;
                        try {
                            wm.updateViewLayout(bubble, lp);
                        } catch (Exception ignored) {
                        }
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                main.removeCallbacks(longPressRunnable);
                if (longPressed) {
                    longPressed = false;
                    return true;
                }
                if (dragging) {
                    dragging = false;
                    snapToEdge();
                } else {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    // Primary tap: start the Skydive-style live session.
                    // Long press keeps the previous floating quick-chat panel.
                    if (service != null) LiveStartActivity.start(service);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                main.removeCallbacks(longPressRunnable);
                longPressed = false;
                if (dragging) {
                    dragging = false;
                    snapToEdge();
                }
                return true;
            default:
                return true;
        }
    }

    private static void snapToEdge() {
        if (lp == null || wm == null || bubble == null) return;
        int screenW = service == null
                ? bubble.getResources().getDisplayMetrics().widthPixels
                : service.getResources().getDisplayMetrics().widthPixels;
        lp.x = lp.x + sizePx / 2 < screenW / 2
                ? marginPx : Math.max(marginPx, screenW - sizePx - marginPx);
        try {
            wm.updateViewLayout(bubble, lp);
        } catch (Exception ignored) {
        }
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }
}
