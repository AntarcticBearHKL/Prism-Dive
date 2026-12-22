package com.cream.launcher;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * Optional on-screen "thinking" caption. Hidden by default: live turns run
 * with reasoning disabled and nothing here is ever created or shown. When the
 * user turns on the 思考 chip, thought tokens (from the model's reasoning
 * stream) are typed out on screen with a typewriter effect instead of being
 * dumped as a block or left hidden. The window is touch-through and sits above
 * the navigation bar, so the app underneath stays interactive.
 */
final class LiveThoughtOverlay {
    private static final String TAG = "PrismLiveThought";
    private static final long TICK_MS = 24L;
    private static final long FADE_DELAY_MS = 2200L;
    private static final int DISPLAY_TAIL_CHARS = 240;
    private static final int MAX_TARGET_CHARS = 2400;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static CreamAccessibilityService service;
    private static WindowManager wm;
    private static View view;
    private static TextView textView;
    private static WindowManager.LayoutParams lp;
    private static boolean added;
    private static boolean visible = true;
    private static boolean allowed;
    private static boolean finishPending;
    private static boolean ticking;
    private static final StringBuilder target = new StringBuilder();
    private static int shown;
    private static Runnable hideRunnable;

    private static final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            tick();
        }
    };

    private LiveThoughtOverlay() {
    }

    static void attach(CreamAccessibilityService svc) {
        service = svc;
        wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        Fonts.init(svc);
    }

    static void detach() {
        main.post(() -> {
            cancelAll();
            view = null;
            textView = null;
            lp = null;
            service = null;
            wm = null;
        });
    }

    static void setVisible(boolean show) {
        main.post(() -> {
            visible = show;
            if (!show) {
                // The HUD is hidden (own UI / lock): drop unfinished thought text so
                // it can never pop back up later as a stale caption.
                cancelAll();
            } else if (allowed && visible && target.length() > 0 && shown > 0) {
                ensureWindow();
                render();
            }
        });
    }

    /** Starts a new turn. When allow is false all thought output is cleared and hidden. */
    static void beginTurn(boolean allow) {
        main.post(() -> {
            cancelHide();
            allowed = allow;
            finishPending = false;
            target.setLength(0);
            shown = 0;
            removeWindow();
        });
    }

    static void appendThought(String delta) {
        if (delta == null || delta.isEmpty()) return;
        main.post(() -> {
            if (!allowed || !visible || service == null || wm == null) return;
            cancelHide();
            finishPending = false;
            target.append(delta);
            if (target.length() > MAX_TARGET_CHARS) {
                int cut = target.length() - MAX_TARGET_CHARS;
                target.delete(0, cut);
                shown = Math.max(0, shown - cut);
            }
            ensureWindow();
            if (!ticking && shown < target.length()) {
                ticking = true;
                main.post(ticker);
            }
        });
    }

    /** Turn finished: let the typewriter catch up, then fade the caption. */
    static void finishTurn() {
        main.post(() -> {
            if (target.length() == 0) {
                removeWindow();
                return;
            }
            finishPending = true;
            if (shown < target.length()) {
                if (!ticking) {
                    ticking = true;
                    main.post(ticker);
                }
            } else {
                scheduleHide();
            }
        });
    }

    static void clear() {
        main.post(LiveThoughtOverlay::cancelAll);
    }

    private static void cancelAll() {
        cancelHide();
        main.removeCallbacks(ticker);
        ticking = false;
        target.setLength(0);
        shown = 0;
        allowed = false;
        finishPending = false;
        removeWindow();
    }

    private static void tick() {
        if (!allowed || target.length() == 0) {
            removeWindow();
            return;
        }
        int lag = target.length() - shown;
        if (lag > 0) {
            int step = Math.max(1, Math.min(5, lag / 18 + 1));
            shown = Math.min(target.length(), shown + step);
            if (!added) ensureWindow();
            render();
        }
        if (shown < target.length()) {
            ticking = true;
            main.postDelayed(ticker, TICK_MS);
        } else {
            ticking = false;
            if (finishPending) scheduleHide();
        }
    }

    private static void render() {
        if (textView == null) return;
        if (target.length() == 0) {
            textView.setText("");
            return;
        }
        int end = Math.max(0, Math.min(shown, target.length()));
        int start = Math.max(0, end - DISPLAY_TAIL_CHARS);
        StringBuilder display = new StringBuilder();
        if (start > 0) display.append('…');
        if (end > start) display.append(target, start, end);
        display.append(end < target.length() ? "▍" : "▏");
        textView.setText(display.toString());
    }

    private static void scheduleHide() {
        cancelHide();
        hideRunnable = () -> main.post(() -> {
            hideRunnable = null;
            if (finishPending && allowed) {
                removeWindow();
                target.setLength(0);
                shown = 0;
                allowed = false;
                finishPending = false;
            }
        });
        main.postDelayed(hideRunnable, FADE_DELAY_MS);
    }

    private static void cancelHide() {
        if (hideRunnable != null) {
            main.removeCallbacks(hideRunnable);
            hideRunnable = null;
        }
    }

    private static void ensureWindow() {
        if (added || !visible || !allowed || service == null || wm == null) return;
        try {
            if (view == null) {
                view = LayoutInflater.from(service).inflate(R.layout.live_thought_overlay, null);
                textView = view.findViewById(R.id.live_thought_text);
            }
            int margin = dp(14);
            int screenW = service.getResources().getDisplayMetrics().widthPixels;
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    Math.max(dp(240), screenW - margin * 2),
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            params.y = dp(86);
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                    .LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            params.setFitInsetsTypes(0);
            params.setFitInsetsSides(0);
            lp = params;
            wm.addView(view, params);
            added = true;
            render();
        } catch (Exception error) {
            Log.w(TAG, "Unable to add thought overlay", error);
            added = false;
        }
    }

    private static void removeWindow() {
        if (!added) return;
        try {
            if (wm != null && view != null) wm.removeView(view);
        } catch (Exception ignored) {
        }
        added = false;
    }

    private static int dp(float value) {
        if (service == null) return Math.round(value * 2f);
        return Math.round(value * service.getResources().getDisplayMetrics().density);
    }
}
