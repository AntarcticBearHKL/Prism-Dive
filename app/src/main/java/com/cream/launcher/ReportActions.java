package com.cream.launcher;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Validation and deferred delivery for the buttons attached to a report. */
final class ReportActions {

    static final String OPEN_APP = "open_app";
    static final String DEFER = "defer";
    static final String ARCHIVE = "archive";
    static final String DISMISS = "dismiss";
    static final String REFERENCE = "reference";
    static final String OPEN_URL = "open_url";
    static final String COPY = "copy";
    static final String OPEN_CALENDAR = "open_calendar";
    static final String OPEN_TASKS = "open_tasks";
    static final String OPEN_TODAY = "open_today";
    static final String TODO = "todo";
    static final String REMINDER = "reminder";
    static final String MEMORY = "memory";
    static final String WANT = "want";
    static final String NONE = "none";

    static final String ACTION_DEFER = "com.cream.launcher.REPORT_DEFER";
    static final String EXTRA_REPORT_ID = "report_id";
    static final int MAX = 4;
    /** Agent buttons above the fixed Reply / Archive row. */
    static final int REPORT_MAX = 3;
    private static final String CHANNEL = "report_defer";
    private static final int CHANNEL_ID = 9300;

    private ReportActions() {
    }

    static boolean allowed(String function) {
        switch (function) {
            case OPEN_APP:
            case DEFER:
            case ARCHIVE:
            case DISMISS:
            case REFERENCE:
            case OPEN_URL:
            case COPY:
            case OPEN_CALENDAR:
            case OPEN_TASKS:
            case OPEN_TODAY:
            case TODO:
            case REMINDER:
            case MEMORY:
            case WANT:
            case NONE:
                return true;
            default:
                return false;
        }
    }

    static String defaultLabel(String function) {
        switch (function) {
            case OPEN_APP: return "OPEN APP";
            case DEFER: return "LATER";
            case ARCHIVE: return "ARCHIVE";
            case DISMISS: return "CLOSE";
            case REFERENCE: return "REFERENCE";
            case OPEN_URL: return "OPEN LINK";
            case COPY: return "COPY";
            case OPEN_CALENDAR: return "CALENDAR";
            case OPEN_TASKS: return "TASKS";
            case OPEN_TODAY: return "TODAY";
            case TODO: return "ADD TASK";
            case REMINDER: return "REMIND";
            case MEMORY: return "REMEMBER";
            case WANT: return "START";
            case NONE: return "GOT IT";
            default: return "ACTION";
        }
    }

    /** Cleans model-provided actions; keeps at most four and supplies defaults. */
    static JSONArray sanitize(JSONArray raw) {
        JSONArray clean = new JSONArray();
        Set<String> seen = new HashSet<>();
        if (raw != null) {
            for (int i = 0; i < raw.length() && clean.length() < MAX; i++) {
                JSONObject source = raw.optJSONObject(i);
                if (source == null) continue;
                String function = source.optString("function", "").trim()
                        .toLowerCase(Locale.ROOT);
                if (!allowed(function)) continue;
                String label = source.optString("label", "").trim()
                        .replace('\n', ' ');
                if (label.isEmpty()) label = defaultLabel(function);
                if (label.length() > 16) label = label.substring(0, 16);
                String key = function + "|" + label;
                if (!seen.add(key)) continue;
                JSONObject action = new JSONObject();
                try {
                    action.put("label", label);
                    action.put("function", function);
                    JSONObject args = source.optJSONObject("args");
                    if (args != null && args.length() > 0) {
                        action.put("args", args);
                    }
                    clean.put(action);
                } catch (Exception ignored) {
                }
            }
        }
        if (clean.length() == 0) return clean;
        return clean;
    }

    /**
     * Every card gets a way out. If the model did not think of a close-like
     * action, reserve the last slot for one; a card can be closed without
     * turning it into a task, reminder or memory.
     */
    /**
     * Buttons the agent may place above the fixed Reply / Archive row.
     * Archive, dismiss, defer and reply are owned by the report screen and
     * are never taken from the model. Maximum three.
     */
    static boolean isAgentReportFunction(String function) {
        if (function == null) return false;
        switch (function.trim().toLowerCase(Locale.ROOT)) {
            case OPEN_APP:
            case OPEN_URL:
            case COPY:
            case REFERENCE:
            case OPEN_CALENDAR:
            case OPEN_TASKS:
            case OPEN_TODAY:
            case TODO:
            case REMINDER:
            case MEMORY:
            case WANT:
                return true;
            default:
                return false;
        }
    }

    static JSONArray reportButtons(JSONArray raw) {
        JSONArray clean = new JSONArray();
        Set<String> seen = new HashSet<>();
        if (raw != null) {
            for (int i = 0; i < raw.length() && clean.length() < REPORT_MAX; i++) {
                JSONObject source = raw.optJSONObject(i);
                if (source == null) continue;
                String function = source.optString("function", "").trim()
                        .toLowerCase(Locale.ROOT);
                if (!isAgentReportFunction(function)) continue;
                String label = source.optString("label", "").trim()
                        .replace('\n', ' ');
                if (label.isEmpty()) label = defaultLabel(function);
                if (label.length() > 16) label = label.substring(0, 16);
                String key = function + "|" + label;
                if (!seen.add(key)) continue;
                try {
                    JSONObject action = new JSONObject();
                    action.put("label", label);
                    action.put("function", function);
                    JSONObject args = source.optJSONObject("args");
                    if (args != null && args.length() > 0) action.put("args", args);
                    clean.put(action);
                } catch (Exception ignored) {
                }
            }
        }
        return clean;
    }

    static JSONArray withClose(JSONArray raw) {
        JSONArray clean = sanitize(raw);
        for (int i = 0; i < clean.length(); i++) {
            JSONObject action = clean.optJSONObject(i);
            if (action == null) continue;
            String function = action.optString("function", "");
            if (ARCHIVE.equals(function) || DISMISS.equals(function)
                    || NONE.equals(function)) {
                return clean;
            }
        }
        JSONArray out = new JSONArray();
        int keep = Math.min(clean.length(), MAX - 1);
        for (int i = 0; i < keep; i++) {
            JSONObject action = clean.optJSONObject(i);
            if (action != null) out.put(action);
        }
        try {
            out.put(new JSONObject().put("label", "CLOSE")
                    .put("function", DISMISS));
        } catch (Exception ignored) {
        }
        return out;
    }

    static JSONArray defaults() {
        JSONArray actions = new JSONArray();
        try {
            actions.put(new JSONObject().put("label", "REFERENCE")
                    .put("function", REFERENCE));
            actions.put(new JSONObject().put("label", "ARCHIVE")
                    .put("function", ARCHIVE));
        } catch (Exception ignored) {
        }
        return actions;
    }

    static JSONArray actionsFor(AgentSurface surface) {
        if (surface == null) return new JSONArray();
        JSONArray raw = surface.payload.optJSONArray("actions");
        JSONArray clean = sanitize(raw);
        if (clean.length() > 0) return withClose(clean);
        if (AgentSurface.TYPE_REPORT.equals(surface.type)
                && !surface.id.startsWith(ProactiveEngine.PREFIX)) {
            return withClose(defaults());
        }
        return clean;
    }

    static String plainText(AgentSurface surface) {
        if (surface == null) return "";
        StringBuilder text = new StringBuilder();
        String markdown = surface.payload == null ? ""
                : surface.payload.optString("markdown", "").trim();
        if (!markdown.isEmpty()) {
            return ReportMarkdown.plainText(markdown);
        }
        if (surface.title != null && !surface.title.isEmpty()) {
            text.append(surface.title).append("\n\n");
        }
        JSONObject payload = surface.payload;
        String summary = payload.optString("summary", "").trim();
        if (!summary.isEmpty()) text.append(summary).append("\n\n");
        JSONArray bullets = payload.optJSONArray("bullets");
        if (bullets != null) {
            for (int i = 0; i < bullets.length(); i++) {
                String bullet = bullets.optString(i, "").trim();
                if (!bullet.isEmpty()) text.append("• ").append(bullet).append('\n');
            }
            if (bullets.length() > 0) text.append('\n');
        }
        JSONArray sections = payload.optJSONArray("sections");
        if (sections != null) {
            for (int i = 0; i < sections.length(); i++) {
                JSONObject section = sections.optJSONObject(i);
                if (section == null) continue;
                String heading = section.optString("heading", "").trim();
                String body = section.optString("text", "").trim();
                if (!heading.isEmpty()) text.append(heading).append('\n');
                if (!body.isEmpty()) text.append(body).append('\n');
                text.append('\n');
            }
        }
        return text.toString().trim();
    }

    static void scheduleDefer(Context context, AgentSurface surface, long at) {
        if (context == null || surface == null) return;
        long when = Math.max(System.currentTimeMillis() + 60_000L, at);
        AlarmManager manager = (AlarmManager) context.getSystemService(
                Context.ALARM_SERVICE);
        if (manager == null) return;
        Intent intent = new Intent(context, ProactiveReceiver.class)
                .setAction(ACTION_DEFER)
                .putExtra(EXTRA_REPORT_ID, surface.id);
        PendingIntent pending = PendingIntent.getBroadcast(context,
                surface.id.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pending);
    }

    static void restoreDeferred(Context context, String reportId) {
        if (context == null || reportId == null || reportId.isEmpty()) return;
        AgentSurfaceStore store = AgentSurfaceStore.getInstance(context);
        AgentSurface surface = store.get(reportId);
        if (surface == null || !AgentSurface.STATUS_DEFERRED.equals(surface.status)) {
            return;
        }
        surface.status = AgentSurface.STATUS_ACTIVE;
        surface.updatedAt = System.currentTimeMillis();
        store.put(surface);
        postReady(context, surface);
    }

    private static void postReady(Context context, AgentSurface surface) {
        NotificationManager manager = (NotificationManager) context.getSystemService(
                Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    "Report follow-up", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
        }
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(context,
                ("report:" + surface.id).hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL)
                : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.ic_screenshot)
                .setContentTitle("报告已准备好")
                .setContentText(surface.title)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_REMINDER);
        try {
            manager.notify(CHANNEL_ID + Math.abs(surface.id.hashCode() % 1000),
                    builder.build());
        } catch (SecurityException ignored) {
        }
    }
}
