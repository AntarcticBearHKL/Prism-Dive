package com.cream.launcher;

import android.app.Notification;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps the active notifications for the Agent tools. */
public final class AgentNotificationListener extends NotificationListenerService {
    public interface Listener {
        void onNotification(StatusBarNotification notification);

        default void onNotificationRemoved(StatusBarNotification notification, int reason) {
        }

        default void onNotificationsChanged() {
        }
    }

    private static final Map<String, StatusBarNotification> ACTIVE = new ConcurrentHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String EVENT_LOG = "notification_events.log";
    private static final long EVENT_LOG_LIMIT = 512L * 1024L;
    private static final Object LOG_LOCK = new Object();
    private static volatile AgentNotificationListener instance;
    private static volatile Listener listener;
    private static volatile StatusBarNotification latest;

    @Override
    public void onListenerConnected() {
        instance = this;
        ACTIVE.clear();
        StatusBarNotification[] active = getActiveNotifications();
        if (active != null) {
            for (StatusBarNotification notification : active) {
                if (notification == null) continue;
                if (getPackageName().equals(notification.getPackageName())) continue;
                ACTIVE.put(notification.getKey(), notification);
                if (isDisplayable(notification)) {
                    // Move anything already in the shade onto the home report
                    // the first time this listener sees it.
                    NotificationCenter.Item item =
                            NotificationCenter.getInstance(this).capture(notification);
                    if (item != null) NotificationAnalyzer.get(this).onCaptured(item);
                    cancelNotification(notification.getKey());
                }
                logEvent("snapshot", notification, -1);
            }
            latest = null;
            publishChanged();
        }
    }

    @Override
    public void onListenerDisconnected() {
        instance = null;
        ACTIVE.clear();
        publishChanged();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification notification) {
        if (notification == null) return;
        if (getPackageName().equals(notification.getPackageName())) return;
        logEvent("posted", notification, -1);
        ACTIVE.put(notification.getKey(), notification);
        if (isDisplayable(notification)) {
            // Move every displayable notification to the home report and
            // remove the shade copy immediately.
            NotificationCenter.Item item =
                    NotificationCenter.getInstance(this).capture(notification);
            if (item != null) NotificationAnalyzer.get(this).onCaptured(item);
            cancelNotification(notification.getKey());
        }
        publishChanged();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification notification) {
        if (notification == null) return;
        logEvent("removed", notification, -1);
        ACTIVE.remove(notification.getKey());
        publishChanged();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification notification,
                                      RankingMap rankingMap, int reason) {
        if (notification == null) return;
        logEvent("removed", notification, reason);
        ACTIVE.remove(notification.getKey());
        StatusBarNotification current = latest;
        if (current != null && current.getKey().equals(notification.getKey())) {
            latest = null;
            MAIN.post(() -> {
                Listener currentListener = listener;
                if (currentListener != null) {
                    currentListener.onNotificationRemoved(notification, reason);
                }
            });
        }
        publishChanged();
    }

    public static void setListener(Listener value) {
        listener = value;
    }

    public static StatusBarNotification latest() {
        return latest;
    }

    public static List<StatusBarNotification> active() {
        return new ArrayList<>(ACTIVE.values());
    }

    /** Everything the desktop is allowed to show, newest first. */
    public static List<StatusBarNotification> displayableActive() {
        List<StatusBarNotification> displayable = new ArrayList<>();
        for (StatusBarNotification notification : ACTIVE.values()) {
            if (isDisplayable(notification)) displayable.add(notification);
        }
        displayable.sort((a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));
        return displayable;
    }

    private static void publishChanged() {
        MAIN.post(() -> {
            Listener current = listener;
            if (current != null) current.onNotificationsChanged();
        });
    }

    /** Records exactly what the app sent, for inspecting merged notifications. */
    private void logEvent(String event, StatusBarNotification sbn, int reason) {
        if (sbn == null) return;
        try {
            JSONObject entry = new JSONObject();
            entry.put("time", System.currentTimeMillis());
            entry.put("event", event);
            entry.put("pkg", sbn.getPackageName());
            entry.put("id", sbn.getId());
            entry.put("tag", sbn.getTag() == null ? "" : sbn.getTag());
            entry.put("key", sbn.getKey());
            entry.put("postTime", sbn.getPostTime());
            entry.put("groupKey", sbn.getGroupKey() == null ? "" : sbn.getGroupKey());
            if (reason >= 0) entry.put("reason", reason);

            Notification notification = sbn.getNotification();
            if (notification != null) {
                entry.put("number", notification.number);
                entry.put("flags", notification.flags);
                entry.put("category", notification.category == null ? "" : notification.category);
                entry.put("channel", notification.getChannelId() == null
                        ? "" : notification.getChannelId());
                Bundle extras = notification.extras;
                if (extras != null) {
                    entry.put("title", textOf(extras.getCharSequence(Notification.EXTRA_TITLE)));
                    entry.put("text", textOf(extras.getCharSequence(Notification.EXTRA_TEXT)));
                    entry.put("bigText", textOf(
                            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)));
                    entry.put("subText", textOf(
                            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)));
                    entry.put("infoText", textOf(
                            extras.getCharSequence(Notification.EXTRA_INFO_TEXT)));

                    CharSequence[] lines = extras.getCharSequenceArray(
                            Notification.EXTRA_TEXT_LINES);
                    if (lines != null) {
                        JSONArray array = new JSONArray();
                        for (CharSequence line : lines) array.put(textOf(line));
                        entry.put("textLines", array);
                    }

                    Parcelable[] messages = extras.getParcelableArray(
                            Notification.EXTRA_MESSAGES);
                    if (messages != null) {
                        JSONArray array = new JSONArray();
                        for (Parcelable parcelable : messages) {
                            if (!(parcelable instanceof Bundle)) continue;
                            Bundle message = (Bundle) parcelable;
                            JSONObject item = new JSONObject();
                            item.put("sender", textOf(message.getCharSequence("sender")));
                            item.put("text", textOf(message.getCharSequence("text")));
                            item.put("time", message.getLong("time", 0L));
                            array.put(item);
                        }
                        entry.put("messages", array);
                    }

                    JSONObject fields = new JSONObject();
                    for (String key : extras.keySet()) {
                        Object value = extras.get(key);
                        if (value instanceof CharSequence || value instanceof Number
                                || value instanceof Boolean) {
                            fields.put(key, String.valueOf(value));
                        }
                    }
                    entry.put("extras", fields);
                }
            }

            String line = entry.toString() + "\n";
            synchronized (LOG_LOCK) {
                File log = new File(getFilesDir(), EVENT_LOG);
                if (log.length() > EVENT_LOG_LIMIT) {
                    File previous = new File(getFilesDir(), EVENT_LOG + ".1");
                    if (previous.exists()) previous.delete();
                    log.renameTo(previous);
                }
                try (FileOutputStream output = new FileOutputStream(log, true)) {
                    output.write(line.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) {
            // Logging must never interfere with notification delivery.
        }
    }

    private static String textOf(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }

    private static void publish(StatusBarNotification notification) {
        MAIN.post(() -> {
            Listener current = listener;
            if (current != null) current.onNotification(notification);
        });
    }

    private static boolean isDisplayable(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        if (notification == null) return false;
        if ((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0) return false;
        if ((notification.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return false;
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return false;
        Bundle extras = notification.extras;
        if (extras == null) return false;
        CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
        if ((title == null || title.length() == 0)
                && (text == null || text.length() == 0)) {
            title = extras.getCharSequence(Notification.EXTRA_TITLE_BIG);
            text = extras.getCharSequence(Notification.EXTRA_TEXT);
        }
        return (title != null && title.length() > 0)
                || (text != null && text.length() > 0);
    }

    public static boolean cancel(String key) {
        AgentNotificationListener service = instance;
        if (service == null) return false;
        service.cancelNotification(key);
        ACTIVE.remove(key);
        StatusBarNotification current = latest;
        if (current != null && current.getKey().equals(key)) latest = null;
        publishChanged();
        return true;
    }
}
