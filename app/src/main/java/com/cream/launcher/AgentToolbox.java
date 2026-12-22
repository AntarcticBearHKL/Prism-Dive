package com.cream.launcher;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** All real tools exposed to the desktop Agent. No screen simulation. */
public final class AgentToolbox {
    private static final String TAG = "CreamTools";
    private static final int REQUEST_PERMISSION = 9101;

    private final Activity activity;
    private final AgentHost host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public AgentToolbox(Activity activity, AgentHost host) {
        this.activity = activity;
        this.host = host;
    }

    public static final class Result {
        public String content = "{}";
        public String summary = "";
        public boolean error;
    }

    public static final class ShellResult {
        public String output = "";
        public int exitCode = -1;
        public boolean timedOut;
    }

    public Result run(String name, JSONObject args) {
        try {
            switch (name) {
                case "open": return open(args);
                case "list_apps": return listApps(args);
                case "app_manage": return appManage(args);
                case "permission_manage": return permissionList(args);
                case "observe_screen":
                case "capture_screenshot":
                case "wait_for_text":
                case "open_accessibility_settings":
                case "tap_element":
                case "long_press_element":
                case "type_text":
                case "scroll":
                case "press_key":
                case "tap_point":
                case "swipe_point":
                    return AgentUiToolbox.run(activity, name, args);
                case "device_status": return deviceStatus();
                case "weather_now": return weatherNow();
                case "weather_forecast": return weatherForecast(args);
                case "app_usage": return appUsage(args);
                case "usage_history": return usageHistory(args);
                case "reminder": return reminder(args);
                case "get_location": return getLocation(args);
                case "location_history": return locationHistory(args);
                case "clipboard": return clipboard(args);
                case "play_glyph_sequence": return glyphSequence(args);
                case "set_volume": return setVolume(args);
                case "set_brightness": return setBrightness(args);
                case "set_network": return setNetwork(args);
                case "set_dnd": return setDnd(args);
                case "set_flashlight": return setFlashlight(args);
                case "media_control": return mediaControl(args);
                case "set_alarm": return setAlarm(args);
                case "cancel_alarm": return cancelAlarm(args);
                case "set_timer": return setTimer(args);
                case "set_wallpaper": return setWallpaper(args);
                case "lock_screen": return lockScreen();
                case "set_setting": return setSetting(args);
                case "run_shell": return runShell(args);
                case "memory_search": return memorySearch(args);
                case "memory_add": return memoryAdd(args);
                case "memory_delete": return memoryDelete(args);
                case "todo":
                case "local_calendar":
                case "diary":
                case "ledger":
                case "local_contacts":
                    return AgentLifeToolbox.run(activity, name, args);
                case "photos":
                    return AgentPhotoToolbox.run(activity, args);
                case "workspace":
                    return AgentWorkspaceToolbox.run(activity, args);
                default:
                    if (name.startsWith("web_") || name.startsWith("fetch_")) {
                        return AgentWebToolbox.run(activity, name, args);
                    }
                    if (name.endsWith("_files") || name.equals("read_file")
                            || name.equals("write_file") || name.equals("list_files")) {
                        return AgentFileToolbox.run(activity, name, args);
                    }
                    if (name.contains("contact") || name.contains("sms")
                            || name.contains("message") || name.contains("calendar")
                            || name.contains("notification")
                            || name.equals("call")) {
                        return AgentCommToolbox.run(activity, name, args);
                    }
                    return err("未知工具: " + name);
            }
        } catch (SecurityException error) {
            return err("权限不足: " + message(error));
        } catch (Throwable error) {
            Log.e(TAG, "Tool " + name + " failed", error);
            return err(error.getClass().getSimpleName() + ": " + message(error));
        }
    }

    public JSONArray definitions() {
        JSONArray tools = new JSONArray();
        try {
            tools.put(tool("memory_search",
                    "Search the user's long-term memory. Returns only relevant active "
                            + "memories with ids and scores; there is no list-all. Use it "
                            + "before answering about the user's preferences, routines, "
                            + "contacts, plans or anything they asked you to remember.",
                    new String[]{"query"}, new JSONObject()
                            .put("query", p("string", "What to look for"))
                            .put("top_k", p("integer", "1-20, default 5"))));
            tools.put(tool("memory_add",
                    "Add a long-term memory. The tool automatically searches related "
                            + "memories first and returns them plus a conflict id when "
                            + "something similar exists. The new memory is always stored; "
                            + "conflicts are handled asynchronously.",
                    new String[]{"content"}, new JSONObject()
                            .put("content", p("string", "The durable fact to remember"))
                            .put("type", p("string", "preference / fact / plan / person / event"))
                            .put("scope", p("string", "user / session / app"))
                            .put("source", p("string", "Where it came from"))));
            tools.put(tool("memory_delete",
                    "Soft-delete one memory by id. Use only ids returned by memory_search.",
                    new String[]{"id"}, new JSONObject()
                            .put("id", p("string", "Memory id from memory_search"))));
            tools.put(tool("open", "按包名、应用名或 URI 打开应用或页面。",
                    new String[]{"target"}, new JSONObject()
                            .put("target", p("string", "包名、应用名或 URI"))
                            .put("type", e("app 或 uri", "app", "uri"))
                            .put("fresh", p("boolean", "重新从启动页打开"))));
            tools.put(tool("list_apps", "列出已安装应用，可按名称或包名筛选。",
                    new String[]{}, new JSONObject()
                            .put("query", p("string", "名称或包名的一部分"))));
            tools.put(tool("app_manage", "安装 APK 或打开系统卸载确认。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "install", "uninstall"))
                            .put("package", p("string", "Android 包名"))
                            .put("path", p("string", "APK 文件路径（install 用）"))));
            tools.put(tool("permission_manage", "列出应用已申请和已授予的权限（不做授予/撤销）。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list"))
                            .put("package", p("string", "Android 包名"))));
            tools.put(tool("observe_screen",
                    "读取当前屏幕的无障碍 UI 树，返回带元素编号（e1、e2…）的紧凑大纲。"
                            + "操作其他 App 前先调用；优先用 tap_element/type_text/scroll，坐标只在没有 eid 时用。",
                    new String[]{}, new JSONObject()
                            .put("max_nodes", p("integer", "返回元素上限 40-240，默认 120"))));
            tools.put(tool("capture_screenshot",
                    "把当前屏幕保存为 PNG，并附到本轮后续模型输入做视觉定位；新截图会替换旧截图。只在需要看图时调用，不要每步截图。",
                    new String[]{}, new JSONObject()));
            tools.put(tool("wait_for_text",
                    "等待屏幕出现指定文字或 contentDescription，返回匹配的 eid 和最新 UI 大纲。",
                    new String[]{"text"}, new JSONObject()
                            .put("text", p("string", "要等待的文字"))
                            .put("timeout_ms", p("integer", "最长等待 500-30000ms，默认 8000"))));
            tools.put(tool("open_accessibility_settings",
                    "打开系统无障碍设置页，让用户启用棱跃的屏幕服务。",
                    new String[]{}, new JSONObject()));
            tools.put(tool("tap_element",
                    "按 eid 点击元素；优先使用，不要猜坐标。",
                    new String[]{"eid"}, new JSONObject()
                            .put("eid", p("string", "observe_screen 返回的元素编号，如 e12"))));
            tools.put(tool("long_press_element",
                    "按 eid 长按元素。",
                    new String[]{"eid"}, new JSONObject()
                            .put("eid", p("string", "元素编号，如 e12"))));
            tools.put(tool("type_text",
                    "替换可编辑元素的文字，可选按回车提交。",
                    new String[]{"eid", "text"}, new JSONObject()
                            .put("eid", p("string", "可编辑元素编号"))
                            .put("text", p("string", "要写入的文字"))
                            .put("submit", p("boolean", "写入后按回车/IME 动作"))));
            tools.put(tool("scroll",
                    "滚动或滑动。传 eid 时优先使用该元素的滚动容器，否则在屏幕上滑动。",
                    new String[]{"direction"}, new JSONObject()
                            .put("direction", e("手指滑动方向", "up", "down", "left", "right"))
                            .put("eid", p("string", "可选：滚动容器元素编号"))));
            tools.put(tool("press_key",
                    "按 Android 全局按键。",
                    new String[]{"key"}, new JSONObject()
                            .put("key", e("按键", "back", "home", "recents", "notifications"))));
            tools.put(tool("tap_point",
                    "按 0-1000 归一化坐标点击；仅在拿不到 eid 时使用。",
                    new String[]{"x", "y"}, new JSONObject()
                            .put("x", p("integer", "0-1000"))
                            .put("y", p("integer", "0-1000"))));
            tools.put(tool("swipe_point",
                    "在 0-1000 归一化坐标之间滑动；仅在拿不到 eid 时使用。",
                    new String[]{"start_x", "start_y", "end_x", "end_y"}, new JSONObject()
                            .put("start_x", p("integer", "0-1000"))
                            .put("start_y", p("integer", "0-1000"))
                            .put("end_x", p("integer", "0-1000"))
                            .put("end_y", p("integer", "0-1000"))
                            .put("duration_ms", p("integer", "80-3000，默认 300"))));
            tools.put(tool("device_status", "读取电量、存储、网络、屏幕、音量、勿扰、锁屏、媒体和闹钟。",
                    new String[]{}, new JSONObject()));
            tools.put(tool("weather_now", "读取当前位置的当前天气：温度、体感、天气、湿度、风速、降水和日出日落。",
                    new String[]{}, new JSONObject()));
            tools.put(tool("weather_forecast", "读取当前位置未来几小时的逐小时天气，用于判断降雨、降温和出门建议。",
                    new String[]{}, new JSONObject()
                            .put("hours", p("integer", "1-48，默认 12"))));
            tools.put(tool("app_usage", "读取今天或本周的屏幕时间、解锁次数和常用应用；需要 Usage Access 权限。",
                    new String[]{"range"}, new JSONObject()
                            .put("range", e("范围", "today", "week"))
                            .put("top", p("integer", "常用应用数量 1-20，默认 5"))));
            tools.put(tool("usage_history", "读取本地日统计：屏幕开/关时长、解锁次数和应用使用。",
                    new String[]{}, new JSONObject()
                            .put("day", p("string", "指定日期 yyyy-MM-dd；留空表示最近几天"))
                            .put("days", p("integer", "天数 1-30，默认 1"))
                            .put("top", p("integer", "每天返回的应用数 1-20，默认 8"))));
            tools.put(tool("reminder", "创建、查看或取消内部提醒。和系统闹钟/计时器分开。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "create", "list", "cancel"))
                            .put("id", p("string", "提醒 id，cancel 用"))
                            .put("title", p("string", "提醒标题，create 用"))
                            .put("body", p("string", "提醒正文"))
                            .put("at", p("string", "时间：HH:mm、yyyy-MM-dd HH:mm 或毫秒时间戳"))));
            tools.put(tool("get_location", "读取最后已知经纬度和地址。",
                    new String[]{}, new JSONObject()
                            .put("address", p("boolean", "是否反查地址"))));
            tools.put(tool("location_history", "读取最近的位置点和移动路径，按时间排序，含精度和距离。",
                    new String[]{}, new JSONObject()
                            .put("hours", p("integer", "回看小时数 0-8760；0 表示全部，默认 24"))
                            .put("limit", p("integer", "最多点数 1-1000，默认 500"))));
            tools.put(tool("clipboard", "读取或写入剪贴板。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "read", "write"))
                            .put("text", p("string", "写入的文本"))));
            tools.put(tool("play_glyph_sequence", "按指定帧序列和速度播放一次 Glyph 灯效，播放完自动关闭。",
                    new String[]{"frames"}, new JSONObject()
                            .put("frames", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "帧数组；每帧指定要亮的通道和持续时间")
                                    .put("items", new JSONObject()
                                            .put("type", "object")
                                            .put("properties", new JSONObject()
                                                    .put("channels", a("要亮的通道：A1/A2/A3/A4；空数组表示全灭"))
                                                    .put("duration_ms", p("integer", "这一帧持续毫秒，默认 step_ms")))
                                            .put("required", new JSONArray().put("channels"))))
                            .put("step_ms", p("integer", "默认每帧毫秒，40-5000，默认 180"))));
            tools.put(tool("set_volume", "设置媒体/铃声/闹钟音量或铃声模式。",
                    new String[]{}, new JSONObject()
                            .put("percent", p("integer", "0-100"))
                            .put("ringer", e("铃声模式", "normal", "vibrate", "silent"))
                            .put("stream", e("音量流", "music", "ring", "alarm"))));
            tools.put(tool("set_brightness", "设置系统屏幕亮度。",
                    new String[]{"percent"}, new JSONObject()
                            .put("percent", p("integer", "0-100"))));
            tools.put(tool("set_network", "开关 WiFi、移动数据、飞行模式或打开 VPN 设置。",
                    new String[]{"kind", "enabled"}, new JSONObject()
                            .put("kind", e("网络类型", "wifi", "mobile_data", "airplane", "vpn"))
                            .put("enabled", p("boolean", "true 开启，false 关闭"))));
            tools.put(tool("set_dnd", "开启或关闭勿扰模式。",
                    new String[]{"enabled"}, new JSONObject()
                            .put("enabled", p("boolean", "true 开启，false 关闭"))));
            tools.put(tool("set_flashlight", "开关相机闪光灯。",
                    new String[]{"enabled"}, new JSONObject()
                            .put("enabled", p("boolean", "true 开启，false 关闭"))));
            tools.put(tool("media_control", "播放、暂停、上一首、下一首、停止或查看媒体状态。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("媒体操作", "play", "pause", "next", "previous", "stop", "status"))));
            tools.put(tool("set_alarm", "在时钟 App 里设置闹钟。",
                    new String[]{"hour", "minute"}, new JSONObject()
                            .put("hour", p("integer", "0-23"))
                            .put("minute", p("integer", "0-59"))
                            .put("label", p("string", "闹钟名称"))
                            .put("days", p("string", "逗号分隔：mon,tue,wed,thu,fri,sat,sun"))));
            tools.put(tool("cancel_alarm", "取消下一个、指定时间或指定标签的闹钟。",
                    new String[]{}, new JSONObject()
                            .put("mode", e("匹配方式", "next", "time", "label", "all"))
                            .put("hour", p("integer", "0-23（mode=time）"))
                            .put("minute", p("integer", "0-59（mode=time）"))
                            .put("is_pm", p("boolean", "12 小时制时是否下午（mode=time）"))
                            .put("label", p("string", "闹钟名称（mode=label）"))));
            tools.put(tool("set_timer", "在时钟 App 里设置倒计时。",
                    new String[]{"seconds"}, new JSONObject()
                            .put("seconds", p("integer", "1-86400"))
                            .put("label", p("string", "计时器名称"))));
            tools.put(tool("set_wallpaper", "用图片 URI 或颜色设置系统壁纸。",
                    new String[]{}, new JSONObject()
                            .put("uri", p("string", "content:// 或 file:// 图片 URI"))
                            .put("color", p("string", "#RRGGBB"))));
            tools.put(tool("lock_screen", "立即锁定屏幕（需屏幕控制）。",
                    new String[]{}, new JSONObject()));
            tools.put(tool("web_search", "用 DuckDuckGo 搜索网页（失败自动切 Bing），返回标题、URL 和摘要。",
                    new String[]{"query"}, new JSONObject()
                            .put("query", p("string", "搜索词"))
                            .put("limit", p("integer", "1-10，默认 5"))));
            tools.put(tool("fetch_webpage", "抓取网页正文/JSON 并截断返回；401/403 表示需要登录或 API Key，"
                            + "404 表示页面不存在，不要反复猜 API 端点。",
                    new String[]{"url"}, new JSONObject()
                            .put("url", p("string", "http/https URL"))
                            .put("max_length", p("integer", "最大字符数，默认 2000"))));
            tools.put(tool("workspace",
                    "棱跃私有工作区（应用内部 files/workspace）：完整权限创建文件夹、新建/读取/覆盖/追加/删除/移动/复制文件，无需系统存储权限或确认。路径都相对工作区根目录；用于生成 HTML、保存笔记、数据文件等。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list", "read", "write", "append",
                                    "mkdir", "delete", "move", "copy"))
                            .put("path", p("string", "文件或文件夹相对路径；list 省略表示根目录"))
                            .put("query", p("string", "list 时按文件名筛选"))
                            .put("content", p("string", "write/append 的 UTF-8 文本"))
                            .put("from", p("string", "move/copy 源路径"))
                            .put("to", p("string", "move/copy 目标路径"))
                            .put("recursive", p("boolean", "删除非空目录时传 true"))));
            tools.put(tool("list_files", "列目录、搜索文件或查看下载。",
                    new String[]{}, new JSONObject()
                            .put("path", p("string", "目录路径；空表示存储根"))
                            .put("query", p("string", "文件名包含"))));
            tools.put(tool("read_file", "读取文本文件。",
                    new String[]{"path"}, new JSONObject()
                            .put("path", p("string", "文件路径"))));
            tools.put(tool("write_file", "创建、覆盖或追加文本文件。",
                    new String[]{"path", "content"}, new JSONObject()
                            .put("path", p("string", "文件路径"))
                            .put("content", p("string", "UTF-8 文本"))
                            .put("mode", e("写入模式", "create", "overwrite", "append"))));
            tools.put(tool("transfer_files", "移动、复制或重命名文件。",
                    new String[]{"paths", "to"}, new JSONObject()
                            .put("paths", a("源文件路径数组"))
                            .put("to", p("string", "目标目录或新路径"))
                            .put("mode", e("模式", "move", "copy", "rename"))));
            tools.put(tool("delete_files", "删除文件或移到回收站。",
                    new String[]{"paths"}, new JSONObject()
                            .put("paths", a("要删除的文件路径数组"))
                            .put("trash", p("boolean", "true 移到回收站，默认 true"))));
            tools.put(tool("search_contacts", "按名字查找联系人电话。",
                    new String[]{"query"}, new JSONObject()
                            .put("query", p("string", "名字或部分名字"))
                            .put("limit", p("integer", "默认 20"))));
            tools.put(tool("send_sms", "向指定号码发送短信。",
                    new String[]{"to", "body"}, new JSONObject()
                            .put("to", p("string", "手机号"))
                            .put("body", p("string", "短信内容"))));
            tools.put(tool("call", "拨打号码或联系人。",
                    new String[]{"to"}, new JSONObject()
                            .put("to", p("string", "手机号或联系人名"))));
            tools.put(tool("search_messages", "读取或搜索收件箱/已发送短信。",
                    new String[]{}, new JSONObject()
                            .put("query", p("string", "正文关键词"))
                            .put("box", e("信箱", "inbox", "sent"))));
            tools.put(tool("calendar_events", "读取时间范围内的日历事件。",
                    new String[]{}, new JSONObject()
                            .put("from", p("string", "ISO 日期或日期时间"))
                            .put("to", p("string", "ISO 日期或日期时间"))
                            .put("query", p("string", "标题关键词"))));
            tools.put(tool("calendar_edit", "创建、修改或删除日历事件。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "create", "update", "delete"))
                            .put("event_id", p("integer", "更新/删除用"))
                            .put("title", p("string", "标题"))
                            .put("start", p("string", "开始时间"))
                            .put("end", p("string", "结束时间"))
                            .put("location", p("string", "地点"))
                            .put("description", p("string", "备注"))));
            tools.put(tool("todo", "本地待办：查看、添加、切换完成或删除。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list", "add", "toggle", "remove"))
                            .put("id", p("string", "待办 id（toggle/remove 用）"))
                            .put("text", p("string", "待办内容（add 用）"))));
            tools.put(tool("local_calendar", "本地日历：查看、添加或删除日程；支持重复事件（repeat/until）。"
                            + "中国法定假期由本地缓存自动显示，不需要手工添加。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list", "add", "remove"))
                            .put("id", p("string", "事件 id（remove 用）"))
                            .put("date", p("string", "YYYY-MM-DD；默认今天"))
                            .put("time", p("string", "HH:MM"))
                            .put("title", p("string", "标题"))
                            .put("note", p("string", "备注"))
                            .put("repeat", e("重复", "none", "daily", "weekly", "monthly", "yearly"))
                            .put("until", p("string", "重复结束日期 YYYY-MM-DD，可选"))
                            .put("from", p("string", "查询起始日期 YYYY-MM-DD"))
                            .put("to", p("string", "查询结束日期 YYYY-MM-DD"))));
            tools.put(tool("diary", "本地日记：查看、添加或删除；正文支持 Markdown。"
                            + "图片附件由用户在日记页面选择添加。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list", "add", "remove"))
                            .put("id", p("string", "日记 id（remove 用）"))
                            .put("date", p("string", "YYYY-MM-DD；默认今天"))
                            .put("title", p("string", "标题"))
                            .put("body", p("string", "Markdown 正文"))));
            tools.put(tool("ledger", "本地复式账本：记账、查账、汇总资产/负债/收入/支出和三张表。"
                            + "底层复式，回答时只用普通人能懂的资产、负债、收入、支出、净资产。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list", "add", "remove", "summary", "report"))
                            .put("id", p("string", "记录 id（remove 用）"))
                            .put("date", p("string", "YYYY-MM-DD；默认今天"))
                            .put("amount", p("number", "金额；balance 时表示目标余额"))
                            .put("type", e("类型", "expense", "income", "transfer", "balance"))
                            .put("account", p("string", "账户：现金/银行卡/微信/支付宝/信用卡/花呗/借款"))
                            .put("to_account", p("string", "转账目标账户"))
                            .put("category", p("string", "收支类别：餐饮/交通/购物/居住/娱乐/医疗/其他支出，或工资/奖金/其他收入"))
                            .put("note", p("string", "备注"))
                            .put("month", p("string", "YYYY-MM；summary 用，默认本月"))));
            tools.put(tool("local_contacts", "本地联系人：查看、搜索、添加、修改或删除联系人；"
                            + "姓名或电话至少填一个。系统通讯录用 search_contacts，这里只管理棱跃自己的联系人。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list", "search", "add", "update", "remove"))
                            .put("id", p("string", "联系人 id（update/remove 用）"))
                            .put("query", p("string", "搜索姓名、电话、邮箱、公司或备注"))
                            .put("name", p("string", "姓名"))
                            .put("phone", p("string", "电话"))
                            .put("email", p("string", "邮箱"))
                            .put("company", p("string", "公司或关系"))
                            .put("note", p("string", "备注"))
                            .put("limit", p("integer", "返回数量上限，默认 50，最多 200"))));
            tools.put(tool("photos", "本地照片库：索引 MediaStore 中的所有照片，保存文件名、拍摄时间、相册、"
                            + "尺寸、位置和 AI 分析；新照片会自动发现并分析。"
                            + "用户问照片、相册、某天拍了什么、找某类照片时先用它。",
                    new String[]{"action"}, new JSONObject()
                            .put("action", e("操作", "list", "names", "get", "sync",
                                    "analyze", "stats", "permission"))
                            .put("id", p("integer", "照片 MediaStore id（get/analyze 用）"))
                            .put("name", p("string", "照片文件名（get 用）"))
                            .put("query", p("string", "搜索文件名、相册、分析文本或标签"))
                            .put("bucket", p("string", "相册名，例如 Camera"))
                            .put("from", p("string", "起始日期 YYYY-MM-DD"))
                            .put("to", p("string", "结束日期 YYYY-MM-DD"))
                            .put("limit", p("integer", "数量上限；list 默认 30，names 默认 200"))
                            .put("offset", p("integer", "分页偏移，默认 0"))
                            .put("include_skipped", p("boolean", "analyze 时也分析首次建库跳过的老照片"))
                            .put("retry_errors", p("boolean", "analyze 时重试失败的照片，默认 true"))));
            tools.put(tool("list_notifications", "列出当前通知，含可回复通知。",
                    new String[]{}, new JSONObject()
                            .put("filter", e("过滤", "all", "repliable"))));
            tools.put(tool("notification_history",
                    "查询所有已记录的通知历史，按应用、标题、正文或包名筛选，含发布时间。",
                    new String[]{}, new JSONObject()
                            .put("query", p("string", "关键词，匹配应用/包名/标题/正文"))
                            .put("package", p("string", "精确包名，可选"))
                            .put("hours", p("integer", "回看小时数 0-8760；0 表示全部，默认 168"))
                            .put("limit", p("integer", "最多条数 1-500，默认 100"))));
            tools.put(tool("notification_action", "回复、忽略或执行通知 action。",
                    new String[]{"key", "action"}, new JSONObject()
                            .put("key", p("string", "通知 key"))
                            .put("action", e("操作", "dismiss", "reply", "invoke"))
                            .put("text", p("string", "回复内容"))));
            tools.put(tool("send_notification", "发一条本地通知。",
                    new String[]{"title", "body"}, new JSONObject()
                            .put("title", p("string", "标题"))
                            .put("body", p("string", "正文"))));
            tools.put(tool("set_setting", "读取或写入 system/secure/global 设置；写入需要对应权限。",
                    new String[]{"namespace", "key"}, new JSONObject()
                            .put("namespace", e("命名空间", "system", "secure", "global"))
                            .put("key", p("string", "设置键"))
                            .put("value", p("string", "留空表示读取"))));
            tools.put(tool("run_shell", "以应用身份执行 shell 命令，不提权。",
                    new String[]{"command"}, new JSONObject()
                            .put("command", p("string", "命令"))
                            .put("timeout_ms", p("integer", "默认 15000"))));
        } catch (Exception error) {
            Log.e(TAG, "Unable to build tool definitions", error);
        }
        return tools;
    }

    // ------------------------------------------------------------------
    // App tools

    private Result open(JSONObject args) throws Exception {
        String target = str(args, "target", "");
        if (target.isEmpty()) return err("target 不能为空");
        String type = str(args, "type", "app");
        if ("uri".equals(type) || target.contains("://")) {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ResolveInfo resolved = activity.getPackageManager()
                    .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved != null && resolved.activityInfo != null) {
                AgentControlOverlay.expectPackage(resolved.activityInfo.packageName);
            }
            activity.startActivity(intent);
            return ok("已打开 " + target, new JSONObject().put("target", target));
        }
        String pkg = target;
        if (activity.getPackageManager().getLaunchIntentForPackage(pkg) == null) {
            List<AppEntry> matches = host.searchApps(target, 1);
            if (!matches.isEmpty()) pkg = matches.get(0).component.getPackageName();
        }
        Intent launch = activity.getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null) return err("找不到应用: " + target);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (bool(args, "fresh", false)) {
            launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        AgentControlOverlay.expectPackage(pkg);
        activity.startActivity(launch);
        return ok("已打开 " + pkg, new JSONObject().put("package", pkg));
    }

    private Result listApps(JSONObject args) throws Exception {
        String query = str(args, "query", "").toLowerCase(Locale.ROOT);
        PackageManager pm = activity.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(main, 0);
        List<JSONObject> apps = new ArrayList<>();
        for (ResolveInfo info : infos) {
            if (info.activityInfo == null) continue;
            String label = info.loadLabel(pm).toString();
            String pkg = info.activityInfo.packageName;
            if (!query.isEmpty()
                    && !label.toLowerCase(Locale.ROOT).contains(query)
                    && !pkg.toLowerCase(Locale.ROOT).contains(query)) continue;
            JSONObject app = new JSONObject();
            app.put("label", label);
            app.put("package", pkg);
            apps.add(app);
        }
        apps.sort(Comparator.comparing(o -> o.optString("label")));
        JSONArray out = new JSONArray();
        for (int i = 0; i < Math.min(apps.size(), 300); i++) out.put(apps.get(i));
        JSONObject data = new JSONObject();
        data.put("count", out.length());
        data.put("apps", out);
        return ok(out.length() + " 个应用", data);
    }

    private Result appManage(JSONObject args) throws Exception {
        String action = str(args, "action", "");
        String pkg = str(args, "package", "");
        if (!confirm("应用管理", "确定要执行 " + action + " " + pkg + " 吗？")) {
            return err("用户取消");
        }
        switch (action) {
            case "install": {
                String path = str(args, "path", "");
                File file = new File(path);
                if (!file.isFile()) return err("APK 不存在: " + path);
                Uri uri = FileProvider.getUriForFile(activity,
                        activity.getPackageName() + ".files", file);
                Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                        .setData(uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
                return ok("已打开安装确认", new JSONObject().put("path", path));
            }
            case "uninstall": {
                Intent intent = new Intent(Intent.ACTION_DELETE,
                        Uri.parse("package:" + pkg))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
                return ok("已打开卸载确认", new JSONObject().put("package", pkg));
            }
            default:
                return err("未知 action: " + action + "（只支持 install/uninstall）");
        }
    }

    // ------------------------------------------------------------------
    // Device tools

    private Result permissionList(JSONObject args) throws Exception {
        if (!"list".equals(str(args, "action", "list"))) {
            return err("只支持 action=list；授予/撤销需要 root/Shizuku，未提供");
        }
        String pkg = str(args, "package", "");
        if (pkg.isEmpty()) return err("package 不能为空");
        PackageManager pm = activity.getPackageManager();
        android.content.pm.PackageInfo info = pm.getPackageInfo(
                pkg, PackageManager.GET_PERMISSIONS);
        JSONArray permissions = new JSONArray();
        if (info.requestedPermissions != null) {
            for (String permission : info.requestedPermissions) {
                permissions.put(new JSONObject()
                        .put("permission", permission)
                        .put("granted", pm.checkPermission(permission, pkg)
                                == PackageManager.PERMISSION_GRANTED));
            }
        }
        return ok(permissions.length() + " 项权限",
                new JSONObject().put("package", pkg).put("permissions", permissions));
    }

    // ------------------------------------------------------------------
    // Device tools

    private Result deviceStatus() throws Exception {
        JSONObject data = new JSONObject();
        try {
            data.put("now", new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss EEEE", Locale.SIMPLIFIED_CHINESE)
                    .format(new java.util.Date()));
            data.put("timezone", java.util.TimeZone.getDefault().getID());
        } catch (Throwable ignored) {
        }
        try {
            Intent battery = activity.registerReceiver(null,
                    new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra("level", -1);
                int scale = battery.getIntExtra("scale", 100);
                int status = battery.getIntExtra("status", -1);
                JSONObject b = new JSONObject();
                b.put("percent", scale > 0 ? level * 100 / scale : -1);
                b.put("charging", status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                        || status == android.os.BatteryManager.BATTERY_STATUS_FULL);
                data.put("battery", b);
            }
        } catch (Throwable ignored) {
        }
        try {
            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            data.put("storage", new JSONObject()
                    .put("free_gb", stat.getAvailableBytes() / 1_000_000_000.0)
                    .put("total_gb", stat.getTotalBytes() / 1_000_000_000.0));
        } catch (Throwable ignored) {
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) activity.getSystemService(
                    Context.CONNECTIVITY_SERVICE);
            Network network = cm.getActiveNetwork();
            NetworkCapabilities caps = network == null ? null : cm.getNetworkCapabilities(network);
            String type = "none";
            boolean internet = false;
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) type = "wifi";
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) type = "cellular";
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) type = "vpn";
                else type = "other";
                internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
            data.put("network", new JSONObject().put("type", type).put("internet", internet));
        } catch (Throwable ignored) {
        }
        try {
            AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
            JSONObject volume = new JSONObject();
            volume.put("music", percent(audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                    audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
            volume.put("ring", percent(audio.getStreamVolume(AudioManager.STREAM_RING),
                    audio.getStreamMaxVolume(AudioManager.STREAM_RING)));
            volume.put("alarm", percent(audio.getStreamVolume(AudioManager.STREAM_ALARM),
                    audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)));
            volume.put("ringer", ringerName(audio.getRingerMode()));
            data.put("volume", volume);
        } catch (Throwable ignored) {
        }
        try {
            NotificationManager nm = (NotificationManager) activity.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            int filter = nm.getCurrentInterruptionFilter();
            data.put("dnd_enabled", filter != NotificationManager.INTERRUPTION_FILTER_ALL);
            data.put("dnd_filter", dndName(filter));
        } catch (Throwable ignored) {
        }
        try {
            KeyguardManager km = (KeyguardManager) activity.getSystemService(
                    Context.KEYGUARD_SERVICE);
            data.put("locked", km.isKeyguardLocked());
        } catch (Throwable ignored) {
        }
        try {
            PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
            data.put("screen_on", pm.isInteractive());
            android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            data.put("display", new JSONObject()
                    .put("width", metrics.widthPixels)
                    .put("height", metrics.heightPixels)
                    .put("density", metrics.density));
            data.put("orientation", activity.getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    ? "landscape" : "portrait");
        } catch (Throwable ignored) {
        }
        try {
            AlarmManager am = (AlarmManager) activity.getSystemService(Context.ALARM_SERVICE);
            AlarmManager.AlarmClockInfo info = am.getNextAlarmClock();
            if (info != null) data.put("next_alarm_at", info.getTriggerTime());
        } catch (Throwable ignored) {
        }
        try {
            data.put("media", mediaState());
        } catch (Throwable ignored) {
        }
        try {
            String foreground = foregroundApp();
            if (foreground != null) data.put("foreground_app", foreground);
        } catch (Throwable ignored) {
        }
        return ok("设备状态", data);
    }

    private Result weatherNow() throws Exception {
        WeatherClient.Weather weather = WeatherClient.fetch(activity);
        if (weather == null) {
            return err("无法获取天气：请检查定位权限、定位服务和网络。");
        }
        JSONObject data = new JSONObject()
                .put("temperature", weather.temperature)
                .put("condition", weather.condition)
                .put("location", weather.location)
                .put("code", weather.code)
                .put("fetched_at", weather.fetchedAt);
        JSONArray hours = new JSONArray();
        if (weather.hours != null) {
            for (int i = 0; i < weather.hours.size() && i < 4; i++) {
                WeatherClient.Hour hour = weather.hours.get(i);
                hours.put(new JSONObject()
                        .put("time", hour.time)
                        .put("temperature", hour.temperature)
                        .put("condition", hour.condition)
                        .put("code", hour.code));
            }
        }
        data.put("next_hours", hours);
        return ok("当前 " + weather.location + " " + weather.temperature
                + " " + weather.condition, data);
    }

    private Result weatherForecast(JSONObject args) throws Exception {
        WeatherClient.Weather weather = WeatherClient.fetch(activity);
        if (weather == null) {
            return err("无法获取天气：请检查定位权限、定位服务和网络。");
        }
        int limit = Math.max(1, Math.min(48, args.optInt("hours", 12)));
        JSONArray hours = new JSONArray();
        if (weather.hours != null) {
            for (int i = 0; i < weather.hours.size() && hours.length() < limit; i++) {
                WeatherClient.Hour hour = weather.hours.get(i);
                hours.put(new JSONObject()
                        .put("time", hour.time)
                        .put("temperature", hour.temperature)
                        .put("condition", hour.condition)
                        .put("code", hour.code));
            }
        }
        JSONObject data = new JSONObject()
                .put("location", weather.location)
                .put("hourly", hours)
                .put("fetched_at", weather.fetchedAt);
        return ok(weather.location + " 未来 " + hours.length() + " 小时天气", data);
    }

    private Result usageHistory(JSONObject args) throws Exception {
        boolean live = UsageArchive.hasUsageAccess(activity);
        UsageArchive archive = UsageArchive.get(activity);
        if (live) archive.syncNow();
        String dayArg = str(args, "day", "").trim();
        int days = Math.max(1, Math.min(30, args.optInt("days", 1)));
        int top = Math.max(1, Math.min(20, args.optInt("top", 8)));
        archive.refreshLauncherDays(days);
        Map<String, UsageArchive.LauncherDay> launcher = new HashMap<>();
        for (UsageArchive.LauncherDay value : archive.launcherDays(days)) {
            launcher.put(value.date, value);
        }
        List<UsageArchive.DayDevice> devices = new ArrayList<>();
        if (!dayArg.isEmpty()) {
            UsageArchive.DayDevice day = archive.day(dayArg);
            if (day != null) devices.add(day);
        } else {
            devices = archive.days(days);
        }
        JSONArray array = new JSONArray();
        long totalScreen = 0L;
        int totalUnlocks = 0;
        long totalCream = 0L;
        int totalSessions = 0;
        java.util.Set<String> dates = new java.util.LinkedHashSet<>();
        if (!dayArg.isEmpty()) {
            if (launcher.containsKey(dayArg)) dates.add(dayArg);
            if (devices.isEmpty()) {
                // A requested day has no system row; keep only its Cream fallback.
            } else {
                dates.add(dayArg);
            }
        } else {
            for (UsageArchive.DayDevice day : devices) dates.add(day.date);
            if (devices.isEmpty()) dates.addAll(launcher.keySet());
            else dates.addAll(launcher.keySet());
        }
        for (String date : dates) {
            UsageArchive.DayDevice device = null;
            for (UsageArchive.DayDevice candidate : devices) {
                if (candidate.date.equals(date)) {
                    device = candidate;
                    break;
                }
            }
            UsageArchive.LauncherDay cream = launcher.get(date);
            long screen = device == null ? 0L : device.screenOnMs;
            int unlocks = device == null ? 0 : device.unlocks;
            long creamMs = cream == null ? 0L : cream.openMs;
            int sessions = cream == null ? 0 : cream.sessions;
            totalScreen += screen;
            totalUnlocks += unlocks;
            totalCream += creamMs;
            totalSessions += sessions;
            JSONArray apps = new JSONArray();
            if (device != null) {
                for (UsageArchive.AppUsage app : archive.topApps(dayArg.isEmpty()
                        ? date : device.date, top)) {
                    apps.put(new JSONObject()
                            .put("app", app.app)
                            .put("package", app.packageName)
                            .put("minutes", app.foregroundMs / 60_000L)
                            .put("opens", app.openCount)
                            .put("first_used", app.firstUsed)
                            .put("last_used", app.lastUsed));
                }
            }
            array.put(new JSONObject()
                    .put("date", date)
                    .put("source", device == null ? "cream" : "system")
                    .put("screen_on_minutes", screen / 60_000L)
                    .put("screen_on_count", device == null ? 0 : device.screenOnCount)
                    .put("unlocks", unlocks)
                    .put("cream_open_minutes", creamMs / 60_000L)
                    .put("cream_sessions", sessions)
                    .put("top_apps", apps));
        }
        JSONObject data = new JSONObject()
                .put("usage_access", live)
                .put("source", live && !devices.isEmpty() ? "system" : "cream")
                .put("days", array)
                .put("total_screen_on_minutes", totalScreen / 60_000L)
                .put("total_unlocks", totalUnlocks)
                .put("total_cream_open_minutes", totalCream / 60_000L)
                .put("total_cream_sessions", totalSessions);
        String summary;
        if (array.length() == 0) {
            summary = live ? "还没有日统计数据" : "还没有棱跃使用记录";
        } else if (!devices.isEmpty()) {
            summary = "屏幕 " + totalScreen / 60_000L + " 分钟，解锁 "
                    + totalUnlocks + " 次，共 " + array.length() + " 天";
        } else {
            summary = "棱跃前台 " + totalCream / 60_000L + " 分钟，"
                    + totalSessions + " 次，共 " + array.length() + " 天（备用数据）";
        }
        return ok(summary, data);
    }

    private Result appUsage(JSONObject args) throws Exception {
        if (!hasUsageAccess()) {
            return err("需要开启“使用情况访问”权限：设置 → 应用 → 特殊权限 → 使用情况访问。");
        }
        String range = str(args, "range", "today");
        int top = Math.max(1, Math.min(20, args.optInt("top", 5)));
        long end = System.currentTimeMillis();
        Calendar startAt = Calendar.getInstance();
        startAt.set(Calendar.HOUR_OF_DAY, 0);
        startAt.set(Calendar.MINUTE, 0);
        startAt.set(Calendar.SECOND, 0);
        startAt.set(Calendar.MILLISECOND, 0);
        if ("week".equals(range)) startAt.add(Calendar.DAY_OF_YEAR, -6);
        long start = startAt.getTimeInMillis();
        UsageStatsManager usm = (UsageStatsManager) activity.getSystemService(
                Context.USAGE_STATS_SERVICE);
        if (usm == null) return err("使用情况服务不可用");
        Map<String, Long> totals = new HashMap<>();
        List<UsageStats> stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY, start, end);
        if (stats != null) {
            for (UsageStats stat : stats) {
                if (stat == null || stat.getTotalTimeInForeground() <= 0) continue;
                String pkg = stat.getPackageName();
                if (pkg == null || pkg.isEmpty()) continue;
                totals.put(pkg, totals.getOrDefault(pkg, 0L)
                        + stat.getTotalTimeInForeground());
            }
        }
        List<Map.Entry<String, Long>> ordered = new ArrayList<>(totals.entrySet());
        ordered.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        JSONArray apps = new JSONArray();
        long total = 0;
        for (Map.Entry<String, Long> entry : ordered) total += entry.getValue();
        android.content.pm.PackageManager pm = activity.getPackageManager();
        for (int i = 0; i < ordered.size() && i < top; i++) {
            String pkg = ordered.get(i).getKey();
            long millis = ordered.get(i).getValue();
            String label = pkg;
            try {
                label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (Exception ignored) {
            }
            apps.put(new JSONObject()
                    .put("package", pkg)
                    .put("label", label)
                    .put("minutes", millis / 60_000L));
        }
        int unlocks = 0;
        try {
            UsageEvents events = usm.queryEvents(start, end);
            UsageEvents.Event event = new UsageEvents.Event();
            while (events != null && events.hasNextEvent()) {
                events.getNextEvent(event);
                if (event.getEventType() == UsageEvents.Event.KEYGUARD_HIDDEN) {
                    unlocks++;
                }
            }
        } catch (Throwable ignored) {
        }
        JSONObject data = new JSONObject()
                .put("range", range)
                .put("screen_time_minutes", total / 60_000L)
                .put("unlocks", unlocks)
                .put("top_apps", apps);
        return ok("屏幕时间 " + (total / 60_000L) + " 分钟，解锁 " + unlocks + " 次", data);
    }

    private boolean hasUsageAccess() {        try {
            AppOpsManager appOps = (AppOpsManager) activity.getSystemService(
                    Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), activity.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Result reminder(JSONObject args) throws Exception {
        String action = str(args, "action", "list");
        ProactiveEngine engine = ProactiveEngine.get(activity);
        if ("list".equals(action)) {
            List<ProactiveStore.Reminder> reminders = engine.upcomingReminders();
            JSONArray array = new JSONArray();
            for (ProactiveStore.Reminder reminder : reminders) {
                array.put(reminderJson(reminder));
            }
            return ok("有 " + array.length() + " 条未来提醒",
                    new JSONObject().put("reminders", array));
        }
        if ("cancel".equals(action)) {
            String id = str(args, "id", "");
            if (id.isEmpty()) return err("缺少提醒 id");
            if (!engine.cancelReminder(id)) return err("没有找到这条提醒");
            return ok("提醒已取消", new JSONObject().put("id", id));
        }
        if ("create".equals(action)) {
            String title = str(args, "title", "").trim();
            if (title.isEmpty()) return err("缺少提醒标题");
            String body = str(args, "body", "");
            long at = parseReminderAt(str(args, "at", ""));
            if (at <= 0) return err("时间格式不对，用 HH:mm、yyyy-MM-dd HH:mm 或毫秒时间戳");
            ProactiveStore.Reminder reminder = engine.addReminder(title, body, at);
            if (reminder == null) return err("提醒创建失败");
            return ok("提醒已创建：" + reminder.title, reminderJson(reminder));
        }
        return err("action 只能是 create / list / cancel");
    }

    private static JSONObject reminderJson(ProactiveStore.Reminder reminder) throws Exception {
        return new JSONObject()
                .put("id", reminder.id)
                .put("title", reminder.title)
                .put("body", reminder.body)
                .put("at", reminder.at)
                .put("created_at", reminder.createdAt);
    }

    private static long parseReminderAt(String value) {
        if (value == null || value.trim().isEmpty()) return 0L;
        String text = value.trim();
        try {
            if (text.matches("\\d+")) {
                long millis = Long.parseLong(text);
                return millis < 1_000_000_000_000L ? millis * 1000L : millis;
            }
            if (text.matches("\\d{1,2}:\\d{2}")) {
                String[] parts = text.split(":");
                Calendar at = Calendar.getInstance();
                at.set(Calendar.HOUR_OF_DAY, Integer.parseInt(parts[0]));
                at.set(Calendar.MINUTE, Integer.parseInt(parts[1]));
                at.set(Calendar.SECOND, 0);
                at.set(Calendar.MILLISECOND, 0);
                if (at.getTimeInMillis() <= System.currentTimeMillis()) {
                    at.add(Calendar.DAY_OF_YEAR, 1);
                }
                return at.getTimeInMillis();
            }
            String[] formats = {
                    "yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm",
                    "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss"
            };
            for (String format : formats) {
                try {
                    Date date = new java.text.SimpleDateFormat(format,
                            Locale.SIMPLIFIED_CHINESE).parse(text);
                    if (date != null) return date.getTime();
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return 0L;
    }

    private Result locationHistory(JSONObject args) throws Exception {
        int hours = Math.max(0, Math.min(24 * 365, args.optInt("hours", 24)));
        int limit = Math.max(1, Math.min(1000, args.optInt("limit", 500)));
        LocationTracker.get(activity).captureNow();
        long now = System.currentTimeMillis();
        long from = hours == 0 ? 0L : now - hours * 60L * 60L * 1000L;
        List<LocationArchive.Point> points = LocationArchive.get(activity)
                .path(from, limit);
        JSONArray array = new JSONArray();
        double distance = 0d;
        LocationArchive.Point previous = null;
        for (LocationArchive.Point point : points) {
            array.put(new JSONObject()
                    .put("time", point.time)
                    .put("lat", point.lat)
                    .put("lng", point.lng)
                    .put("accuracy_m", point.accuracy)
                    .put("provider", point.provider)
                    .put("source", point.source));
            if (previous != null && point.accuracy <= 300d && previous.accuracy <= 300d) {
                float[] result = new float[1];
                android.location.Location.distanceBetween(previous.lat, previous.lng,
                        point.lat, point.lng, result);
                distance += result[0];
            }
            previous = point;
        }
        JSONObject data = new JSONObject()
                .put("from", from)
                .put("to", now)
                .put("count", array.length())
                .put("distance_m", Math.round(distance))
                .put("points", array);
        String summary = array.length() == 0
                ? "最近没有位置记录"
                : "位置记录 " + array.length() + " 个点，约 "
                + String.format(Locale.ENGLISH, "%.2f", distance / 1000d) + " km";
        return ok(summary, data);
    }

    private Result getLocation(JSONObject args) throws Exception {
        boolean needAddress = bool(args, "address", false);
        if (!hasPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                && !hasPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)) {
            requestPermission(android.Manifest.permission.ACCESS_FINE_LOCATION);
            return err("需要定位权限，已弹出授权框；授权后重试");
        }
        LocationManager lm = (LocationManager) activity.getSystemService(Context.LOCATION_SERVICE);
        Location best = null;
        try {
            for (String provider : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
        } catch (Throwable ignored) {
        }
        if (best == null) return err("暂无最后已知位置，请先打开地图定位后重试");
        JSONObject data = new JSONObject()
                .put("lat", best.getLatitude())
                .put("lng", best.getLongitude())
                .put("accuracy_m", best.getAccuracy())
                .put("provider", best.getProvider())
                .put("time", best.getTime());
        if (needAddress && Geocoder.isPresent()) {
            try {
                List<android.location.Address> addresses = new Geocoder(activity, Locale.getDefault())
                        .getFromLocation(best.getLatitude(), best.getLongitude(), 1);
                if (addresses != null && !addresses.isEmpty()) {
                    data.put("address", addresses.get(0).getAddressLine(0));
                }
            } catch (Throwable ignored) {
            }
        }
        return ok("位置", data);
    }

    private Result clipboard(JSONObject args) throws Exception {
        String action = str(args, "action", "read");
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(
                Context.CLIPBOARD_SERVICE);
        if ("write".equals(action)) {
            String text = str(args, "text", "");
            onUi(() -> {
                cm.setPrimaryClip(ClipData.newPlainText("Agent", text));
                return true;
            });
            return ok("已写入剪贴板", new JSONObject().put("length", text.length()));
        }
        String text = onUi(() -> {
            if (!cm.hasPrimaryClip() || cm.getPrimaryClip() == null
                    || cm.getPrimaryClip().getItemCount() == 0) return "";
            CharSequence value = cm.getPrimaryClip().getItemAt(0).coerceToText(activity);
            return value == null ? "" : value.toString();
        });
        return ok(text.isEmpty() ? "剪贴板为空" : "剪贴板",
                new JSONObject().put("text", text));
    }

    private Result glyphSequence(JSONObject args) throws Exception {
        JSONArray frames = args.optJSONArray("frames");
        if (frames == null || frames.length() == 0) return err("frames 不能为空");
        if (frames.length() > 60) return err("最多 60 帧");
        int stepMs = Math.max(40, Math.min(5000, args.optInt("step_ms", 180)));
        List<GlyphController.Step> steps = new ArrayList<>();
        for (int i = 0; i < frames.length(); i++) {
            Object raw = frames.opt(i);
            int[] channels = new int[0];
            long duration = stepMs;
            if (raw instanceof JSONObject) {
                JSONObject frame = (JSONObject) raw;
                JSONArray list = frame.optJSONArray("channels");
                if (list != null) channels = glyphChannels(list);
                duration = Math.max(40, Math.min(5000,
                        frame.optLong("duration_ms", stepMs)));
            } else if (raw instanceof JSONArray) {
                channels = glyphChannels((JSONArray) raw);
            } else if (raw instanceof String) {
                int index = glyphChannel((String) raw);
                if (index >= 0) channels = new int[]{index};
            }
            steps.add(new GlyphController.Step(channels, duration));
        }
        boolean requested = onUi(() -> host.playGlyphSequence(steps));
        if (!requested) {
            // The failed attempt starts a fresh Glyph service connection.
            // Give the binder a moment, then retry before reporting failure.
            for (int attempt = 0; attempt < 10 && !requested; attempt++) {
                Thread.sleep(350L);
                requested = onUi(() -> host.playGlyphSequence(steps));
            }
        }
        if (!requested) return err("Glyph 服务未就绪");
        return ok("Glyph 序列已播放（" + steps.size() + " 帧）",
                new JSONObject().put("frames", steps.size()).put("step_ms", stepMs));
    }

    private static int[] glyphChannels(JSONArray names) {
        List<Integer> channels = new ArrayList<>();
        for (int i = 0; i < names.length(); i++) {
            int index = glyphChannel(names.optString(i, ""));
            if (index >= 0 && !channels.contains(index)) channels.add(index);
        }
        int[] result = new int[channels.size()];
        for (int i = 0; i < result.length; i++) result[i] = channels.get(i);
        return result;
    }

    private static int glyphChannel(String name) {
        String value = name == null ? "" : name.trim().toUpperCase(Locale.ROOT)
                .replace("_", "").replace(" ", "");
        switch (value) {
            case "A1":
            case "1": return 0;
            case "A2":
            case "2": return 1;
            case "A3":
            case "3": return 2;
            case "A4":
            case "4": return 3;
            default: return -1;
        }
    }

    private Result setVolume(JSONObject args) throws Exception {
        if (!args.has("percent") && !args.has("ringer")) {
            return err("percent 或 ringer 至少给一个");
        }
        AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        String stream = str(args, "stream", "music");
        int id = "ring".equals(stream) ? AudioManager.STREAM_RING
                : "alarm".equals(stream) ? AudioManager.STREAM_ALARM
                : AudioManager.STREAM_MUSIC;
        if (args.has("percent")) {
            int percent = Math.max(0, Math.min(100, args.optInt("percent", 50)));
            int max = audio.getStreamMaxVolume(id);
            audio.setStreamVolume(id, Math.round(max * percent / 100f), 0);
        }
        if (args.has("ringer")) {
            String ringer = str(args, "ringer", "normal");
            audio.setRingerMode("silent".equals(ringer) ? AudioManager.RINGER_MODE_SILENT
                    : "vibrate".equals(ringer) ? AudioManager.RINGER_MODE_VIBRATE
                    : AudioManager.RINGER_MODE_NORMAL);
        }
        return ok("音量已设置", new JSONObject()
                .put("stream", stream)
                .put("percent", args.optInt("percent", -1))
                .put("ringer", ringerName(audio.getRingerMode())));
    }

    private Result setBrightness(JSONObject args) throws Exception {
        int percent = Math.max(0, Math.min(100, args.optInt("percent", 50)));
        if (!Settings.System.canWrite(activity)) {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return err("需要“修改系统设置”权限，已打开授权页；授权后重试");
        }
        int value = Math.max(1, Math.round(percent * 255 / 100f));
        Settings.System.putInt(activity.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
        Settings.System.putInt(activity.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS, value);
        return ok("亮度已设置为 " + percent + "%",
                new JSONObject().put("percent", percent).put("value", value));
    }

    private Result setNetwork(JSONObject args) throws Exception {
        String kind = str(args, "kind", "wifi");
        boolean enabled = bool(args, "enabled", true);
        if (!confirm("网络开关", "确定要" + (enabled ? "开启 " : "关闭 ") + kind + " 吗？")) {
            return err("用户取消");
        }
        switch (kind) {
            case "wifi": {
                android.net.wifi.WifiManager wifi = (android.net.wifi.WifiManager)
                        activity.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                boolean ok = wifi != null && wifi.setWifiEnabled(enabled);
                if (!ok) {
                    ShellResult result = shell("svc wifi " + (enabled ? "enable" : "disable"), 10000);
                    if (result.exitCode == 0 && !result.timedOut) {
                        return shellResult("WiFi", result);
                    }
                    activity.startActivity(new Intent(Settings.Panel.ACTION_WIFI)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return err("系统限制直接切换 WiFi，已打开 WiFi 面板；请手动切换");
                }
                return ok("WiFi " + (enabled ? "已开启" : "已关闭"),
                        new JSONObject().put("kind", kind).put("enabled", enabled));
            }
            case "mobile_data": {
                ShellResult result = shell("svc data " + (enabled ? "enable" : "disable"), 10000);
                if (result.exitCode == 0 && !result.timedOut) {
                    return shellResult("移动数据", result);
                }
                activity.startActivity(new Intent(Settings.ACTION_DATA_USAGE_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return err("系统限制直接切换移动数据，已打开设置页；请手动切换");
            }
            case "airplane": {
                ShellResult result = shell("settings put global airplane_mode_on "
                        + (enabled ? "1" : "0"), 10000);
                if (result.exitCode == 0 && !result.timedOut) {
                    shell("am broadcast -a android.intent.action.AIRPLANE_MODE --ez state "
                            + enabled, 5000);
                    return ok("飞行模式 " + (enabled ? "已开启" : "已关闭"),
                            new JSONObject().put("kind", kind).put("enabled", enabled));
                }
                activity.startActivity(new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return err("系统限制直接切换飞行模式，已打开设置页；请手动切换");
            }
            case "vpn": {
                activity.startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return err("VPN 需要在系统设置里手动连接，已打开 VPN 设置页");
            }
            default:
                return err("未知 kind: " + kind);
        }
    }

    private Result setDnd(JSONObject args) throws Exception {
        boolean enabled = bool(args, "enabled", true);
        NotificationManager nm = (NotificationManager) activity.getSystemService(
                Context.NOTIFICATION_SERVICE);
        if (!nm.isNotificationPolicyAccessGranted()) {
            activity.startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return err("需要勿扰访问权限，已打开授权页；授权后重试");
        }
        if (!confirm("勿扰模式", "确定要" + (enabled ? "开启" : "关闭") + "勿扰吗？")) {
            return err("用户取消");
        }
        nm.setInterruptionFilter(enabled
                ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                : NotificationManager.INTERRUPTION_FILTER_ALL);
        return ok("勿扰 " + (enabled ? "已开启" : "已关闭"),
                new JSONObject().put("enabled", enabled));
    }

    private Result setFlashlight(JSONObject args) throws Exception {
        boolean enabled = bool(args, "enabled", true);
        if (!hasPermission(android.Manifest.permission.CAMERA)) {
            requestPermission(android.Manifest.permission.CAMERA);
            return err("需要相机权限来控制闪光灯，已弹出授权框；授权后重试");
        }
        CameraManager cm = (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
        for (String id : cm.getCameraIdList()) {
            Boolean flash = cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            if (Boolean.TRUE.equals(flash)) {
                cm.setTorchMode(id, enabled);
                return ok("手电筒 " + (enabled ? "已开启" : "已关闭"),
                        new JSONObject().put("enabled", enabled).put("camera", id));
            }
        }
        return err("没有找到带闪光灯的摄像头");
    }

    private Result mediaControl(JSONObject args) throws Exception {
        String action = str(args, "action", "status");
        if ("status".equals(action)) return ok("媒体状态", mediaState());
        int code;
        switch (action) {
            case "play": code = KeyEvent.KEYCODE_MEDIA_PLAY; break;
            case "pause": code = KeyEvent.KEYCODE_MEDIA_PAUSE; break;
            case "next": code = KeyEvent.KEYCODE_MEDIA_NEXT; break;
            case "previous": code = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
            case "stop": code = KeyEvent.KEYCODE_MEDIA_STOP; break;
            default: return err("未知 action: " + action);
        }
        AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        return ok("媒体操作: " + action, new JSONObject().put("action", action));
    }

    private Result setAlarm(JSONObject args) throws Exception {
        int hour = Math.max(0, Math.min(23, args.optInt("hour", 7)));
        int minute = Math.max(0, Math.min(59, args.optInt("minute", 0)));
        Intent intent = new Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String label = str(args, "label", "");
        if (!label.isEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label);
        String days = str(args, "days", "");
        if (!days.isEmpty()) {
            ArrayList<Integer> list = new ArrayList<>();
            for (String day : days.split(",")) {
                int value = dayValue(day.trim());
                if (value >= 0) list.add(value);
            }
            if (!list.isEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, list);
        }
        activity.startActivity(intent);
        return ok(String.format(Locale.ROOT, "已设置闹钟 %02d:%02d", hour, minute),
                new JSONObject().put("hour", hour).put("minute", minute));
    }

    private Result cancelAlarm(JSONObject args) throws Exception {
        String mode = str(args, "mode", "next");
        Intent intent = new Intent(AlarmClock.ACTION_DISMISS_ALARM)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        switch (mode) {
            case "time": {
                int hour = args.optInt("hour", -1);
                int minute = args.optInt("minute", -1);
                if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                    return err("mode=time 需要合法的 hour/minute");
                }
                intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE,
                        AlarmClock.ALARM_SEARCH_MODE_TIME);
                intent.putExtra(AlarmClock.EXTRA_HOUR, hour);
                intent.putExtra(AlarmClock.EXTRA_MINUTES, minute);
                intent.putExtra(AlarmClock.EXTRA_IS_PM, bool(args, "is_pm", hour >= 12));
                break;
            }
            case "label": {
                String label = str(args, "label", "");
                if (label.isEmpty()) return err("mode=label 需要 label");
                intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE,
                        AlarmClock.ALARM_SEARCH_MODE_LABEL);
                intent.putExtra(AlarmClock.EXTRA_MESSAGE, label);
                break;
            }
            case "all":
                intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE,
                        AlarmClock.ALARM_SEARCH_MODE_ALL);
                break;
            default:
                intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE,
                        AlarmClock.ALARM_SEARCH_MODE_NEXT);
                break;
        }
        activity.startActivity(intent);
        return ok("已请求取消闹钟", new JSONObject().put("mode", mode));
    }

    private Result setTimer(JSONObject args) throws Exception {
        int seconds = Math.max(1, Math.min(86400, args.optInt("seconds", 60)));
        Intent intent = new Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String label = str(args, "label", "");
        if (!label.isEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label);
        activity.startActivity(intent);
        return ok("已设置计时器 " + seconds + " 秒",
                new JSONObject().put("seconds", seconds));
    }

    private Result setWallpaper(JSONObject args) throws Exception {
        Bitmap bitmap = null;
        String uri = str(args, "uri", "");
        String color = str(args, "color", "");
        if (!uri.isEmpty()) {
            if (uri.startsWith("content://")
                    && !hasPermission(android.Manifest.permission.READ_MEDIA_IMAGES)
                    && !hasPermission(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) {
                requestPermission(android.Manifest.permission.READ_MEDIA_IMAGES);
                return err("需要读取图片权限来解码壁纸，已弹出授权框；授权后重试");
            }
            ContentResolver resolver = activity.getContentResolver();
            try (InputStream input = resolver.openInputStream(Uri.parse(uri))) {
                bitmap = android.graphics.BitmapFactory.decodeStream(input);
            }
        } else if (!color.isEmpty()) {
            android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            bitmap = Bitmap.createBitmap(metrics.widthPixels, metrics.heightPixels,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.parseColor(color));
        }
        if (bitmap == null) return err("需要 uri 或 color");
        android.app.WallpaperManager manager = android.app.WallpaperManager.getInstance(activity);
        manager.setBitmap(bitmap, null, true, android.app.WallpaperManager.FLAG_SYSTEM);
        return ok("壁纸已设置", new JSONObject().put("width", bitmap.getWidth())
                .put("height", bitmap.getHeight()));
    }

    private Result lockScreen() throws Exception {
        CreamAccessibilityService service = CreamAccessibilityService.get();
        if (service == null) {
            return err("需要开启屏幕控制（无障碍）才能锁屏");
        }
        if (!confirm("锁屏", "确定要立即锁屏吗？")) return err("用户取消");
        boolean locked = service.callOnMain(() -> service.pressKey("lock"), 3000);
        return locked ? ok("已锁屏", new JSONObject()) : err("锁屏失败");
    }

    private Result setSetting(JSONObject args) throws Exception {
        String namespace = str(args, "namespace", "system");
        String key = str(args, "key", "");
        if (key.isEmpty()) return err("key 不能为空");
        String value = str(args, "value", "");
        ContentResolver resolver = activity.getContentResolver();
        String current = "system".equals(namespace)
                ? Settings.System.getString(resolver, key)
                : "secure".equals(namespace)
                ? Settings.Secure.getString(resolver, key)
                : Settings.Global.getString(resolver, key);
        if (value.isEmpty()) {
            return ok("设置值", new JSONObject().put("namespace", namespace)
                    .put("key", key).put("value", current == null ? "" : current));
        }
        if (!confirm("系统设置", "确定要写入 " + namespace + "/" + key + " = " + value + " 吗？")) {
            return err("用户取消");
        }
        try {
            if ("system".equals(namespace)) {
                if (!Settings.System.canWrite(activity)) {
                    activity.startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + activity.getPackageName()))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return err("需要“修改系统设置”权限，已打开授权页；授权后重试");
                }
                Settings.System.putString(resolver, key, value);
            } else if ("secure".equals(namespace)) {
                if (!hasPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)) {
                    return err("需要 WRITE_SECURE_SETTINGS；可用 adb 授予，不需要 root");
                }
                Settings.Secure.putString(resolver, key, value);
            } else {
                if (!hasPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)) {
                    return err("需要 WRITE_SECURE_SETTINGS；可用 adb 授予，不需要 root");
                }
                Settings.Global.putString(resolver, key, value);
            }
            return ok("已写入 " + namespace + "/" + key,
                    new JSONObject().put("key", key).put("value", value));
        } catch (SecurityException error) {
            return err("写入被系统拒绝: " + message(error));
        }
    }

    private Result runShell(JSONObject args) throws Exception {
        String command = str(args, "command", "");
        if (command.isEmpty()) return err("command 不能为空");
        int timeout = Math.max(1000, Math.min(60000, args.optInt("timeout_ms", 15000)));
        ShellResult result = shell(command, timeout);
        JSONObject data = new JSONObject()
                .put("command", command)
                .put("output", result.output)
                .put("exit_code", result.exitCode)
                .put("timed_out", result.timedOut);
        return result.exitCode == 0 && !result.timedOut
                ? ok(result.output.isEmpty() ? "命令完成" : result.output, data)
                : err("Shell 失败（exit " + result.exitCode + "）: " + result.output);
    }

    // ------------------------------------------------------------------
    // Helpers

    JSONObject mediaState() throws Exception {
        JSONObject data = new JSONObject();
        AudioManager audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        data.put("playing", audio.isMusicActive());
        try {
            NotificationManager nm = (NotificationManager) activity.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            ComponentName listener = new ComponentName(activity, AgentNotificationListener.class);
            if (nm.isNotificationListenerAccessGranted(listener)) {
                MediaSessionManager msm = (MediaSessionManager) activity.getSystemService(
                        Context.MEDIA_SESSION_SERVICE);
                List<MediaController> controllers = msm.getActiveSessions(listener);
                if (!controllers.isEmpty()) {
                    MediaController controller = controllers.get(0);
                    MediaMetadata metadata = controller.getMetadata();
                    if (metadata != null) {
                        data.put("title", metadata.getString(MediaMetadata.METADATA_KEY_TITLE));
                        data.put("artist", metadata.getString(MediaMetadata.METADATA_KEY_ARTIST));
                    }
                    if (controller.getPlaybackState() != null) {
                        data.put("state", controller.getPlaybackState().getState());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return data;
    }

    private String foregroundApp() {
        try {
            AppOpsManager ops = (AppOpsManager) activity.getSystemService(Context.APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), activity.getPackageName());
            if (mode != AppOpsManager.MODE_ALLOWED) return null;
            UsageStatsManager usm = (UsageStatsManager) activity.getSystemService(
                    Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            UsageEvents events = usm.queryEvents(now - 60_000, now);
            String pkg = null;
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                if (event.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    pkg = event.getPackageName();
                }
            }
            return pkg;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean hasPermission(Activity activity, String permission) {
        return activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasPermission(String permission) {
        return hasPermission(activity, permission);
    }

    private void requestPermission(String permission) {
        requestPermission(activity, permission);
    }

    static void requestPermission(Activity activity, String permission) {
        activity.runOnUiThread(() -> activity.requestPermissions(
                new String[]{permission}, REQUEST_PERMISSION));
    }

    static boolean confirm(Activity activity, String title, String message) {
        if (activity.isFinishing() || activity.isDestroyed()) return false;
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean approved = new AtomicBoolean(false);
        activity.runOnUiThread(() -> new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("执行", (dialog, which) -> {
                    approved.set(true);
                    latch.countDown();
                })
                .setNegativeButton("取消", (dialog, which) -> latch.countDown())
                .setOnCancelListener(dialog -> latch.countDown())
                .show());
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
        return approved.get();
    }

    private boolean confirm(String title, String message) {
        return confirm(activity, title, message);
    }

    static <T> T onUi(Activity activity, Callable<T> callable) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return callable.call();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        activity.runOnUiThread(() -> {
            try {
                result.set(callable.call());
            } catch (Exception e) {
                error.set(e);
            } finally {
                latch.countDown();
            }
        });
        latch.await(30, TimeUnit.SECONDS);
        if (error.get() != null) throw error.get();
        return result.get();
    }

    private <T> T onUi(Callable<T> callable) throws Exception {
        return onUi(activity, callable);
    }

    static ShellResult shell(String command, long timeoutMs) {
        ShellResult result = new ShellResult();
        Process process = null;
        try {
            process = new ProcessBuilder("sh", "-c", command)
                    .redirectErrorStream(true)
                    .start();
            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                result.timedOut = true;
                process.destroyForcibly();
            }
            result.output = readAll(process.getInputStream(), 20000);
            result.exitCode = finished ? process.exitValue() : -1;
        } catch (Throwable error) {
            result.output = error.getClass().getSimpleName() + ": " + message(error);
        } finally {
            if (process != null) process.destroy();
        }
        return result;
    }

    static String readAll(InputStream stream, int limit) throws IOException {
        if (stream == null) return "";
        StringBuilder out = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream))) {
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) >= 0) {
                out.append(buffer, 0, count);
                if (out.length() >= limit) break;
            }
        }
        if (out.length() > limit) out.setLength(limit);
        return out.toString().trim();
    }

    static Result shellResult(String summary, ShellResult result) {
        if (result.exitCode == 0 && !result.timedOut) {
            return ok(result.output.isEmpty() ? summary : result.output,
                    safeJson("output", result.output, "exit_code", result.exitCode));
        }
        return err(summary + " 失败: " + result.output);
    }

    static Result ok(String summary, JSONObject data) {
        Result result = new Result();
        result.summary = summary;
        result.content = data == null ? "{}" : data.toString();
        return result;
    }

    static Result err(String message) {
        Result result = new Result();
        result.error = true;
        result.summary = message;
        try {
            result.content = new JSONObject().put("error", message).toString();
        } catch (Exception ignored) {
            result.content = "{\"error\":\"unknown\"}";
        }
        return result;
    }

    static JSONObject safeJson(Object... pairs) {
        JSONObject object = new JSONObject();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            try {
                object.put(String.valueOf(pairs[i]), pairs[i + 1]);
            } catch (Exception ignored) {
            }
        }
        return object;
    }

    static String str(JSONObject object, String key, String fallback) {
        if (object == null) return fallback;
        String value = object.optString(key, fallback);
        return value == null ? fallback : value;
    }

    static boolean bool(JSONObject object, String key, boolean fallback) {
        return object == null ? fallback : object.optBoolean(key, fallback);
    }

    static JSONArray array(JSONObject object, String key) {
        JSONArray array = object == null ? null : object.optJSONArray(key);
        return array == null ? new JSONArray() : array;
    }

    private Result knowledge(JSONObject args) {
        KnowledgeStore store = KnowledgeStore.getInstance(activity);
        String action = args.optString("action", "list").trim().toLowerCase(Locale.ROOT);
        String topic = args.optString("topic", "").trim();
        String content = args.optString("content", "").trim();
        String query = args.optString("query", "").trim();
        Result result = new Result();
        try {
            if ("add".equals(action) || "update".equals(action) || "remember".equals(action)) {
                if (topic.isEmpty()) return err("topic 不能为空");
                if (content.isEmpty()) return err("content 不能为空");
                store.apply("add".equals(action) ? "add" : "update", topic, content, "agent");
                result.content = new JSONObject().put("ok", true)
                        .put("topic", topic).toString();
                result.summary = "已记住 " + topic;
                return result;
            }
            if ("delete".equals(action) || "forget".equals(action)) {
                if (topic.isEmpty()) return err("topic 不能为空");
                store.apply("delete", topic, "", "agent");
                result.content = new JSONObject().put("ok", true).toString();
                result.summary = "已删除 " + topic;
                return result;
            }
            List<KnowledgeStore.Entry> entries = store.list();
            JSONArray out = new JSONArray();
            String needle = query.toLowerCase(Locale.ROOT);
            for (KnowledgeStore.Entry entry : entries) {
                if (!needle.isEmpty()
                        && !entry.topic.toLowerCase(Locale.ROOT).contains(needle)
                        && !entry.content.toLowerCase(Locale.ROOT).contains(needle)) {
                    continue;
                }
                out.put(new JSONObject()
                        .put("topic", entry.topic)
                        .put("content", entry.content)
                        .put("source", entry.source));
                if (out.length() >= 20) break;
            }
            result.content = new JSONObject().put("entries", out).toString();
            result.summary = out.length() + " 条记忆";
            return result;
        } catch (Exception error) {
            return err("知识库操作失败: " + message(error));
        }
    }

    private Result memorySearch(JSONObject args) {
        String query = args.optString("query", "").trim();
        if (query.isEmpty()) return err("query 不能为空");
        int top = Math.max(1, Math.min(20, args.optInt("top_k", 5)));
        MemoryService service = MemoryService.get(activity);
        List<MemoryService.Hit> hits = service.search(query, top, "agent", true);
        Result result = new Result();
        try {
            JSONArray array = new JSONArray();
            java.util.Set<String> hitIds = new java.util.HashSet<>();
            for (MemoryService.Hit hit : hits) {
                hitIds.add(hit.memory.id);
                array.put(new JSONObject()
                        .put("id", hit.memory.id)
                        .put("content", hit.memory.content)
                        .put("type", hit.memory.type)
                        .put("source", hit.memory.source)
                        .put("score", Math.round(hit.rrf * 10000) / 10000.0));
            }
            JSONArray conflicts = new JSONArray();
            for (MemoryStore.Conflict conflict : service.conflicts()) {
                if (!"open".equals(conflict.status)) continue;
                boolean related = hitIds.contains(conflict.newMemoryId);
                for (String oldId : conflict.oldMemoryIds.split(",")) {
                    if (hitIds.contains(oldId)) {
                        related = true;
                        break;
                    }
                }
                if (!related) continue;
                conflicts.put(new JSONObject()
                        .put("id", conflict.id)
                        .put("new_memory_id", conflict.newMemoryId)
                        .put("old_memory_ids", conflict.oldMemoryIds));
            }
            result.content = new JSONObject()
                    .put("memories", array)
                    .put("conflicts", conflicts)
                    .toString();
            result.summary = hits.size() + " 条相关记忆"
                    + (conflicts.length() > 0 ? "，" + conflicts.length() + " 条冲突" : "");
        } catch (Exception error) {
            return err("记忆搜索失败: " + message(error));
        }
        return result;
    }

    private Result memoryAdd(JSONObject args) {
        String content = args.optString("content", "").trim();
        if (content.isEmpty()) return err("content 不能为空");
        String type = args.optString("type", "fact");
        String scope = args.optString("scope", "user");
        String source = args.optString("source", "agent");
        MemoryService.AddResult added = MemoryService.get(activity)
                .add(content, type, scope, source, "agent");
        if (added.memory == null) return err("记忆写入失败");
        Result result = new Result();
        try {
            JSONArray related = new JSONArray();
            for (MemoryService.Hit hit : added.related) {
                related.put(new JSONObject()
                        .put("id", hit.memory.id)
                        .put("content", hit.memory.content)
                        .put("score", Math.round(hit.rrf * 10000) / 10000.0));
            }
            result.content = new JSONObject()
                    .put("id", added.memory.id)
                    .put("content", added.memory.content)
                    .put("related", related)
                    .put("conflict_id", added.conflictId)
                    .toString();
            result.summary = added.related.isEmpty()
                    ? "已记住"
                    : "已记住，发现 " + added.related.size() + " 条相关记忆";
        } catch (Exception error) {
            return err("记忆写入失败: " + message(error));
        }
        return result;
    }

    private Result memoryDelete(JSONObject args) {
        String id = args.optString("id", "").trim();
        if (id.isEmpty()) return err("id 不能为空");
        boolean deleted = MemoryService.get(activity).softDelete(id, "agent");
        if (!deleted) return err("没有找到这条记忆");
        Result result = new Result();
        try {
            result.content = new JSONObject().put("ok", true).put("id", id).toString();
            result.summary = "已删除记忆";
        } catch (Exception error) {
            return err("删除失败: " + message(error));
        }
        return result;
    }

    private static JSONObject p(String type, String description) throws JSONException {
        return new JSONObject().put("type", type).put("description", description);
    }

    private static JSONObject e(String description, String... values) throws JSONException {
        JSONArray array = new JSONArray();
        for (String value : values) array.put(value);
        return new JSONObject().put("type", "string")
                .put("description", description)
                .put("enum", array);
    }

    private static JSONObject a(String description) throws JSONException {
        return new JSONObject().put("type", "array")
                .put("description", description)
                .put("items", new JSONObject().put("type", "string"));
    }

    private static JSONObject tool(String name, String description,
                                   String[] required, JSONObject properties) throws JSONException {
        JSONObject function = new JSONObject()
                .put("name", name)
                .put("description", description);
        JSONObject parameters = new JSONObject()
                .put("type", "object")
                .put("properties", properties);
        if (required != null && required.length > 0) {
            JSONArray array = new JSONArray();
            for (String item : required) array.put(item);
            parameters.put("required", array);
        }
        function.put("parameters", parameters);
        return new JSONObject().put("type", "function").put("function", function);
    }

    private static int percent(int value, int max) {
        return max <= 0 ? 0 : Math.round(value * 100f / max);
    }

    private static String ringerName(int mode) {
        return mode == AudioManager.RINGER_MODE_SILENT ? "silent"
                : mode == AudioManager.RINGER_MODE_VIBRATE ? "vibrate" : "normal";
    }

    private static String dndName(int filter) {
        switch (filter) {
            case NotificationManager.INTERRUPTION_FILTER_PRIORITY: return "priority";
            case NotificationManager.INTERRUPTION_FILTER_NONE: return "none";
            case NotificationManager.INTERRUPTION_FILTER_ALARMS: return "alarms";
            default: return "all";
        }
    }

    private static int dayValue(String day) {        switch (day.toLowerCase(Locale.ROOT)) {
            case "mon": return java.util.Calendar.MONDAY;
            case "tue": return java.util.Calendar.TUESDAY;
            case "wed": return java.util.Calendar.WEDNESDAY;
            case "thu": return java.util.Calendar.THURSDAY;
            case "fri": return java.util.Calendar.FRIDAY;
            case "sat": return java.util.Calendar.SATURDAY;
            case "sun": return java.util.Calendar.SUNDAY;
            default: return -1;
        }
    }

    private static String message(Throwable error) {
        return error.getMessage() == null ? "" : error.getMessage();
    }
}
