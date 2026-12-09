package com.cream.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Posts the trigger that lets the user hand a fresh system screenshot to the agent. */
final class ScreenshotNotifier {
    static final String EXTRA_SCREENSHOT_PATH = "cream_screenshot_path";
    private static final String CHANNEL = "screenshot_agent";
    private static final int NOTIFICATION_ID = 9101;

    private ScreenshotNotifier() {
    }

    static void notify(Context context, SystemScreenshotWatcher.Shot shot, boolean autoStarted) {
        if (shot == null || shot.path.isEmpty()) return;
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL, "截图 Agent", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("用户截图后，让 Agent 处理这张图");
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
        }

        Intent open = new Intent(context, MainActivity.class)
                .putExtra(EXTRA_SCREENSHOT_PATH, shot.path)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pending = PendingIntent.getActivity(
                context, NOTIFICATION_ID, open, flags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL)
                : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.ic_screenshot)
                .setContentTitle(autoStarted ? "Agent 正在处理截图" : "截图已捕获")
                .setContentText(autoStarted ? "点开查看处理进度" : "点一下，让 Agent 看看这张截图")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setStyle(new Notification.BigTextStyle()
                        .bigText(autoStarted
                                ? "Agent 已经拿到这张截图并开始处理，点开查看进度。"
                                : "点一下，让 Agent 看看这张截图并决定下一步。"));
        try {
            manager.notify(NOTIFICATION_ID, builder.build());
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS is not granted; the screenshot is still stored.
        }
    }
}
