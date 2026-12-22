package com.cream.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Floating "CREAM is controlling the screen" pill plus a full-screen touch
 * blocker. While the overlay is armed, user touches outside the STOP control
 * are consumed by the blocker and never reach the app underneath; only the
 * STOP control (or screen off) terminates control. App-generated accessibility
 * events are ignored so a busy app such as Taobao cannot stop the agent.
 */
final class AgentControlOverlay {
    private static final String TAG = "CreamControl";

    interface InterruptListener {
        void onControlInterrupted(String reason);
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<Object, InterruptListener> owners = new LinkedHashMap<>();

    private static CreamAccessibilityService service;
    private static WindowManager windowManager;
    private static WindowManager.LayoutParams windowParams;
    private static View view;
    private static View blockerView;
    private static View pillView;
    private static TextView labelView;
    private static volatile long suppressUntil;
    private static volatile String expectedPackage;
    private static String controlPackage;
    private static boolean visible;
    private static boolean receiverRegistered;
    private static boolean actionInFlight;
    private static int actionGeneration;

    private static final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                takeoverNow("screen_off");
            }
        }
    };

    private AgentControlOverlay() {
    }

    static void attach(CreamAccessibilityService svc) {
        service = svc;
        windowManager = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        if (!receiverRegistered) {
            try {
                svc.registerReceiver(screenReceiver,
                        new IntentFilter(Intent.ACTION_SCREEN_OFF),
                        Context.RECEIVER_NOT_EXPORTED);
                receiverRegistered = true;
            } catch (Exception error) {
                Log.w(TAG, "Unable to register screen receiver", error);
            }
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
        main.post(() -> {
            owners.clear();
            hideNow();
            service = null;
            windowManager = null;
            controlPackage = null;
            expectedPackage = null;
        });
    }

    /** Registers a run that is allowed to stop the agent; shows the blocker + pill. */
    static void arm(Object owner, InterruptListener listener, String label) {
        if (owner == null || listener == null) return;
        main.post(() -> {
            if (service == null) return;
            boolean first = owners.isEmpty();
            owners.put(owner, listener);
            suppress(3000L);
            actionGeneration++;
            actionInFlight = true;
            if (first) {
                expectedPackage = null;
                controlPackage = currentPackage();
            }
            show(label);
        });
    }

    /** The tool that was driving the screen has returned; keep blocking touches. */
    static void finishAction(Object owner) {
        main.post(() -> {
            if (!owners.containsKey(owner)) return;
            final int generation = actionGeneration;
            main.postDelayed(() -> {
                if (!visible || generation != actionGeneration) return;
                actionInFlight = false;
                if (labelView != null && service != null) {
                    labelView.setText(service.getString(R.string.agent_control_format,
                            service.getString(R.string.agent_control_working)));
                }
            }, 500L);
        });
    }

    static void disarm(Object owner) {
        main.post(() -> {
            owners.remove(owner);
            if (owners.isEmpty()) hideNow();
        });
    }

    static void suppress(long ms) {
        long until = SystemClock.uptimeMillis() + Math.max(0L, ms);
        if (until > suppressUntil) suppressUntil = until;
    }

    /** The agent is about to launch this package itself. */
    static void expectPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        expectedPackage = pkg;
        suppress(4000L);
    }

    /** The agent's own action just landed on this package. */
    static void notePackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        main.post(() -> {
            if (!visible) return;
            controlPackage = pkg;
            expectedPackage = null;
        });
    }

    /**
     * App-generated accessibility events must not terminate control: the
     * full-screen blocker already owns app touch. System UI events that mean
     * the user escaped to the status bar / notification shade or system
     * gesture navigation do terminate control; the task receives a
     * user_interrupted tool result with the reason.
     */
    static void onAccessibilityEvent(AccessibilityEvent event) {
        if (!visible || event == null) return;
        int type = event.getEventType();
        CharSequence pkgValue = event.getPackageName();
        CharSequence classValue = event.getClassName();
        String pkg = pkgValue == null ? "" : pkgValue.toString();
        String cls = classValue == null ? "" : classValue.toString();
        if (SystemClock.uptimeMillis() < suppressUntil) return;
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        String reason = systemInterruptionReason(pkg, cls);
        if (reason != null) takeoverNow(reason);
    }

    private static String systemInterruptionReason(String pkg, String cls) {
        String lower = cls == null ? "" : cls.toLowerCase(Locale.ROOT);
        if ("com.android.systemui".equals(pkg)) {
            if (lower.contains("headsup") || lower.contains("volume")) return null;
            if (lower.contains("shade")
                    || lower.contains("notificationpanel")
                    || lower.contains("notification_shade")
                    || lower.contains("statusbar")
                    || lower.contains("status_bar")
                    || lower.contains("quick") || lower.contains("qs")) {
                return "notification_shade:" + (cls.isEmpty() ? pkg : cls);
            }
            return "system_ui:" + (cls.isEmpty() ? pkg : cls);
        }
        if ("com.nothing.launcher".equals(pkg)
                || "com.android.launcher3".equals(pkg)
                || "com.google.android.apps.nexuslauncher".equals(pkg)) {
            if (lower.contains("recents") || lower.contains("launcher")
                    || lower.contains("quickstep") || lower.contains("searchlauncher")) {
                return "system_navigation:" + (cls.isEmpty() ? pkg : pkg + "/" + cls);
            }
        }
        String selfPackage = service == null ? "" : service.getPackageName();
        if (!selfPackage.isEmpty() && selfPackage.equals(pkg)
                && (lower.contains("mainactivity") || lower.isEmpty())) {
            return "system_navigation:" + (cls.isEmpty() ? pkg : pkg + "/" + cls);
        }
        return null;
    }

    /**
     * Agent gestures are injected through the input pipeline and would be
     * swallowed by the blocker. Temporarily make the overlay touch-through
     * only while the accessibility service dispatches its own gesture.
     */
    static void setAgentGesturePassThrough(boolean passThrough) {
        Runnable action = () -> {
            if (windowParams == null || view == null || windowManager == null) return;
            int flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            if (passThrough) {
                windowParams.flags |= flag;
            } else {
                windowParams.flags &= ~flag;
            }
            try {
                windowManager.updateViewLayout(view, windowParams);
            } catch (Exception ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            main.post(action);
        }
    }

    static boolean isActive() {
        return visible;
    }

    static boolean isControlTool(String name) {
        return "open".equals(name)
                || "tap_element".equals(name)
                || "long_press_element".equals(name)
                || "type_text".equals(name)
                || "scroll".equals(name)
                || "press_key".equals(name)
                || "tap_point".equals(name)
                || "swipe_point".equals(name);
    }

    static String labelFor(Context context, String tool) {
        int res;
        if ("open".equals(tool)) {
            res = R.string.agent_control_open;
        } else if ("type_text".equals(tool)) {
            res = R.string.agent_control_type;
        } else if ("scroll".equals(tool) || "swipe_point".equals(tool)) {
            res = R.string.agent_control_scroll;
        } else if ("press_key".equals(tool)) {
            res = R.string.agent_control_key;
        } else if ("long_press_element".equals(tool)) {
            res = R.string.agent_control_long_press;
        } else {
            res = R.string.agent_control_tap;
        }
        return context.getString(res);
    }

    // ------------------------------------------------------------------

    private static void show(String label) {
        if (service == null || windowManager == null) return;
        if (view == null) {
            try {
                view = LayoutInflater.from(service)
                        .inflate(R.layout.agent_control_overlay, null);
            } catch (Exception error) {
                Log.w(TAG, "Unable to inflate control overlay", error);
                view = null;
                return;
            }
            blockerView = view.findViewById(R.id.agent_control_blocker);
            pillView = view.findViewById(R.id.agent_control_pill);
            labelView = view.findViewById(R.id.agent_control_label);
            View stop = view.findViewById(R.id.agent_control_stop);
            View.OnClickListener stopClick = v -> takeoverNow("stop_button");
            if (pillView != null) {
                pillView.setOnClickListener(stopClick);
                pillView.setContentDescription(service.getString(R.string.agent_control_hint));
                if (pillView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) pillView.getLayoutParams();
                    lp.topMargin = statusBarHeight() + dp(8);
                    pillView.setLayoutParams(lp);
                }
            }
            if (stop != null) stop.setOnClickListener(stopClick);
            if (blockerView != null) {
                blockerView.setOnTouchListener((v, event) -> true);
                blockerView.setOnClickListener(v -> {
                });
            }
            view.addOnLayoutChangeListener((v, left, top, right, bottom,
                                            oldLeft, oldTop, oldRight, oldBottom) -> {
                applyGestureExclusion(v);
            });

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= 30) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            } else if (Build.VERSION.SDK_INT >= 28) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            windowParams = params;
            try {
                windowManager.addView(view, params);
            } catch (Exception error) {
                Log.w(TAG, "Unable to add control overlay", error);
                view = null;
                blockerView = null;
                pillView = null;
                labelView = null;
                windowParams = null;
                return;
            }
            view.setAlpha(0f);
            view.animate().alpha(1f).setDuration(140L).start();
            view.post(() -> applyGestureExclusion(view));
        }
        if (labelView != null) {
            labelView.setText(service.getString(R.string.agent_control_format, label));
        }
        visible = true;
        Log.i(TAG, "Show: " + label);
    }

    private static void applyGestureExclusion(View root) {
        if (root == null || Build.VERSION.SDK_INT < 29) return;
        int width = root.getWidth();
        int height = root.getHeight();
        if (width <= 0 || height <= 0) return;
        try {
            root.setSystemGestureExclusionRects(
                    Collections.singletonList(new Rect(0, 0, width, height)));
        } catch (Exception ignored) {
        }
    }

    private static void hideNow() {
        if (visible) Log.i(TAG, "Hide");
        visible = false;
        actionInFlight = false;
        actionGeneration++;
        controlPackage = null;
        expectedPackage = null;
        suppressUntil = 0L;
        if (view != null && windowManager != null) {
            try {
                windowManager.removeView(view);
            } catch (Exception ignored) {
            }
        }
        view = null;
        blockerView = null;
        pillView = null;
        labelView = null;
        windowParams = null;
    }

    private static void takeoverNow(String reason) {
        if (!visible && owners.isEmpty()) return;
        visible = false;
        List<InterruptListener> callbacks = new ArrayList<>(owners.values());
        owners.clear();
        hideNow();
        Log.i(TAG, "Takeover: " + reason);
        for (InterruptListener callback : callbacks) {
            try {
                callback.onControlInterrupted(reason);
            } catch (Exception error) {
                Log.w(TAG, "Stop action failed", error);
            }
        }
        if (service != null) {
            try {
                Toast.makeText(service, R.string.agent_control_stopped,
                        Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {
            }
        }
    }

    private static String currentPackage() {
        if (service == null) return null;
        try {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root != null) {
                CharSequence pkg = root.getPackageName();
                root.recycle();
                if (pkg != null) return pkg.toString();
            }
        } catch (Exception ignored) {
        }
        CreamAccessibilityService.Snapshot snapshot = service.getLastSnapshot();
        return snapshot == null ? null : snapshot.packageName;
    }

    private static boolean isIme(String pkg) {
        if (service == null) return false;
        try {
            String ime = Settings.Secure.getString(service.getContentResolver(),
                    Settings.Secure.DEFAULT_INPUT_METHOD);
            if (ime == null) return false;
            int slash = ime.indexOf('/');
            String id = slash > 0 ? ime.substring(0, slash) : ime;
            return id.equals(pkg);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String packageOf(AccessibilityEvent event) {
        CharSequence pkg = event == null ? null : event.getPackageName();
        return pkg == null ? null : pkg.toString();
    }

    private static int statusBarHeight() {
        if (service == null) return dp(28);
        int id = service.getResources().getIdentifier(
                "status_bar_height", "dimen", "android");
        return id > 0 ? service.getResources().getDimensionPixelSize(id) : dp(28);
    }

    private static int dp(int value) {
        if (service == null) return value * 2;
        return Math.round(value * service.getResources().getDisplayMetrics().density);
    }
}
