package com.cream.launcher;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

/**
 * Foreground owner of the live session and its screen source. The default
 * source is the accessibility service's takeScreenshot stream (no system
 * consent dialog, no cast indicator); the legacy MediaProjection start path
 * remains available. Started from {@link LiveStartActivity} so the
 * microphone-typed foreground promotion happens while the app is in front.
 */
public final class LiveSessionService extends Service {
    private static final String TAG = "PrismLiveService";
    static final String ACTION_START = "com.cream.launcher.LIVE_START";
    static final String ACTION_START_ACCESSIBILITY = "com.cream.launcher.LIVE_START_ACCESSIBILITY";
    static final String ACTION_STOP = "com.cream.launcher.LIVE_STOP";
    static final String ACTION_OPEN = "com.cream.launcher.LIVE_OPEN_HUD";
    static final String EXTRA_RESULT_CODE = "projection_result_code";
    static final String EXTRA_RESULT_DATA = "projection_result_data";
    private static final String CHANNEL_ID = "prism_dive_live";
    private static final int NOTIFICATION_ID = 8827;

    private static volatile LiveSessionService current;

    private LiveScreenSource screenSource;
    private LiveAgentSession session;
    private PowerManager.WakeLock screenWakeLock;
    private boolean foregroundStarted;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private String lastNotifiedLabel = "";
    private String pendingNotifiedLabel = "";
    private long lastNotifyAt;
    private static final long NOTIFY_MIN_GAP_MS = 600L;
    private final Runnable deferredNotifyRunnable = () -> {
        if (!foregroundStarted) return;
        String label = pendingNotifiedLabel;
        if (label != null && !label.isEmpty()) notifyStatusNow(label);
    };

    static void start(Context context, int resultCode, Intent data) {
        if (context == null || data == null) return;
        try {
            Intent intent = new Intent(context, LiveSessionService.class)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_RESULT_CODE, resultCode)
                    .putExtra(EXTRA_RESULT_DATA, data);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to start live service", error);
            try {
                android.widget.Toast.makeText(context.getApplicationContext(),
                        "无法启动实时服务，请重试", android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
            LiveSessionService.showStartFailure(context, "无法启动实时服务");
        }
    }

    /** Starts live capture through the accessibility service, with no system consent dialog. */
    static void startAccessibility(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, LiveSessionService.class)
                    .setAction(ACTION_START_ACCESSIBILITY);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (Throwable error) {
            Log.w(TAG, "Unable to start accessibility live service", error);
            try {
                android.widget.Toast.makeText(context.getApplicationContext(),
                        "无法启动实时服务，请重试", android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
            LiveSessionService.showStartFailure(context, "无法启动实时服务");
        }
    }

    /** Asks the running service to shut down after the session already cleaned itself up. */
    static void stop(Context context) {
        if (context == null) return;
        try {
            context.stopService(new Intent(context, LiveSessionService.class));
        } catch (Throwable error) {
            Log.w(TAG, "Unable to stop live service", error);
        }
    }

    private static void showStartFailure(Context context, String message) {
        LiveAgentSession s = LiveAgentSession.current();
        if (s != null) s.failFromService(message);
    }

    static void updateStatus(String label) {
        LiveSessionService svc = current;
        if (svc == null) return;
        svc.scheduleStatus(label == null ? "" : label);
    }

    private void scheduleStatus(String label) {
        String target = label;
        long now = SystemClock.uptimeMillis();
        if (target.equals(lastNotifiedLabel) && now - lastNotifyAt < 1500L) return;
        if (lastNotifyAt > 0L && now - lastNotifyAt < NOTIFY_MIN_GAP_MS) {
            pendingNotifiedLabel = target;
            mainHandler.removeCallbacks(deferredNotifyRunnable);
            mainHandler.postDelayed(deferredNotifyRunnable, NOTIFY_MIN_GAP_MS - (now - lastNotifyAt));
            return;
        }
        notifyStatusNow(target);
    }

    private void notifyStatusNow(String label) {
        mainHandler.removeCallbacks(deferredNotifyRunnable);
        pendingNotifiedLabel = "";
        lastNotifiedLabel = label == null ? "" : label;
        lastNotifyAt = SystemClock.uptimeMillis();
        try {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification(label));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        current = this;
        createChannel();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String action = intent == null ? "" : (intent.getAction() == null ? "" : intent.getAction());
        if (ACTION_OPEN.equals(action)) {
            if (session != null && session.isRunning()) {
                LiveHudOverlay.expandFromNotification();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            LiveAgentSession s = LiveAgentSession.current();
            if (s != null && s == session) {
                s.stopByUser("notification_stop");
            } else {
                cleanup();
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        boolean accessibilityMode = ACTION_START_ACCESSIBILITY.equals(action);
        if (!accessibilityMode && !ACTION_START.equals(action)) {
            if (session == null || !session.isRunning()) {
                cleanup();
                stopSelf();
                return START_NOT_STICKY;
            }
            return START_NOT_STICKY;
        }
        int resultCode = accessibilityMode ? 0 : intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent resultData = accessibilityMode ? null : getIntentData(intent);
        if (!accessibilityMode && resultData == null) {
            LiveAgentSession s = LiveAgentSession.current();
            if (s != null) s.failFromService("录屏授权数据丢失，请重试");
            toast("录屏授权数据丢失，请重试");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!promoteForeground("正在启动实时接管…", !accessibilityMode)) {
            LiveAgentSession s = LiveAgentSession.current();
            if (s != null) s.failFromService("无法启动前台实时服务");
            toast("无法启动实时接管服务，请重试");
            stopSelf();
            return START_NOT_STICKY;
        }
        // Keep the display awake for the whole live session, not only while a turn
        // is running: the 30s system screen timeout would otherwise end capture.
        acquireScreenWakeLock();
        // If a previous live session survived a weird restart, end it cleanly first.
        LiveAgentSession old = LiveAgentSession.current();
        if (old != null && old.isRunning()) {
            old.forceStopForReplacement();
        }
        if (screenSource != null) {
            screenSource.stop();
            screenSource = null;
        }
        session = LiveAgentSession.ensure(this);
        screenSource = new LiveScreenSource(this, new LiveScreenSource.Listener() {
            @Override
            public void onFirstFrame(LiveScreenSource.Frame frame) {
                LiveAgentSession s = session;
                if (s != null) s.onScreenFrame(frame, true);
            }

            @Override
            public void onFrame(LiveScreenSource.Frame frame) {
                LiveAgentSession s = session;
                if (s != null) s.onScreenFrame(frame, false);
            }

            @Override
            public void onFormatChanged() {
                LiveAgentSession s = session;
                if (s != null) s.onDisplayFormatChanged();
            }

            @Override
            public void onStopped(String reason) {
                LiveAgentSession s = session;
                if (s != null) s.onScreenStopped(reason);
            }
        });
        AgentLauncherOverlay.onLiveSessionStarted();
        session.attachScreenSource(screenSource);
        session.begin();
        try {
            if (accessibilityMode) {
                screenSource.startAccessibility();
            } else {
                screenSource.start(resultCode, resultData);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Screen capture start failed", error);
            toast("无法开始看屏：" + shortMessage(error));
            session.failFromService("无法开始看屏：" + shortMessage(error));
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Nullable
    private static Intent getIntentData(Intent intent) {
        try {
            Object value = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            return value instanceof Intent ? (Intent) value : null;
        } catch (Throwable error) {
            return null;
        }
    }

    private boolean promoteForeground(String label, boolean projectionMode) {
        try {
            Notification notification = buildNotification(label);
            boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
            int baseType;
            if (projectionMode) {
                baseType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            } else if (Build.VERSION.SDK_INT >= 34) {
                baseType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            } else {
                baseType = 0;
            }
            int types = mic ? (baseType | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) : baseType;
            try {
                if (types == 0) startForeground(NOTIFICATION_ID, notification);
                else startForeground(NOTIFICATION_ID, notification, types);
            } catch (SecurityException micError) {
                if (!mic) throw micError;
                if (baseType == 0) startForeground(NOTIFICATION_ID, notification);
                else startForeground(NOTIFICATION_ID, notification, baseType);
            }
            foregroundStarted = true;
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Unable to promote live service", error);
            return false;
        }
    }

    private void acquireScreenWakeLock() {
        try {
            PowerManager.WakeLock held = screenWakeLock;
            if (held != null && held.isHeld()) return;
            PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (power == null) return;
            PowerManager.WakeLock lock = power.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "PrismDive:live-screen");
            lock.setReferenceCounted(false);
            lock.acquire();
            screenWakeLock = lock;
            Log.i(TAG, "screen wake lock acquired");
        } catch (Throwable error) {
            Log.w(TAG, "Unable to hold screen wake lock", error);
        }
    }

    private void releaseScreenWakeLock() {
        PowerManager.WakeLock lock = screenWakeLock;
        screenWakeLock = null;
        if (lock == null) return;
        try {
            if (lock.isHeld()) lock.release();
            Log.i(TAG, "screen wake lock released");
        } catch (Throwable error) {
            Log.w(TAG, "Unable to release screen wake lock", error);
        }
    }

    private Notification buildNotification(String label) {
        Intent open = new Intent(this, LiveSessionService.class).setAction(ACTION_OPEN);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent openPending = PendingIntent.getService(this, 8827, open, flags);
        Intent stop = new Intent(this, LiveSessionService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 8828, stop, flags);
        String state = label == null || label.isEmpty() ? "正在看屏" : label;
        LiveAgentConfig.Config cfg = LiveAgentConfig.resolve(this);
        String model = cfg.hasModel() ? cfg.modelLabel : "实时模型";
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_report_proactive)
                .setContentTitle("PRISM DIVE · 实时接管中")
                .setContentText("棱跃 · " + state + " · " + model)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPending).build())
                .build();
    }

    private void createChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                "PRISM DIVE 实时接管", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("棱跃正在实时看屏和执行操作时显示");
        channel.setSound(null, null);
        channel.enableVibration(false);
        manager.createNotificationChannel(channel);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (screenSource != null) screenSource.rebuild();
    }

    @Override
    public void onDestroy() {
        cleanup();
        current = null;
        super.onDestroy();
    }

    private void toast(String message) {
        try {
            android.widget.Toast.makeText(getApplicationContext(), message, android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    private void cleanup() {
        mainHandler.removeCallbacks(deferredNotifyRunnable);
        pendingNotifiedLabel = "";
        lastNotifiedLabel = "";
        lastNotifyAt = 0L;
        if (screenSource != null) {
            try {
                screenSource.stop();
            } catch (Throwable ignored) {
            }
            screenSource = null;
        }
        LiveAgentSession s = session;
        session = null;
        if (s != null) {
            s.onServiceDestroyed();
        }
        releaseScreenWakeLock();
        if (foregroundStarted) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Throwable ignored) {
            }
            foregroundStarted = false;
        }
        try {
            stopSelf();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static String shortMessage(Throwable error) {
        if (error == null) return "unknown";
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
        return message.length() > 80 ? message.substring(0, 80) : message;
    }
}
