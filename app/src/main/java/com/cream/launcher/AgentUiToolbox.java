package com.cream.launcher;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/** Screen interaction tools: accessibility tree, element actions, and coordinate fallback. */
final class AgentUiToolbox {
    private AgentUiToolbox() {
    }

    static AgentToolbox.Result run(Activity activity, String name, JSONObject args) {
        if ("open_accessibility_settings".equals(name)) {
            return openAccessibilitySettings(activity);
        }
        if ("latest_screenshot".equals(name)) {
            return latestSystemScreenshot(activity);
        }
        CreamAccessibilityService service = CreamAccessibilityService.get();
        if (service == null) {
            return AgentToolbox.err("Accessibility service is not enabled. "
                    + "Open Settings > Accessibility > Cream Launcher, enable it, then retry. "
                    + "You can call open_accessibility_settings first.");
        }
        try {
            switch (name) {
                case "observe_screen":
                    return observeScreen(service, args);
                case "capture_screenshot":
                    return captureScreenshot(activity, service);
                case "wait_for_text":
                    return waitForText(service, args);
                case "tap_element":
                    return tapElement(service, args, false);
                case "long_press_element":
                    return tapElement(service, args, true);
                case "type_text":
                    return typeText(service, args);
                case "scroll":
                    return scroll(service, args);
                case "press_key":
                    return pressKey(service, args);
                case "tap_point":
                    return tapPoint(service, args);
                case "swipe_point":
                    return swipePoint(service, args);
                default:
                    return AgentToolbox.err("Unknown screen tool: " + name);
            }
        } catch (Throwable error) {
            return AgentToolbox.err(message(error));
        }
    }

    private static AgentToolbox.Result observeScreen(CreamAccessibilityService service,
                                                    JSONObject args) throws Exception {
        int maxNodes = maxNodes(args);
        CreamAccessibilityService.Snapshot snapshot = service.callOnMain(
                () -> service.snapshot(maxNodes), 6000);
        JSONObject data = snapshotJson(snapshot);
        return AgentToolbox.ok("Screen: " + snapshot.packageName
                + " · " + snapshot.nodesTotal + " nodes", data);
    }

    private static AgentToolbox.Result latestSystemScreenshot(Activity activity) {
        SystemScreenshotWatcher.Shot shot = SystemScreenshotWatcher.latest(activity);
        if (shot == null) {
            try {
                Thread.sleep(500L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            shot = SystemScreenshotWatcher.latest(activity);
        }
        if (shot == null) {
            return AgentToolbox.err("还没有可用的系统截图。请先按系统截图键截一张，再让我读取。");
        }
        try {
            JSONObject data = new JSONObject()
                    .put("path", shot.path)
                    .put("name", shot.name)
                    .put("width", shot.width)
                    .put("height", shot.height)
                    .put("bytes", shot.bytes)
                    .put("mime", shot.mime)
                    .put("time", shot.time);
            return AgentToolbox.ok("已读取系统截图 " + shot.name, data);
        } catch (Exception error) {
            return AgentToolbox.err("无法读取系统截图: " + error.getMessage());
        }
    }

    private static AgentToolbox.Result captureScreenshot(Activity activity,
                                                         CreamAccessibilityService service) throws Exception {
        Bitmap bitmap = service.screenshot(6000);
        if (bitmap == null) return AgentToolbox.err("Screenshot unavailable");
        File dir = new File(activity.getCacheDir(), "agent-screens");
        if (!dir.exists() && !dir.mkdirs()) {
            return AgentToolbox.err("Could not create screenshot directory");
        }
        File file = new File(dir, "screen-" + System.currentTimeMillis() + ".png");
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        FileOutputStream output = null;
        try {
            output = new FileOutputStream(file);
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                return AgentToolbox.err("Could not encode screenshot");
            }
            output.flush();
        } finally {
            if (output != null) {
                try {
                    output.close();
                } catch (Exception ignored) {
                }
            }
            bitmap.recycle();
        }
        JSONObject data = new JSONObject()
                .put("path", file.getAbsolutePath())
                .put("width", width)
                .put("height", height)
                .put("bytes", file.length());
        return AgentToolbox.ok("Saved screenshot " + file.getName(), data);
    }

    private static AgentToolbox.Result waitForText(CreamAccessibilityService service,
                                                   JSONObject args) throws Exception {
        String needle = AgentToolbox.str(args, "text", "").trim();
        if (needle.isEmpty()) return AgentToolbox.err("text is required");
        long timeout = Math.max(500L, Math.min(30_000L, args.optLong("timeout_ms", 8_000L)));
        int maxNodes = maxNodes(args);
        String query = needle.toLowerCase(Locale.ROOT);
        long deadline = System.currentTimeMillis() + timeout;
        CreamAccessibilityService.Snapshot last = null;
        while (System.currentTimeMillis() <= deadline) {
            last = service.callOnMain(() -> service.snapshot(maxNodes), 6000);
            for (CreamAccessibilityService.Node node : last.nodes.values()) {
                String label = node.label == null ? "" : node.label.toLowerCase(Locale.ROOT);
                if (!label.isEmpty() && label.contains(query)) {
                    JSONObject data = snapshotJson(last);
                    data.put("eid", node.eid);
                    data.put("text", node.label);
                    return AgentToolbox.ok("Found " + node.eid + " · " + node.label, data);
                }
            }
            Thread.sleep(250L);
        }
        JSONObject data = last == null ? new JSONObject() : snapshotJson(last);
        data.put("found", false);
        AgentToolbox.Result result = AgentToolbox.err("Timed out waiting for: " + needle);
        result.content = data.toString();
        return result;
    }

    private static AgentToolbox.Result tapElement(CreamAccessibilityService service,
                                                  JSONObject args, boolean longPress) throws Exception {
        String eid = AgentToolbox.str(args, "eid", "").trim();
        if (eid.isEmpty()) return AgentToolbox.err("eid is required");
        CreamAccessibilityService.Snapshot before = service.getLastSnapshot();
        boolean ok = service.callOnMain(() -> service.tapElement(eid, longPress), 4000);
        return afterAction(service, before, ok,
                ok ? (longPress ? "Long-pressed " : "Tapped ") + eid
                        : "Could not act on " + eid,
                maxNodes(args), longPress ? 500L : 300L);
    }

    private static AgentToolbox.Result typeText(CreamAccessibilityService service,
                                                JSONObject args) throws Exception {
        String eid = AgentToolbox.str(args, "eid", "").trim();
        String text = AgentToolbox.str(args, "text", "");
        boolean submit = AgentToolbox.bool(args, "submit", false);
        if (eid.isEmpty()) return AgentToolbox.err("eid is required");
        CreamAccessibilityService.Snapshot before = service.getLastSnapshot();
        String error = service.callOnMain(
                () -> service.typeText(eid, text, submit), 4000);
        if (error != null) {
            return AgentToolbox.err(error);
        }
        return afterAction(service, before, true,
                submit ? "Typed and submitted in " + eid : "Typed in " + eid,
                maxNodes(args), 350L);
    }

    private static AgentToolbox.Result scroll(CreamAccessibilityService service,
                                              JSONObject args) throws Exception {
        String direction = AgentToolbox.str(args, "direction", "").trim();
        String eid = AgentToolbox.str(args, "eid", "").trim();
        if (direction.isEmpty()) return AgentToolbox.err("direction is required");
        CreamAccessibilityService.Snapshot before = service.getLastSnapshot();
        boolean ok = service.callOnMain(() -> service.scroll(direction, eid), 4000);
        return afterAction(service, before, ok,
                ok ? "Scrolled " + direction : "Could not scroll " + direction,
                maxNodes(args), 400L);
    }

    private static AgentToolbox.Result pressKey(CreamAccessibilityService service,
                                                JSONObject args) throws Exception {
        String key = AgentToolbox.str(args, "key", "").trim();
        if (key.isEmpty()) return AgentToolbox.err("key is required");
        CreamAccessibilityService.Snapshot before = service.getLastSnapshot();
        boolean ok = service.callOnMain(() -> service.pressKey(key), 3000);
        return afterAction(service, before, ok,
                ok ? "Pressed " + key : "Could not press " + key,
                maxNodes(args), 350L);
    }

    private static AgentToolbox.Result tapPoint(CreamAccessibilityService service,
                                                JSONObject args) throws Exception {
        int x = args == null ? -1 : args.optInt("x", -1);
        int y = args == null ? -1 : args.optInt("y", -1);
        if (x < 0 || y < 0) return AgentToolbox.err("x and y are required (0-1000)");
        CreamAccessibilityService.Snapshot before = service.getLastSnapshot();
        boolean ok = service.callOnMain(() -> service.tapPoint(x, y), 3000);
        return afterAction(service, before, ok,
                ok ? "Tapped " + x + "," + y : "Could not tap " + x + "," + y,
                maxNodes(args), 300L);
    }

    private static AgentToolbox.Result swipePoint(CreamAccessibilityService service,
                                                  JSONObject args) throws Exception {
        int startX = args == null ? -1 : args.optInt("start_x", -1);
        int startY = args == null ? -1 : args.optInt("start_y", -1);
        int endX = args == null ? -1 : args.optInt("end_x", -1);
        int endY = args == null ? -1 : args.optInt("end_y", -1);
        if (startX < 0 || startY < 0 || endX < 0 || endY < 0) {
            return AgentToolbox.err("start_x, start_y, end_x and end_y are required (0-1000)");
        }
        long duration = args.optLong("duration_ms", 300L);
        CreamAccessibilityService.Snapshot before = service.getLastSnapshot();
        boolean ok = service.callOnMain(
                () -> service.swipePoint(startX, startY, endX, endY, duration), 4000);
        return afterAction(service, before, ok,
                ok ? "Swiped " + startX + "," + startY + " → " + endX + "," + endY
                        : "Could not swipe",
                maxNodes(args), 450L);
    }

    private static AgentToolbox.Result afterAction(CreamAccessibilityService service,
                                                   CreamAccessibilityService.Snapshot before,
                                                   boolean ok, String message,
                                                   int maxNodes, long settleMs) throws Exception {
        Thread.sleep(settleMs);
        CreamAccessibilityService.Snapshot after = service.callOnMain(
                () -> service.snapshot(maxNodes), 6000);
        AgentControlOverlay.notePackage(after.packageName);
        JSONObject data = snapshotJson(after);
        data.put("ok", ok);
        data.put("message", message);
        data.put("screen_changed", before == null || before.outlineHash != after.outlineHash);
        AgentToolbox.Result result = ok
                ? AgentToolbox.ok(message, data)
                : AgentToolbox.err(message);
        if (!ok) result.content = data.toString();
        return result;
    }

    private static JSONObject snapshotJson(CreamAccessibilityService.Snapshot snapshot)
            throws Exception {
        return new JSONObject()
                .put("snapshot_id", snapshot.id)
                .put("revision", snapshot.revision)
                .put("package", snapshot.packageName)
                .put("app", snapshot.appLabel)
                .put("width", snapshot.width)
                .put("height", snapshot.height)
                .put("nodes_total", snapshot.nodesTotal)
                .put("nodes_useful", snapshot.nodesUseful)
                .put("elements_dropped", snapshot.elementsDropped)
                .put("hidden", snapshot.hidden)
                .put("poor_tree", snapshot.poorTree)
                .put("outline", snapshot.outline);
    }

    private static AgentToolbox.Result openAccessibilitySettings(Activity activity) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
            return AgentToolbox.ok("Opened accessibility settings. "
                    + "Ask the user to enable Cream Launcher, then call observe_screen.",
                    new JSONObject().put("opened", true));
        } catch (Exception error) {
            return AgentToolbox.err("Could not open accessibility settings");
        }
    }

    private static int maxNodes(JSONObject args) {
        int value = args == null ? 120 : args.optInt("max_nodes", 120);
        return Math.max(40, Math.min(240, value));
    }

    private static String message(Throwable error) {
        if (error == null) return "Unknown screen failure";
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = error.getClass().getSimpleName();
        }
        return "Screen operation failed: " + message;
    }
}
