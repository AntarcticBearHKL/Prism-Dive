package com.cream.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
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
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Floating "CREAM is controlling the screen" pill, drawn as an accessibility
 * overlay so it needs no SYSTEM_ALERT_WINDOW grant. Tapping the pill stops the
 * agent; touches or app switches from the user also stop it and hand control
 * back. The overlay is touchable only inside the pill; touches outside pass
 * through to the app underneath.
 */
final class AgentControlOverlay {
    private static final String TAG = "CreamControl";

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<Object, Runnable> owners = new LinkedHashMap<>();

    private static CreamAccessibilityService service;
    private static WindowManager windowManager;
    private static WindowManager.LayoutParams windowParams;
    private static View view;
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

    /** Registers a run that is allowed to stop the agent; shows the pill. */
    static void arm(Object owner, Runnable stop, String label) {
        if (owner == null || stop == null) return;
        main.post(() -> {
            if (service == null) return;
            boolean first = owners.isEmpty();
            owners.put(owner, stop);
            suppress(3000L);
            actionGeneration++;
            actionInFlight = true;
            setWatchOutside(false);
            if (first) {
                expectedPackage = null;
                controlPackage = currentPackage();
            }
            show(label);
        });
    }

    /** The tool that was driving the screen has returned; watch for user touches again. */
    static void finishAction(Object owner) {
        main.post(() -> {
            if (!owners.containsKey(owner)) return;
            final int generation = actionGeneration;
            main.postDelayed(() -> {
                if (!visible || generation != actionGeneration) return;
                actionInFlight = false;
                setWatchOutside(true);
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

    /** Called from the accessibility service for every event it receives. */
    static void onAccessibilityEvent(AccessibilityEvent event) {
        if (!visible || event == null) return;
        if (SystemClock.uptimeMillis() < suppressUntil) return;

        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
            takeoverNow("touch");
            return;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            String pkg = packageOf(event);
            if (pkg == null || isIme(pkg)) return;
            if (pkg.equals(expectedPackage)) {
                controlPackage = pkg;
                expectedPackage = null;
                return;
            }
            if (controlPackage == null) {
                controlPackage = pkg;
                return;
            }
            if (!pkg.equals(controlPackage)) takeoverNow("window:" + pkg);
            return;
        }
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            takeoverNow("input:" + packageOf(event));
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
            labelView = view.findViewById(R.id.agent_control_label);
            view.setOnClickListener(v -> takeoverNow("stop_button"));
            view.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                        && !actionInFlight) {
                    takeoverNow("touch_outside");
                }
                return false;
            });
            view.setContentDescription(service.getString(R.string.agent_control_hint));

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            if (!actionInFlight) {
                params.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            }
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.y = statusBarHeight() + dp(8);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            windowParams = params;
            try {
                windowManager.addView(view, params);
            } catch (Exception error) {
                Log.w(TAG, "Unable to add control overlay", error);
                view = null;
                labelView = null;
                return;
            }
            view.setAlpha(0f);
            view.animate().alpha(1f).setDuration(140L).start();
        }
        if (labelView != null) {
            labelView.setText(service.getString(R.string.agent_control_format, label));
        }
        visible = true;
        Log.i(TAG, "Show: " + label);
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
        labelView = null;
        windowParams = null;
    }

    private static void setWatchOutside(boolean enabled) {
        if (windowParams == null || view == null || windowManager == null) return;
        int flag = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        if (enabled) {
            windowParams.flags |= flag;
        } else {
            windowParams.flags &= ~flag;
        }
        try {
            windowManager.updateViewLayout(view, windowParams);
        } catch (Exception ignored) {
        }
    }

    private static void takeoverNow(String reason) {
        if (!visible && owners.isEmpty()) return;
        visible = false;
        List<Runnable> actions = new ArrayList<>(owners.values());
        owners.clear();
        hideNow();
        Log.i(TAG, "Takeover: " + reason);
        for (Runnable action : actions) {
            try {
                action.run();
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
        CharSequence pkg = event.getPackageName();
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
