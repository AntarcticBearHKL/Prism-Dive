package com.cream.launcher;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Takes over the notification shade: one live notification per app + title.
 * The immediate version shows the merged source messages in chronological
 * order; once the analyzer has an insight, the same notification is replaced
 * with the model's judgment/expression.
 */
final class NotificationRelay {

    private static final String CHANNEL_ID = "cream_relay";
    private static final String CHANNEL_NAME = "PRISM DIVE 通知";
    private static final int RELAY_ID = 7301;
    private static volatile NotificationRelay instance;

    private final Context context;
    private final NotificationManager manager;
    private final Set<String> posted = Collections.synchronizedSet(new HashSet<>());

    private NotificationRelay(Context context) {
        this.context = context.getApplicationContext();
        this.manager = (NotificationManager) this.context.getSystemService(
                Context.NOTIFICATION_SERVICE);
        createChannel();
    }

    static synchronized NotificationRelay get(Context context) {
        if (instance == null) {
            instance = new NotificationRelay(context);
        }
        return instance;
    }

    void onCaptured(NotificationCenter.Item item) {
        if (item == null) return;
        String groupKey = NotificationInsights.groupKey(item.packageName, item.title);
        List<NotificationCenter.Item> items = groupItems(groupKey);
        if (items.isEmpty()) return;
        postRaw(groupKey, items, item);
    }

    void onInsight(NotificationInsights.Insight insight) {
        if (insight == null) return;
        String groupKey = insight.groupKey == null || insight.groupKey.isEmpty()
                ? NotificationInsights.groupKey(insight.packageName, insight.title)
                : insight.groupKey;
        List<NotificationCenter.Item> items = groupItems(groupKey);
        if (items.isEmpty()) {
            cancelGroup(groupKey);
            return;
        }
        NotificationCenter.Item latest = items.get(items.size() - 1);
        String head = insight.headline == null ? "" : insight.headline.trim();
        if (head.isEmpty() && insight.summary != null) head = insight.summary.trim();
        if (head.isEmpty()) {
            postRaw(groupKey, items, latest);
            return;
        }
        if (insight.needsAction && insight.actionHint != null
                && !insight.actionHint.trim().isEmpty()) {
            head = head + "\n下一步：" + insight.actionHint.trim();
        }
        String title = title(latest.packageName, latest.title, latest.appLabel,
                insight.appLabel);
        post(groupKey, title, head, latest.postTime);
    }

    void cancelIfEmpty(String packageName, String title) {
        String groupKey = NotificationInsights.groupKey(packageName, title);
        if (groupItems(groupKey).isEmpty()) cancelGroup(groupKey);
    }

    void cancelAll() {
        List<String> keys;
        synchronized (posted) {
            keys = new ArrayList<>(posted);
        }
        for (String key : keys) cancelGroup(key);
        if (manager == null) return;
        try {
            for (android.service.notification.StatusBarNotification sbn
                    : manager.getActiveNotifications()) {
                if (sbn.getId() != RELAY_ID) continue;
                String tag = sbn.getTag();
                if (tag != null && tag.startsWith("relay-")) {
                    manager.cancel(tag, RELAY_ID);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void postRaw(String groupKey, List<NotificationCenter.Item> items,
                         NotificationCenter.Item latest) {
        String title = title(latest.packageName, latest.title, latest.appLabel, "");
        String body = rawBody(items);
        post(groupKey, title, body, latest.postTime);
    }

    private String rawBody(List<NotificationCenter.Item> items) {
        SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.ENGLISH);
        int start = Math.max(0, items.size() - 10);
        StringBuilder text = new StringBuilder();
        if (start > 0) {
            text.append("… ").append(start).append(" 条更早\n");
        }
        for (int i = start; i < items.size(); i++) {
            NotificationCenter.Item item = items.get(i);
            String body = item.body == null ? "" : item.body.trim();
            if (body.isEmpty()) body = item.title == null ? "" : item.title.trim();
            body = body.replaceAll("\\s+", " ").trim();
            if (body.isEmpty()) continue;
            if (text.length() > 0 && !text.toString().endsWith("\n")) text.append('\n');
            text.append(clock.format(new Date(item.postTime)))
                    .append("  ").append(body);
        }
        return text.length() == 0 ? "收到一条通知" : text.toString();
    }

    private String title(String packageName, String rawTitle, String appLabel,
                         String fallbackApp) {
        String app = appLabel == null ? "" : appLabel.trim();
        if (app.isEmpty() && fallbackApp != null) app = fallbackApp.trim();
        String title = NotificationInsights.normalizeTitle(rawTitle);
        if (app.isEmpty()) return title.isEmpty() ? "通知" : title;
        if (title.isEmpty()) return app;
        return app + " · " + title;
    }

    private List<NotificationCenter.Item> groupItems(String groupKey) {
        List<NotificationCenter.Item> items = new ArrayList<>();
        for (NotificationCenter.Item item : NotificationCenter.getInstance(context).list()) {
            if (groupKey.equals(NotificationInsights.groupKey(
                    item.packageName, item.title))) {
                items.add(item);
            }
        }
        items.sort((a, b) -> Long.compare(a.postTime, b.postTime));
        return items;
    }

    private void post(String groupKey, String title, String body, long when) {
        if (manager == null) return;
        try {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            Intent launch = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent content = PendingIntent.getActivity(context,
                    groupKey.hashCode(), launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String preview = body.split("\n", 2)[0];
            Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_agent)
                    .setContentTitle(title)
                    .setContentText(preview)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setContentIntent(content)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(true)
                    .setWhen(when > 0L ? when : System.currentTimeMillis())
                    .setCategory(Notification.CATEGORY_MESSAGE);
            manager.notify(tag(groupKey), RELAY_ID, builder.build());
            posted.add(groupKey);
        } catch (Exception ignored) {
        }
    }

    private void cancelGroup(String groupKey) {
        if (manager == null || groupKey == null) return;
        try {
            manager.cancel(tag(groupKey), RELAY_ID);
        } catch (Exception ignored) {
        }
        posted.remove(groupKey);
    }

    private static String tag(String groupKey) {
        return "relay-" + Integer.toHexString(groupKey == null ? 0 : groupKey.hashCode());
    }

    private void createChannel() {
        if (manager == null) return;
        try {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("PRISM DIVE 整合与替换后的通知");
            manager.createNotificationChannel(channel);
        } catch (Exception ignored) {
        }
    }
}
