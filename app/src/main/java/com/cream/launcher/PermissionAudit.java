package com.cream.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/** Every user-grantable access Cream's tools need, in one audit list. */
final class PermissionAudit {

    static final int KIND_RUNTIME = 0;
    static final int KIND_SETTINGS = 1;

    static final class Need {
        final String key;
        final String label;
        final String reason;
        final int kind;
        final String[] permissions;
        final Intent intent;

        Need(String key, String label, String reason, int kind,
             String[] permissions, Intent intent) {
            this.key = key;
            this.label = label;
            this.reason = reason;
            this.kind = kind;
            this.permissions = permissions;
            this.intent = intent;
        }
    }

    private PermissionAudit() {
    }

    static List<Need> missing(Context context) {
        List<Need> out = new ArrayList<>();
        addNotificationListener(context, out);
        addAccessibility(context, out);
        addRuntimeAll(context, out, "notifications", "通知权限",
                "提醒和本地通知", Manifest.permission.POST_NOTIFICATIONS);
        addRuntimeAll(context, out, "camera", "相机",
                "拍照、感知、手电筒", Manifest.permission.CAMERA);
        addRuntimeAll(context, out, "microphone", "麦克风",
                "语音输入", Manifest.permission.RECORD_AUDIO);
        addPhotos(context, out);
        addLocation(context, out);
        addRuntimeAll(context, out, "contacts", "通讯录",
                "搜索联系人", Manifest.permission.READ_CONTACTS);
        addRuntimeAll(context, out, "sms", "短信",
                "读取和发送短信",
                Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS);
        addRuntimeAll(context, out, "phone", "电话",
                "直接拨号", Manifest.permission.CALL_PHONE);
        addRuntimeAll(context, out, "calendar", "日历",
                "读取和编辑日历",
                Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
        addUsageAccess(context, out);
        addAllFiles(context, out);
        addWriteSettings(context, out);
        addDnd(context, out);
        addInstallUnknown(context, out);
        addExactAlarm(context, out);
        return out;
    }

    static void request(Activity activity, Need need) {
        if (need == null) return;
        if (need.kind == KIND_RUNTIME) {
            activity.requestPermissions(need.permissions, MainActivity.REQUEST_PERMISSION_AUDIT);
            return;
        }
        Intent intent = need.intent == null
                ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + activity.getPackageName()))
                : need.intent;
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            activity.startActivity(intent);
        } catch (Exception ignored) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + activity.getPackageName()))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignoredAgain) {
            }
        }
    }

    // ------------------------------------------------------------------
    // checks
    // ------------------------------------------------------------------

    private static void addRuntimeAll(Context context, List<Need> out, String key,
                                      String label, String reason, String... permissions) {
        if (allGranted(context, permissions)) return;
        out.add(new Need(key, label, reason, KIND_RUNTIME, permissions, null));
    }

    private static void addPhotos(Context context, List<Need> out) {
        if (Build.VERSION.SDK_INT < 33) return;
        if (granted(context, Manifest.permission.READ_MEDIA_IMAGES)
                || granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) {
            return;
        }
        out.add(new Need("photos", "照片", "照片库和图片分析", KIND_RUNTIME,
                new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED}, null));
    }

    private static void addLocation(Context context, List<Need> out) {
        if (granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
                || granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)) {
            return;
        }
        out.add(new Need("location", "位置", "天气和附近信息", KIND_RUNTIME,
                new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, null));
    }

    private static void addNotificationListener(Context context, List<Need> out) {
        NotificationManager manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        ComponentName listener = new ComponentName(context, AgentNotificationListener.class);
        boolean granted = manager != null
                && manager.isNotificationListenerAccessGranted(listener);
        if (granted) return;
        out.add(new Need("notification_listener", "通知访问",
                "通知报告、回复和通知操作", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
    }

    private static void addAccessibility(Context context, List<Need> out) {
        String enabled = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        String component = new ComponentName(context, CreamAccessibilityService.class)
                .flattenToString();
        if (enabled != null && enabled.contains(component)) return;
        out.add(new Need("accessibility", "屏幕控制",
                "观察和操作其他 App", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
    }

    private static void addUsageAccess(Context context, List<Need> out) {
        try {
            android.app.AppOpsManager ops = (android.app.AppOpsManager)
                    context.getSystemService(Context.APP_OPS_SERVICE);
            if (ops != null && ops.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), context.getPackageName())
                    == android.app.AppOpsManager.MODE_ALLOWED) {
                return;
            }
        } catch (Exception ignored) {
        }
        out.add(new Need("usage_access", "使用情况访问",
                "屏幕时间和应用使用统计", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));
    }

    private static void addAllFiles(Context context, List<Need> out) {
        if (Build.VERSION.SDK_INT < 30) return;
        if (Environment.isExternalStorageManager()) return;
        out.add(new Need("all_files", "所有文件访问",
                "文件管理、下载和截图目录", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + context.getPackageName()))));
    }

    private static void addWriteSettings(Context context, List<Need> out) {
        if (Settings.System.canWrite(context)) return;
        out.add(new Need("write_settings", "修改系统设置",
                "亮度调节和系统开关", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:" + context.getPackageName()))));
    }

    private static void addDnd(Context context, List<Need> out) {
        NotificationManager manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null && manager.isNotificationPolicyAccessGranted()) return;
        out.add(new Need("dnd", "勿扰访问",
                "开启或关闭勿扰模式", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
    }

    private static void addInstallUnknown(Context context, List<Need> out) {
        PackageManager manager = context.getPackageManager();
        if (manager.canRequestPackageInstalls()) return;
        out.add(new Need("install_unknown", "安装未知应用",
                "安装 APK", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.getPackageName()))));
    }

    private static void addExactAlarm(Context context, List<Need> out) {
        if (Build.VERSION.SDK_INT < 31) return;
        AlarmManager manager = (AlarmManager)
                context.getSystemService(Context.ALARM_SERVICE);
        if (manager != null && manager.canScheduleExactAlarms()) return;
        out.add(new Need("exact_alarm", "精确闹钟",
                "准点提醒", KIND_SETTINGS, null,
                new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + context.getPackageName()))));
    }

    private static boolean allGranted(Context context, String... permissions) {
        for (String permission : permissions) {
            if (!granted(context, permission)) return false;
        }
        return true;
    }

    private static boolean granted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
}
