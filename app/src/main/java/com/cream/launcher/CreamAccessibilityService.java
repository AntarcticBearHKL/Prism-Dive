package com.cream.launcher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The screen bridge for the agent. It exposes a compact accessibility tree with
 * stable element ids and performs element/coordinate actions on request.
 */
public final class CreamAccessibilityService extends AccessibilityService {
    private static volatile CreamAccessibilityService instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<String> inputMethodPackages = new HashSet<>();
    private volatile Snapshot lastSnapshot;
    private int snapshotCounter;
    private volatile int eventRevision;
    private int gesturePassToken;

    public static CreamAccessibilityService get() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
                    if (info != null && info.getPackageName() != null) {
                        inputMethodPackages.add(info.getPackageName());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        AgentControlOverlay.attach(this);
        LiveAnnotationOverlay.attach(this);
        LiveThoughtOverlay.attach(this);
        AgentLauncherOverlay.attach(this);
        LiveHudOverlay.attach(this);
        LiveAgentSession.onAccessibilityConnected();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            eventRevision++;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null) {
                String name = pkg.toString();
                boolean ignore = name.isEmpty() || inputMethodPackages.contains(name);
                if (!ignore) {
                    try {
                        NotificationCenter.getInstance(getApplicationContext())
                                .noteForegroundPackage(name);
                    } catch (Throwable ignored) {
                    }
                    try {
                        AgentLauncherOverlay.onForegroundPackage(name);
                    } catch (Throwable ignored) {
                    }
                    try {
                        LiveHudOverlay.onForegroundPackage(name);
                    } catch (Throwable ignored) {
                    }
                    try {
                        LiveAgentSession.onForegroundPackageChanged(name);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } else if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
            CharSequence pkg = event.getPackageName();
            String name = pkg == null ? "" : pkg.toString();
            if (!name.isEmpty() && !name.equals(getPackageName())) {
                try {
                    LiveAgentSession.onHumanTouch(name);
                } catch (Throwable ignored) {
                }
            }
        }
        AgentControlOverlay.onAccessibilityEvent(event);
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        try {
            LiveHudOverlay.onConfigurationChanged();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        AgentControlOverlay.detach();
        LiveHudOverlay.detach();
        LiveAnnotationOverlay.detach();
        LiveThoughtOverlay.detach();
        AgentLauncherOverlay.detach();
        try {
            LiveAgentSession.onAccessibilityDisconnected(getApplicationContext());
        } catch (Throwable ignored) {
        }
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        AgentControlOverlay.detach();
        LiveHudOverlay.detach();
        LiveAnnotationOverlay.detach();
        LiveThoughtOverlay.detach();
        AgentLauncherOverlay.detach();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public Snapshot getLastSnapshot() {
        return lastSnapshot;
    }

    public <T> T callOnMain(Callable<T> task, long timeoutMs) {
        if (task == null) return null;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return task.call();
            } catch (Exception error) {
                throw new RuntimeException(error);
            }
        }
        final AtomicReference<T> value = new AtomicReference<>();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                value.set(task.call());
            } catch (Throwable failure) {
                error.set(failure);
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(Math.max(500L, timeoutMs), TimeUnit.MILLISECONDS)) {
                throw new RuntimeException("screen operation timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("screen operation interrupted");
        }
        if (error.get() != null) {
            throw new RuntimeException(error.get());
        }
        return value.get();
    }

    public Snapshot snapshot(int maxNodes) {
        int limit = Math.max(40, Math.min(240, maxNodes));
        Snapshot snapshot = new Snapshot();
        snapshot.id = "s" + (++snapshotCounter);
        snapshot.revision = eventRevision;
        snapshot.width = getResources().getDisplayMetrics().widthPixels;
        snapshot.height = getResources().getDisplayMetrics().heightPixels;

        AccessibilityNodeInfo root = targetRoot();
        if (root == null) {
            snapshot.hidden = true;
            snapshot.outline = "SCREEN " + snapshot.width + "x" + snapshot.height
                    + "\n(no active window)";
            snapshot.outlineHash = snapshot.outline.hashCode();
            lastSnapshot = snapshot;
            return snapshot;
        }

        snapshot.packageName = clean(root.getPackageName() == null
                ? "" : root.getPackageName().toString());
        snapshot.appLabel = appLabel(snapshot.packageName);
        List<Entry> all = new ArrayList<>();
        int[] total = new int[1];
        walk(root, 0, -1, all, total);
        snapshot.nodesTotal = total[0];

        List<Integer> useful = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).useful) useful.add(i);
        }
        snapshot.nodesUseful = useful.size();

        boolean[] keep = new boolean[all.size()];
        if (useful.isEmpty()) {
            int count = Math.min(limit, all.size());
            for (int i = 0; i < count; i++) keep[i] = true;
        } else {
            List<Integer> ranked = new ArrayList<>(useful);
            ranked.sort((a, b) -> {
                int scoreA = all.get(a).score();
                int scoreB = all.get(b).score();
                if (scoreA != scoreB) return Integer.compare(scoreB, scoreA);
                return Integer.compare(a, b);
            });
            int take = Math.min(limit, ranked.size());
            for (int i = 0; i < take; i++) {
                int index = ranked.get(i);
                keep[index] = true;
                int parent = all.get(index).parent;
                int guard = 0;
                while (parent >= 0 && !keep[parent] && guard++ < 32) {
                    keep[parent] = true;
                    parent = all.get(parent).parent;
                }
            }
            int keptUseful = 0;
            for (int index : ranked) if (index < keep.length && keep[index]) keptUseful++;
            snapshot.elementsDropped = Math.max(0, snapshot.nodesUseful - keptUseful);
        }

        StringBuilder outline = new StringBuilder();
        outline.append("SCREEN ").append(snapshot.width).append('x').append(snapshot.height)
                .append(" · ").append(snapshot.packageName.isEmpty() ? "unknown" : snapshot.packageName)
                .append(" · ").append(snapshot.appLabel)
                .append(" · ").append(snapshot.nodesTotal).append(" nodes\n");

        int eid = 0;
        for (int i = 0; i < all.size(); i++) {
            if (!keep[i]) continue;
            Entry entry = all.get(i);
            eid++;
            String id = "e" + eid;
            Node node = new Node();
            node.eid = id;
            node.depth = entry.depth;
            node.role = entry.role;
            node.label = entry.label;
            node.viewId = entry.viewId;
            node.left = entry.bounds.left;
            node.top = entry.bounds.top;
            node.right = entry.bounds.right;
            node.bottom = entry.bounds.bottom;
            node.cx = entry.cx;
            node.cy = entry.cy;
            node.cxPixel = entry.cxPixel;
            node.cyPixel = entry.cyPixel;
            node.clickable = entry.clickable;
            node.longClickable = entry.longClickable;
            node.editable = entry.editable;
            node.scrollable = entry.scrollable;
            node.enabled = entry.enabled;
            node.password = entry.password;
            node.info = entry.info;
            snapshot.nodes.put(id, node);

            for (int d = 0; d < Math.min(12, entry.depth); d++) outline.append("  ");
            outline.append(id);
            if (entry.clickable || entry.longClickable) outline.append('*');
            if (entry.editable) outline.append('~');
            if (entry.scrollable) outline.append('%');
            if (entry.password) outline.append('!');
            outline.append('|').append(entry.role).append('|').append(entry.label)
                    .append('|').append('[').append(entry.cx).append(',').append(entry.cy).append(']');
            outline.append('\n');
        }
        if (snapshot.nodesUseful == 0) {
            outline.append("(no usable nodes; visual fallback may be needed)\n");
        }
        if (snapshot.elementsDropped > 0) {
            outline.append("… ").append(snapshot.elementsDropped).append(" low-priority nodes omitted\n");
        }
        snapshot.poorTree = snapshot.nodesUseful < 3;
        snapshot.outline = outline.toString().trim();
        snapshot.outlineHash = snapshot.outline.hashCode();
        lastSnapshot = snapshot;
        return snapshot;
    }

    private void walk(AccessibilityNodeInfo node, int depth, int parent,
                      List<Entry> all, int[] total) {
        if (node == null || all.size() >= 900) return;
        if (depth > 0 && !node.isVisibleToUser()) return;
        total[0]++;

        Entry entry = new Entry();
        entry.parent = parent;
        entry.depth = depth;
        entry.info = node;
        entry.role = role(node.getClassName());
        entry.clickable = node.isClickable();
        entry.longClickable = node.isLongClickable();
        entry.editable = node.isEditable();
        entry.scrollable = node.isScrollable();
        entry.enabled = node.isEnabled();
        entry.password = node.isPassword();
        entry.viewId = shortId(node.getViewIdResourceName());
        entry.label = label(node);
        entry.useful = !entry.label.isEmpty() || !entry.viewId.isEmpty()
                || entry.clickable || entry.longClickable || entry.editable || entry.scrollable;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        entry.bounds = bounds;
        entry.cxPixel = (bounds.left + bounds.right) / 2;
        entry.cyPixel = (bounds.top + bounds.bottom) / 2;
        entry.cx = norm(entry.cxPixel, getResources().getDisplayMetrics().widthPixels);
        entry.cy = norm(entry.cyPixel, getResources().getDisplayMetrics().heightPixels);
        all.add(entry);

        int index = all.size() - 1;
        int children = node.getChildCount();
        for (int i = 0; i < children && all.size() < 900; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
            } catch (RuntimeException ignored) {
            }
            if (child != null) walk(child, depth + 1, index, all, total);
        }
    }

    private static String label(AccessibilityNodeInfo node) {
        if (node.isPassword()) return "••••";
        String value = first(node.getText(), node.getContentDescription(), node.getHintText());
        if (value.isEmpty()) {
            String viewId = shortId(node.getViewIdResourceName());
            if (!viewId.isEmpty()) return "#" + viewId;
        }
        value = value.replace('\n', ' ').replace('\r', ' ').trim();
        if (value.length() > 120) value = value.substring(0, 120) + "…";
        return value;
    }

    private static String first(CharSequence... values) {
        for (CharSequence value : values) {
            if (value == null) continue;
            String text = value.toString().trim();
            if (!text.isEmpty()) return text;
        }
        return "";
    }

    private static String role(CharSequence className) {
        if (className == null) return "View";
        String value = className.toString();
        int dot = value.lastIndexOf('.');
        if (dot >= 0) value = value.substring(dot + 1);
        return value.isEmpty() ? "View" : value;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String shortId(String value) {
        if (value == null) return "";
        int slash = value.indexOf(":id/");
        if (slash >= 0) return value.substring(slash + 4);
        int slash2 = value.lastIndexOf('/');
        return slash2 >= 0 ? value.substring(slash2 + 1) : value;
    }

    private static int norm(int pixel, int size) {
        if (size <= 0) return 0;
        int value = Math.round(pixel * 1000f / size);
        return Math.max(0, Math.min(1000, value));
    }

    private String appLabel(String packageName) {
        if (packageName == null || packageName.isEmpty()) return "";
        try {
            PackageManager manager = getPackageManager();
            ApplicationInfo info = manager.getApplicationInfo(packageName, 0);
            CharSequence label = manager.getApplicationLabel(info);
            return label == null ? packageName : label.toString();
        } catch (Exception ignored) {
            return packageName;
        }
    }

    public boolean tapElement(String eid, boolean longPress) {
        AgentControlOverlay.suppress(3000L);
        Node node = node(eid);
        if (node == null) return false;
        if (!longPress) {
            AccessibilityNodeInfo clickable = clickable(node.info);
            if (clickable != null) {
                try {
                    if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                } catch (RuntimeException ignored) {
                }
            }
        } else {
            try {
                if (node.info.isLongClickable()
                        && node.info.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return dispatchTap(node.cxPixel, node.cyPixel, longPress ? 700L : 90L);
    }

    /** Returns null on success, or a short error message. */
    public String typeText(String eid, String text, boolean submit) {
        AgentControlOverlay.suppress(3000L);
        Node node = node(eid);
        if (node == null || node.info == null) return "unknown element " + eid;
        if (!node.editable) return "element is not editable";
        try {
            node.info.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            Bundle arguments = new Bundle();
            arguments.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (!node.info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
                return "could not set text; tap the field and retry";
            }
            if (submit) {
                if (!node.info.performAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
                    return "text set, but Enter was not accepted";
                }
            }
            return null;
        } catch (RuntimeException error) {
            return "text action failed";
        }
    }

    public boolean scroll(String direction, String eid) {
        AgentControlOverlay.suppress(3000L);
        String value = direction == null ? "" : direction.trim().toLowerCase(Locale.ROOT);
        Node node = eid == null || eid.isEmpty() ? null : node(eid);
        AccessibilityNodeInfo scrollable = node == null
                ? firstScrollable(getRootInActiveWindow()) : scrollable(node.info);
        if (scrollable != null) {
            boolean forward = value.equals("down") || value.equals("right");
            try {
                if (scrollable.performAction(forward
                        ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        int width = getResources().getDisplayMetrics().widthPixels;
        int height = getResources().getDisplayMetrics().heightPixels;
        int centerX = node == null ? width / 2 : node.cxPixel;
        int centerY = node == null ? height / 2 : node.cyPixel;
        int dx = 0;
        int dy = 0;
        switch (value) {
            case "up": dy = -height / 4; break;
            case "down": dy = height / 4; break;
            case "left": dx = -width / 4; break;
            case "right": dx = width / 4; break;
            default: return false;
        }
        return dispatchSwipe(centerX - dx, centerY - dy, centerX + dx, centerY + dy, 320L);
    }

    public boolean pressKey(String key) {
        AgentControlOverlay.suppress(3000L);
        String value = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
        switch (value) {
            case "back": return performGlobalAction(GLOBAL_ACTION_BACK);
            case "home": return performGlobalAction(GLOBAL_ACTION_HOME);
            case "recents": return performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "notifications": return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            case "lock": return performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
            default: return false;
        }
    }

    public boolean tapPoint(int x, int y) {
        AgentControlOverlay.suppress(3000L);
        int width = getResources().getDisplayMetrics().widthPixels;
        int height = getResources().getDisplayMetrics().heightPixels;
        return dispatchTap(clamp(x, 1000) * width / 1000f,
                clamp(y, 1000) * height / 1000f, 90L);
    }

    public boolean longPressPoint(int x, int y) {
        AgentControlOverlay.suppress(3000L);
        int width = getResources().getDisplayMetrics().widthPixels;
        int height = getResources().getDisplayMetrics().heightPixels;
        return dispatchTap(clamp(x, 1000) * width / 1000f,
                clamp(y, 1000) * height / 1000f, 680L);
    }

    /** Presses IME enter on an editable element from the current snapshot. */
    public String pressEnter(String eid) {
        AgentControlOverlay.suppress(3000L);
        Node node = node(eid);
        if (node == null || node.info == null) return "unknown element " + eid;
        if (!node.editable) return "element is not editable";
        try {
            if (!node.info.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
                return "Enter was not accepted";
            }
            return null;
        } catch (RuntimeException error) {
            return "Enter action failed";
        }
    }

    /**
     * Returns the accessibility root of the app the user is actually using.
     * When PRISM DIVE's own focusable accessibility overlay (the expanded HUD
     * or input panel) is the active accessibility window, the underlying
     * TYPE_APPLICATION window is used instead so screen reads, element ids and
     * foreground-package checks never mistake our HUD for the target app.
     */
    private AccessibilityNodeInfo targetRoot() {
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable ignored) {
        }
        String self = getPackageName();
        if (root != null) {
            CharSequence pkg = null;
            try {
                pkg = root.getPackageName();
            } catch (Throwable ignored) {
            }
            if (pkg != null && !self.contentEquals(pkg)) return root;
            // A real PRISM DIVE activity in front (launcher, quick chat, consent,
            // provider settings) is the genuine screen and must stay visible to
            // snapshots. Only the bare accessibility overlay (focusable HUD panel)
            // needs to look through to the app underneath.
            if (MainActivity.isShowing() || AgentOverlayActivity.isShowing()
                    || LiveStartActivity.isShowing() || ProviderSettingsActivity.isShowing()) {
                return root;
            }
        }
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo window : windows) {
                    if (window == null || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        continue;
                    }
                    AccessibilityNodeInfo candidate = null;
                    try {
                        candidate = window.getRoot();
                        if (candidate == null) continue;
                        CharSequence pkg = candidate.getPackageName();
                        if (pkg != null && !self.contentEquals(pkg)) return candidate;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return root;
    }

    /** Presses IME enter on whichever editable field currently has input focus. */
    public String pressEnterFocused() {
        AgentControlOverlay.suppress(3000L);
        try {
            AccessibilityNodeInfo root = targetRoot();
            if (root == null) return "no active window";
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused == null) return "no focused input";
            try {
                focused.refresh();
            } catch (RuntimeException ignored) {
            }
            if (!focused.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
                return "Enter was not accepted";
            }
            return null;
        } catch (RuntimeException error) {
            return "Enter action failed";
        }
    }

    /** Package of the active target window, read from the live root rather than a cached snapshot. */
    public String activePackage() {
        try {
            AccessibilityNodeInfo root = targetRoot();
            if (root != null) {
                CharSequence pkg = root.getPackageName();
                if (pkg != null) return pkg.toString();
            }
        } catch (Throwable ignored) {
        }
        Snapshot snapshot = lastSnapshot;
        return snapshot == null ? "" : snapshot.packageName;
    }

    /** Rebuilds a snapshot without replacing {@link #getLastSnapshot()} (for passive HUD polling). */
    public Snapshot peekSnapshot(int maxNodes) {
        Snapshot saved = lastSnapshot;
        Snapshot fresh = snapshot(maxNodes);
        lastSnapshot = saved;
        return fresh;
    }

    public boolean swipePoint(int startX, int startY, int endX, int endY, long durationMs) {
        AgentControlOverlay.suppress(3000L);
        int width = getResources().getDisplayMetrics().widthPixels;
        int height = getResources().getDisplayMetrics().heightPixels;
        return dispatchSwipe(
                clamp(startX, 1000) * width / 1000f,
                clamp(startY, 1000) * height / 1000f,
                clamp(endX, 1000) * width / 1000f,
                clamp(endY, 1000) * height / 1000f,
                Math.max(80L, Math.min(3000L, durationMs)));
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(max, value));
    }

    private boolean dispatchTap(float x, float y, long durationMs) {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, Math.max(50L, durationMs));
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke).build();
        return dispatchAgentGesture(gesture, durationMs);
    }

    private boolean dispatchSwipe(float startX, float startY, float endX, float endY,
                                  long durationMs) {
        Path path = new Path();
        path.moveTo(startX, startY);
        path.lineTo(endX, endY);
        long duration = Math.max(80L, durationMs);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, duration);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke).build();
        return dispatchAgentGesture(gesture, duration);
    }

    /**
     * The full-screen control overlay blocks user touches. A gesture injected
     * by the accessibility service must temporarily pass through that blocker,
     * then restore blocking as soon as the gesture ends.
     */
    private boolean dispatchAgentGesture(GestureDescription gesture, long durationMs) {
        if (!AgentControlOverlay.isActive()) {
            try {
                return dispatchGesture(gesture, null, null);
            } catch (RuntimeException error) {
                return false;
            }
        }
        final int token = ++gesturePassToken;
        AgentControlOverlay.setAgentGesturePassThrough(true);
        Runnable restore = () -> {
            if (gesturePassToken == token) {
                AgentControlOverlay.setAgentGesturePassThrough(false);
            }
        };
        mainHandler.postDelayed(() -> {
            if (gesturePassToken != token) {
                restore.run();
                return;
            }
            boolean started;
            try {
                started = dispatchGesture(gesture,
                        new AccessibilityService.GestureResultCallback() {
                            @Override
                            public void onCompleted(GestureDescription description) {
                                restore.run();
                            }

                            @Override
                            public void onCancelled(GestureDescription description) {
                                restore.run();
                            }
                        }, mainHandler);
            } catch (RuntimeException error) {
                started = false;
            }
            if (!started) restore.run();
        }, 48L);
        mainHandler.postDelayed(restore, 48L + Math.max(0L, durationMs) + 1500L);
        return true;
    }

    private AccessibilityNodeInfo clickable(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int i = 0; i < 5 && current != null; i++) {
            if (current.isClickable()) return current;
            current = current.getParent();
        }
        return null;
    }

    private AccessibilityNodeInfo scrollable(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int i = 0; i < 5 && current != null; i++) {
            if (current.isScrollable()) return current;
            current = current.getParent();
        }
        return null;
    }

    private AccessibilityNodeInfo firstScrollable(AccessibilityNodeInfo root) {
        if (root == null) return null;
        if (root.isScrollable()) return root;
        for (int i = 0; i < root.getChildCount(); i++) {
            AccessibilityNodeInfo child = root.getChild(i);
            AccessibilityNodeInfo found = firstScrollable(child);
            if (found != null) return found;
        }
        return null;
    }

    private Node node(String eid) {
        Snapshot snapshot = lastSnapshot;
        if (snapshot == null || eid == null) return null;
        return snapshot.nodes.get(eid);
    }

    /** Async screenshot callback used by the live screen stream. */
    public interface ScreenshotRequestCallback {
        void onSuccess(Bitmap bitmap);

        void onFailure(int failureCode);
    }

    /**
     * Requests one accessibility screenshot without MediaProjection and without
     * any system consent dialog. Callbacks run on {@code callbackExecutor}.
     * The platform enforces a 333ms minimum interval between screenshots.
     */
    public void requestScreenshot(Executor callbackExecutor, ScreenshotRequestCallback callback) {
        if (callback == null) return;
        final Executor executor = callbackExecutor != null
                ? callbackExecutor
                : command -> mainHandler.post(command);
        Runnable request = () -> {
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, executor, new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(ScreenshotResult result) {
                        Bitmap copy = null;
                        try {
                            HardwareBuffer buffer = result.getHardwareBuffer();
                            try {
                                Bitmap wrapped = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                                if (wrapped != null) {
                                    copy = wrapped.copy(Bitmap.Config.ARGB_8888, false);
                                }
                            } finally {
                                if (buffer != null) buffer.close();
                            }
                        } catch (Throwable failure) {
                            copy = null;
                        }
                        if (copy != null) callback.onSuccess(copy);
                        else callback.onFailure(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR);
                    }

                    @Override
                    public void onFailure(int failureCode) {
                        callback.onFailure(failureCode);
                    }
                });
            } catch (Throwable failure) {
                executor.execute(() -> callback.onFailure(
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR));
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) request.run();
        else mainHandler.post(request);
    }

    /** Captures a bitmap; the caller is responsible for compression and storage. */
    public Bitmap screenshot(long timeoutMs) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> bitmap = new AtomicReference<>();
        final AtomicReference<String> error = new AtomicReference<>();
        final ExecutorService callbackExecutor = Executors.newSingleThreadExecutor();
        try {
            mainHandler.post(() -> {
                try {
                    takeScreenshot(Display.DEFAULT_DISPLAY, callbackExecutor,
                            new TakeScreenshotCallback() {
                                @Override
                                public void onSuccess(ScreenshotResult result) {
                                    try {
                                        HardwareBuffer buffer = result.getHardwareBuffer();
                                        Bitmap wrapped = Bitmap.wrapHardwareBuffer(
                                                buffer, result.getColorSpace());
                                        if (wrapped != null) {
                                            bitmap.set(wrapped.copy(Bitmap.Config.ARGB_8888, false));
                                        }
                                        buffer.close();
                                    } catch (Throwable failure) {
                                        error.set("could not decode screenshot");
                                    } finally {
                                        latch.countDown();
                                    }
                                }

                                @Override
                                public void onFailure(int failureCode) {
                                    error.set("screenshot failed (" + failureCode + ")");
                                    latch.countDown();
                                }
                            });
                } catch (Throwable failure) {
                    error.set("could not request screenshot");
                    latch.countDown();
                }
            });
            if (!latch.await(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS)) {
                error.set("screenshot timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            error.set("screenshot interrupted");
        } finally {
            callbackExecutor.shutdown();
        }
        if (bitmap.get() == null && error.get() != null) {
            throw new RuntimeException(error.get());
        }
        return bitmap.get();
    }

    public static final class Snapshot {
        public String id = "";
        public int revision;
        public String packageName = "";
        public String appLabel = "";
        public int width;
        public int height;
        public int nodesTotal;
        public int nodesUseful;
        public int elementsDropped;
        public boolean hidden;
        public boolean poorTree;
        public String outline = "";
        public int outlineHash;
        public final Map<String, Node> nodes = new LinkedHashMap<>();
    }

    public static final class Node {
        public String eid = "";
        public int depth;
        public String role = "View";
        public String label = "";
        public String viewId = "";
        public int left;
        public int top;
        public int right;
        public int bottom;
        public int cx;
        public int cy;
        public int cxPixel;
        public int cyPixel;
        public boolean clickable;
        public boolean longClickable;
        public boolean editable;
        public boolean scrollable;
        public boolean enabled;
        public boolean password;
        public AccessibilityNodeInfo info;
    }

    private static final class Entry {
        int parent = -1;
        int depth;
        AccessibilityNodeInfo info;
        String role = "View";
        String label = "";
        String viewId = "";
        Rect bounds = new Rect();
        int cx;
        int cy;
        int cxPixel;
        int cyPixel;
        boolean clickable;
        boolean longClickable;
        boolean editable;
        boolean scrollable;
        boolean enabled;
        boolean password;
        boolean useful;

        int score() {
            int score = 0;
            if (clickable || longClickable || editable || scrollable) score += 4;
            if (!label.isEmpty()) score += 2;
            if (!viewId.isEmpty()) score += 1;
            return score;
        }
    }
}
