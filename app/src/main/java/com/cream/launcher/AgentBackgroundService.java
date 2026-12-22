package com.cream.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.lang.ref.WeakReference;

/**
 * Keeps the process and CPU alive while generative agent runs are working.
 * Screen lock no longer ends runs; it only makes screen-control tools fail
 * until the screen is unlocked.
 */
public final class AgentBackgroundService extends Service {
    private static final String TAG = "CreamBgAgent";
    private static final String CHANNEL_ID = "cream_agent_runtime";
    private static final int NOTIFICATION_ID = 8801;
    private static final String ACTION_STOP_ALL = "com.cream.launcher.AGENT_STOP_ALL";
    private static WeakReference<AgentBackgroundService> current;

    private PowerManager.WakeLock wakeLock;

    static void sync(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        AgentRuntime runtime = AgentRuntime.get(app);
        boolean active = runtime.hasActiveWork();
        AgentBackgroundService running = current == null ? null : current.get();
        if (!active) {
            if (running != null) {
                running.stopSelf();
            }
            return;
        }
        if (running != null) {
            running.updateNotification();
            return;
        }
        try {
            Intent intent = new Intent(app, AgentBackgroundService.class);
            app.startForegroundService(intent);
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to start background service", error);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        current = new WeakReference<>(this);
        createChannel();
        acquireWakeLock();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_ALL.equals(intent.getAction())) {
            AgentRuntime.get(this).stopAllByUser();
            stopSelf();
            return START_NOT_STICKY;
        }
        AgentRuntime runtime = AgentRuntime.get(this);
        if (!runtime.hasActiveWork()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification notification = buildNotification(runtime);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        acquireWakeLock();
        return START_STICKY;
    }

    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) return;
        try {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power == null) return;
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Cream:agent");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(10L * 60L * 1000L);
        } catch (Exception error) {
            Log.w(TAG, "Unable to acquire wake lock", error);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    private void updateNotification() {
        AgentRuntime runtime = AgentRuntime.get(this);
        if (!runtime.hasActiveWork()) {
            stopSelf();
            return;
        }
        NotificationManager manager =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(runtime));
        }
        acquireWakeLock();
    }

    private Notification buildNotification(AgentRuntime runtime) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent openPending = PendingIntent.getActivity(this, 8801, open, flags);

        Intent stop = new Intent(this, AgentBackgroundService.class).setAction(ACTION_STOP_ALL);
        PendingIntent stopPending = PendingIntent.getService(this, 8802, stop, flags);

        String summary = runtime.activeSummary();
        if (summary == null || summary.isEmpty()) summary = "Agent 正在后台运行";
        String text = summary + " · 锁屏仅暂停屏幕控制";
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_screenshot)
                .setContentTitle("PRISM DIVE Agent")
                .setContentText(text)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "全部停止", stopPending).build());
        return builder.build();
    }

    private void createChannel() {
        NotificationManager manager =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    "Agent 后台任务", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Agent 正在后台生成或执行任务");
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
        }
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        current = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
