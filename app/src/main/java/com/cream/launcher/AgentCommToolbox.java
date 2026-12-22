package com.cream.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.RemoteInput;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.provider.Telephony;
import android.telephony.SmsManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Contacts, SMS, calls, calendar, reminders and notifications. */
final class AgentCommToolbox {
    private static final String CHANNEL = "cream_agent";
    private static final int MAX_ROWS = 20;

    private AgentCommToolbox() {
    }

    static AgentToolbox.Result run(Activity activity, String name, JSONObject args) {
        try {
            switch (name) {
                case "search_contacts": return contacts(activity, args);
                case "send_sms": return sendSms(activity, args);
                case "call": return call(activity, args);
                case "search_messages": return messages(activity, args);
                case "calendar_events": return calendarEvents(activity, args);
                case "calendar_edit": return calendarEdit(activity, args);
                case "list_notifications": return listNotifications(activity, args);
                case "notification_history": return notificationHistory(activity, args);
                case "notification_action": return notificationAction(activity, args);
                case "send_notification": return sendNotification(activity, args);
                default: return AgentToolbox.err("未知通信工具: " + name);
            }
        } catch (Exception error) {
            return AgentToolbox.err(error.getClass().getSimpleName() + ": " + message(error));
        }
    }

    private static AgentToolbox.Result contacts(Activity activity, JSONObject args) throws Exception {
        if (!ensure(activity, Manifest.permission.READ_CONTACTS)) {
            return AgentToolbox.err("需要通讯录权限，已弹出授权框；授权后重试");
        }
        String query = AgentToolbox.str(args, "query", "");
        int limit = Math.max(1, Math.min(50, args.optInt("limit", 20)));
        ContentResolver resolver = activity.getContentResolver();
        String selection = query.isEmpty() ? null
                : ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?";
        String[] selectionArgs = query.isEmpty() ? null : new String[]{"%" + query + "%"};
        Cursor cursor = resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                },
                selection, selectionArgs,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
        JSONArray array = new JSONArray();
        if (cursor != null) {
            try {
                while (cursor.moveToNext() && array.length() < limit) {
                    array.put(new JSONObject()
                            .put("name", cursor.getString(0))
                            .put("number", cursor.getString(1)));
                }
            } finally {
                cursor.close();
            }
        }
        return AgentToolbox.ok(array.length() + " 个联系人",
                new JSONObject().put("count", array.length()).put("contacts", array));
    }

    private static AgentToolbox.Result sendSms(Activity activity, JSONObject args) throws Exception {
        if (!ensure(activity, Manifest.permission.SEND_SMS)) {
            return AgentToolbox.err("需要发送短信权限，已弹出授权框；授权后重试");
        }
        String to = AgentToolbox.str(args, "to", "");
        String body = AgentToolbox.str(args, "body", "");
        if (to.isEmpty() || body.isEmpty()) return AgentToolbox.err("to 和 body 不能为空");
        if (!AgentToolbox.confirm(activity, "发送短信", "发送给 " + to + "？\n\n" + body)) {
            return AgentToolbox.err("用户取消");
        }
        SmsManager sms = SmsManager.getDefault();
        ArrayList<String> parts = sms.divideMessage(body);
        sms.sendMultipartTextMessage(to, null, parts, null, null);
        return AgentToolbox.ok("短信已发送",
                new JSONObject().put("to", to).put("parts", parts.size()));
    }

    private static AgentToolbox.Result call(Activity activity, JSONObject args) throws Exception {
        String to = AgentToolbox.str(args, "to", "");
        if (to.isEmpty()) return AgentToolbox.err("to 不能为空");
        if (!AgentToolbox.confirm(activity, "拨打电话", "拨打 " + to + "？")) {
            return AgentToolbox.err("用户取消");
        }
        Uri uri = Uri.parse("tel:" + Uri.encode(to));
        if (AgentToolbox.hasPermission(activity, Manifest.permission.CALL_PHONE)) {
            activity.startActivity(new Intent(Intent.ACTION_CALL, uri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return AgentToolbox.ok("正在拨打 " + to, new JSONObject().put("to", to));
        }
        AgentToolbox.requestPermission(activity, Manifest.permission.CALL_PHONE);
        activity.startActivity(new Intent(Intent.ACTION_DIAL, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        return AgentToolbox.err("没有直接拨号权限，已打开拨号盘；授权后可直接拨打");
    }

    private static AgentToolbox.Result messages(Activity activity, JSONObject args) throws Exception {
        if (!ensure(activity, Manifest.permission.READ_SMS)) {
            return AgentToolbox.err("需要读取短信权限，已弹出授权框；授权后重试");
        }
        String query = AgentToolbox.str(args, "query", "");
        String box = AgentToolbox.str(args, "box", "inbox");
        Uri uri = "sent".equals(box) ? Telephony.Sms.Sent.CONTENT_URI : Telephony.Sms.Inbox.CONTENT_URI;
        String selection = query.isEmpty() ? null : Telephony.Sms.BODY + " LIKE ?";
        String[] selectionArgs = query.isEmpty() ? null : new String[]{"%" + query + "%"};
        Cursor cursor = activity.getContentResolver().query(uri,
                new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE},
                selection, selectionArgs, Telephony.Sms.DATE + " DESC");
        JSONArray array = new JSONArray();
        if (cursor != null) {
            try {
                while (cursor.moveToNext() && array.length() < MAX_ROWS) {
                    array.put(new JSONObject()
                            .put("address", cursor.getString(0))
                            .put("body", cursor.getString(1))
                            .put("date", cursor.getLong(2)));
                }
            } finally {
                cursor.close();
            }
        }
        return AgentToolbox.ok(array.length() + " 条短信",
                new JSONObject().put("box", box).put("count", array.length())
                        .put("messages", array));
    }

    private static AgentToolbox.Result calendarEvents(Activity activity, JSONObject args) throws Exception {
        if (!ensure(activity, Manifest.permission.READ_CALENDAR)) {
            return AgentToolbox.err("需要读取日历权限，已弹出授权框；授权后重试");
        }
        long now = System.currentTimeMillis();
        long from = parseTime(AgentToolbox.str(args, "from", ""), now, false);
        long to = parseTime(AgentToolbox.str(args, "to", ""), from + 7L * 24 * 3600 * 1000, true);
        if (to < from) to = from + 24L * 3600 * 1000;
        String query = AgentToolbox.str(args, "query", "");
        String selection = "(" + CalendarContract.Events.DTSTART + " <= ? AND "
                + CalendarContract.Events.DTEND + " >= ?)";
        String[] selectionArgs = new String[]{String.valueOf(to), String.valueOf(from)};
        if (!query.isEmpty()) {
            selection += " AND " + CalendarContract.Events.TITLE + " LIKE ?";
            selectionArgs = new String[]{String.valueOf(to), String.valueOf(from), "%" + query + "%"};
        }
        Cursor cursor = activity.getContentResolver().query(
                CalendarContract.Events.CONTENT_URI,
                new String[]{
                        CalendarContract.Events._ID,
                        CalendarContract.Events.TITLE,
                        CalendarContract.Events.DTSTART,
                        CalendarContract.Events.DTEND,
                        CalendarContract.Events.EVENT_LOCATION,
                        CalendarContract.Events.ALL_DAY
                },
                selection, selectionArgs,
                CalendarContract.Events.DTSTART + " ASC");
        JSONArray array = new JSONArray();
        if (cursor != null) {
            try {
                while (cursor.moveToNext() && array.length() < MAX_ROWS) {
                    array.put(new JSONObject()
                            .put("id", cursor.getLong(0))
                            .put("title", cursor.getString(1))
                            .put("start", cursor.getLong(2))
                            .put("end", cursor.getLong(3))
                            .put("location", cursor.getString(4))
                            .put("all_day", cursor.getInt(5) == 1));
                }
            } finally {
                cursor.close();
            }
        }
        return AgentToolbox.ok(array.length() + " 个事件",
                new JSONObject().put("count", array.length()).put("events", array));
    }

    private static AgentToolbox.Result calendarEdit(Activity activity, JSONObject args) throws Exception {
        if (!ensure(activity, Manifest.permission.WRITE_CALENDAR)) {
            return AgentToolbox.err("需要写入日历权限，已弹出授权框；授权后重试");
        }
        String action = AgentToolbox.str(args, "action", "create");
        if (!AgentToolbox.confirm(activity, "日历操作", "确定要 " + action + " 日历事件吗？")) {
            return AgentToolbox.err("用户取消");
        }
        ContentResolver resolver = activity.getContentResolver();
        if ("delete".equals(action)) {
            long id = args.optLong("event_id", -1);
            if (id < 0) return AgentToolbox.err("event_id 不能为空");
            int count = resolver.delete(ContentUris.withAppendedId(
                    CalendarContract.Events.CONTENT_URI, id), null, null);
            return AgentToolbox.ok("已删除 " + count + " 个事件",
                    new JSONObject().put("deleted", count));
        }
        ContentValues values = new ContentValues();
        String title = AgentToolbox.str(args, "title", "");
        String start = AgentToolbox.str(args, "start", "");
        String end = AgentToolbox.str(args, "end", "");
        if (!title.isEmpty()) values.put(CalendarContract.Events.TITLE, title);
        if (!start.isEmpty()) values.put(CalendarContract.Events.DTSTART, parseTime(start,
                System.currentTimeMillis(), false));
        if (!end.isEmpty()) values.put(CalendarContract.Events.DTEND, parseTime(end,
                System.currentTimeMillis() + 3600_000, false));
        String location = AgentToolbox.str(args, "location", "");
        if (!location.isEmpty()) values.put(CalendarContract.Events.EVENT_LOCATION, location);
        String description = AgentToolbox.str(args, "description", "");
        if (!description.isEmpty()) values.put(CalendarContract.Events.DESCRIPTION, description);
        values.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
        if ("update".equals(action)) {
            long id = args.optLong("event_id", -1);
            if (id < 0) return AgentToolbox.err("event_id 不能为空");
            int count = resolver.update(ContentUris.withAppendedId(
                    CalendarContract.Events.CONTENT_URI, id), values, null, null);
            return AgentToolbox.ok("已更新 " + count + " 个事件",
                    new JSONObject().put("updated", count));
        }
        long calendarId = primaryCalendar(activity);
        if (calendarId < 0) return AgentToolbox.err("没有可写日历");
        values.put(CalendarContract.Events.CALENDAR_ID, calendarId);
        Uri uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values);
        return AgentToolbox.ok("已创建事件",
                new JSONObject().put("uri", uri == null ? "" : uri.toString()));
    }

    private static long primaryCalendar(Activity activity) {
        try (Cursor cursor = activity.getContentResolver().query(
                CalendarContract.Calendars.CONTENT_URI,
                new String[]{CalendarContract.Calendars._ID},
                CalendarContract.Calendars.VISIBLE + "=1",
                null,
                CalendarContract.Calendars.IS_PRIMARY + " DESC")) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getLong(0);
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static AgentToolbox.Result listNotifications(Activity activity, JSONObject args) throws Exception {
        if (!notificationAccess(activity)) {
            openNotificationAccess(activity);
            return AgentToolbox.err("需要通知使用权，已打开设置页；授权后重试");
        }
        boolean repliableOnly = "repliable".equals(AgentToolbox.str(args, "filter", "all"));
        JSONArray array = new JSONArray();
        for (android.service.notification.StatusBarNotification sbn
                : AgentNotificationListener.active()) {
            Notification notification = sbn.getNotification();
            boolean repliable = hasReplyAction(notification);
            if (repliableOnly && !repliable) continue;
            JSONObject item = new JSONObject()
                    .put("key", sbn.getKey())
                    .put("package", sbn.getPackageName())
                    .put("title", text(notification, Notification.EXTRA_TITLE))
                    .put("text", text(notification, Notification.EXTRA_TEXT))
                    .put("time", sbn.getPostTime())
                    .put("repliable", repliable)
                    .put("actions", notification.actions == null ? 0 : notification.actions.length);
            array.put(item);
            if (array.length() >= 50) break;
        }
        return AgentToolbox.ok(array.length() + " 条通知",
                new JSONObject().put("count", array.length()).put("notifications", array));
    }

    private static AgentToolbox.Result notificationHistory(Activity activity,
                                                             JSONObject args) throws Exception {
        String query = AgentToolbox.str(args, "query", "");
        String pkg = AgentToolbox.str(args, "package", "");
        int hours = Math.max(0, Math.min(24 * 365, args.optInt("hours", 24 * 7)));
        int limit = Math.max(1, Math.min(500, args.optInt("limit", 100)));
        long now = System.currentTimeMillis();
        long from = hours == 0 ? 0L : now - hours * 60L * 60L * 1000L;
        List<NotificationArchive.Row> rows = NotificationArchive.get(activity)
                .query(query, pkg, from, now, limit);
        SimpleDateFormat format = new SimpleDateFormat(
                "MM-dd HH:mm", Locale.ENGLISH);
        JSONArray array = new JSONArray();
        for (NotificationArchive.Row row : rows) {
            array.put(new JSONObject()
                    .put("app", row.app)
                    .put("package", row.packageName)
                    .put("title", row.title)
                    .put("body", row.body)
                    .put("category", row.category)
                    .put("number", row.number)
                    .put("post_time", row.postTime)
                    .put("post_time_text", format.format(new Date(row.postTime)))
                    .put("captured_at", row.capturedAt)
                    .put("key", row.key));
        }
        return AgentToolbox.ok(array.length() + " 条通知历史", new JSONObject()
                .put("from", from)
                .put("to", now)
                .put("count", array.length())
                .put("notifications", array));
    }

    private static AgentToolbox.Result notificationAction(Activity activity, JSONObject args) throws Exception {
        if (!notificationAccess(activity)) {
            openNotificationAccess(activity);
            return AgentToolbox.err("需要通知使用权，已打开设置页；授权后重试");
        }
        String key = AgentToolbox.str(args, "key", "");
        String action = AgentToolbox.str(args, "action", "dismiss");
        if (key.isEmpty()) return AgentToolbox.err("key 不能为空");
        android.service.notification.StatusBarNotification target = null;
        for (android.service.notification.StatusBarNotification sbn
                : AgentNotificationListener.active()) {
            if (key.equals(sbn.getKey())) {
                target = sbn;
                break;
            }
        }
        if (target == null) return AgentToolbox.err("通知已不存在");
        if ("dismiss".equals(action)) {
            AgentNotificationListener.cancel(key);
            return AgentToolbox.ok("已忽略通知", new JSONObject().put("key", key));
        }
        Notification notification = target.getNotification();
        if ("reply".equals(action)) {
            if (!AgentToolbox.confirm(activity, "回复通知", "确定要发送这条回复吗？")) {
                return AgentToolbox.err("用户取消");
            }
            String reply = AgentToolbox.str(args, "text", "");
            if (notification.actions != null) {
                for (Notification.Action item : notification.actions) {
                    RemoteInput[] inputs = item.getRemoteInputs();
                    if (inputs == null || inputs.length == 0 || item.actionIntent == null) continue;
                    Intent intent = new Intent();
                    android.os.Bundle results = new android.os.Bundle();
                    for (RemoteInput input : inputs) results.putCharSequence(input.getResultKey(), reply);
                    RemoteInput.addResultsToIntent(inputs, intent, results);
                    item.actionIntent.send(activity, 0, intent);
                    return AgentToolbox.ok("已回复通知", new JSONObject().put("key", key));
                }
            }
            return AgentToolbox.err("这条通知不支持回复");
        }
        if (notification.actions != null) {
            for (Notification.Action item : notification.actions) {
                if (item.actionIntent != null) {
                    item.actionIntent.send();
                    return AgentToolbox.ok("已执行通知 action",
                            new JSONObject().put("key", key).put("action", item.title));
                }
            }
        }
        return AgentToolbox.err("这条通知没有可执行 action");
    }

    private static AgentToolbox.Result sendNotification(Activity activity, JSONObject args) throws Exception {
        String title = AgentToolbox.str(args, "title", "");
        String body = AgentToolbox.str(args, "body", "");
        if (title.isEmpty() && body.isEmpty()) return AgentToolbox.err("title/body 不能为空");
        if (Build.VERSION.SDK_INT >= 33
                && !AgentToolbox.hasPermission(activity, Manifest.permission.POST_NOTIFICATIONS)) {
            AgentToolbox.requestPermission(activity, Manifest.permission.POST_NOTIFICATIONS);
            return AgentToolbox.err("需要通知权限，已弹出授权框；授权后重试");
        }
        NotificationManager manager = (NotificationManager) activity.getSystemService(
                Activity.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "桌面 Agent", NotificationManager.IMPORTANCE_DEFAULT));
        }
        Notification.Builder builder = new Notification.Builder(activity, CHANNEL)
                .setSmallIcon(R.drawable.ic_agent)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true);
        manager.notify((int) (System.currentTimeMillis() % 1_000_000), builder.build());
        return AgentToolbox.ok("通知已发送", new JSONObject().put("title", title));
    }

    private static boolean ensure(Activity activity, String permission) {
        if (AgentToolbox.hasPermission(activity, permission)) return true;
        AgentToolbox.requestPermission(activity, permission);
        return false;
    }

    private static boolean notificationAccess(Activity activity) {
        NotificationManager manager = (NotificationManager) activity.getSystemService(
                Activity.NOTIFICATION_SERVICE);
        return manager.isNotificationListenerAccessGranted(
                new android.content.ComponentName(activity, AgentNotificationListener.class));
    }

    private static void openNotificationAccess(Activity activity) {
        activity.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private static boolean hasReplyAction(Notification notification) {
        if (notification.actions == null) return false;
        for (Notification.Action action : notification.actions) {
            RemoteInput[] inputs = action.getRemoteInputs();
            if (inputs != null && inputs.length > 0 && action.actionIntent != null) return true;
        }
        return false;
    }

    private static String text(Notification notification, String key) {
        CharSequence value = notification.extras == null
                ? null : notification.extras.getCharSequence(key);
        return value == null ? "" : value.toString();
    }

    private static long parseTime(String value, long fallback, boolean endOfDay) {
        if (value == null || value.trim().isEmpty()) return fallback;
        String[] patterns = {
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd'T'HH:mm",
                "yyyy-MM-dd HH:mm",
                "yyyy-MM-dd"
        };
        for (String pattern : patterns) {
            try {
                SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.getDefault());
                format.setLenient(false);
                Date date = format.parse(value.trim());
                if (date == null) continue;
                if ("yyyy-MM-dd".equals(pattern)) {
                    Calendar calendar = Calendar.getInstance();
                    calendar.setTime(date);
                    if (endOfDay) {
                        calendar.set(Calendar.HOUR_OF_DAY, 23);
                        calendar.set(Calendar.MINUTE, 59);
                        calendar.set(Calendar.SECOND, 59);
                    }
                    return calendar.getTimeInMillis();
                }
                return date.getTime();
            } catch (Exception ignored) {
            }
        }
        return fallback;
    }

    private static String message(Throwable error) {
        return error.getMessage() == null ? "" : error.getMessage();
    }
}
