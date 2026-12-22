package com.cream.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The proactive loop: wake the planner with context, let it decide whether
 * to speak or stay silent, then learn from DO / LATER / CLOSE.
 */
final class ProactiveEngine {

    static final String PREFIX = "proactive:";
    static final String ACTION_TICK = "com.cream.launcher.PROACTIVE_TICK";
    static final String ACTION_MORNING = "com.cream.launcher.PROACTIVE_MORNING";
    static final String ACTION_REMIND = "com.cream.launcher.PROACTIVE_REMIND";
    static final String EXTRA_REMINDER_ID = "reminder_id";

    static final String CAT_MORNING = "morning";
    static final String CAT_CALENDAR = "calendar";
    static final String CAT_TASK = "task";
    static final String CAT_NOTIFICATION = "notification";
    static final String CAT_LOCATION = "location";
    static final String CAT_IDLE = "idle";
    static final String CAT_HEARTBEAT = "heartbeat";
    static final String CAT_DEBUG = "debug";
    static final String CAT_PREFERENCE = "preference";
    static final String CAT_REMINDER = "reminder";
    static final String CAT_SCREENSHOT = "screenshot";

    private static final String TAG = "CreamProactive";
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String ENDPOINT =
            "https://opencode.ai/zen/go/v1/chat/completions";
    private static final String MODEL = "deepseek-v4.1-flash";
    private static final String CHANNEL = "proactive_cards";
    private static final int CHANNEL_ID = 9200;

    private static final long MINUTE = 60_000L;
    private static final long HOUR = 60L * MINUTE;
    private static final long DAY = 24L * HOUR;

    private static final String[] CATEGORIES = {
            CAT_MORNING, CAT_CALENDAR, CAT_TASK, CAT_NOTIFICATION,
            CAT_LOCATION, CAT_IDLE, CAT_HEARTBEAT, CAT_PREFERENCE, CAT_REMINDER
    };

    interface Listener {
        void onProactiveChanged();
    }

    static final class Ctx {
        String greeting = "";
        String weather = "";
        String location = "";
        String nextEvent = "";
        String nextEventTime = "";
        String nextEventLocation = "";
        long nextEventAt;
        String appPackage = "";
        boolean charging;
        boolean quiet;
        boolean busy;
        int screenTimeMinutes;
        int unlocks;
        final List<String> events = new ArrayList<>();
        final List<String> tasks = new ArrayList<>();
        final List<String> reminders = new ArrayList<>();
        final List<String> memories = new ArrayList<>();
        final List<String> recent = new ArrayList<>();
        final List<String> topApps = new ArrayList<>();

        boolean hasSignal() {
            return !events.isEmpty() || !tasks.isEmpty()
                    || !memories.isEmpty() || nextEventAt > 0;
        }
    }

    private static final class CalendarItem {
        String id = "";
        String title = "";
        String location = "";
        long start;
        long end;
        String source = "local";
    }

    private static final class PlanResult {
        final boolean skip;
        final ProactiveStore.Suggestion suggestion;
        final String assistantText;

        PlanResult(boolean skip, ProactiveStore.Suggestion suggestion,
                   String assistantText) {
            this.skip = skip;
            this.suggestion = suggestion;
            this.assistantText = assistantText == null ? "" : assistantText;
        }
    }

    private static volatile ProactiveEngine instance;

    private final Context context;
    private final ProactiveStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;
    private WeakReference<MainActivity> activityRef;
    private Listener listener;
    private BroadcastReceiver userPresentReceiver;
    private boolean receiverRegistered;
    private volatile boolean idleRunning;
    private long lastIdleAt;
    private volatile int revision;
    private volatile boolean thinking;
    private volatile long lastTickAt;
    private volatile long lastWakeAt;
    private long busyCheckedAt;
    private boolean busyCached;
    private final Runnable debugTicker = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            if (!debugLoopEnabled()) return;
            MainActivity activity = activityRef == null ? null : activityRef.get();
            if (activity == null || !activity.hasWindowFocus() || thinking) {
                main.postDelayed(this, MINUTE);
                return;
            }
            onTick(true);
            scheduleTick();
            main.postDelayed(this, MINUTE);
        }
    };

    static synchronized ProactiveEngine get(Context context) {
        if (instance == null) {
            instance = new ProactiveEngine(context.getApplicationContext());
        }
        return instance;
    }

    private ProactiveEngine(Context context) {
        this.context = context;
        this.store = ProactiveStore.get(context);
        this.prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    void attach(MainActivity activity, Listener listener) {
        this.activityRef = new WeakReference<>(activity);
        this.listener = listener;
        registerUserPresent();
        LocationTracker.get(context).start();
        worker.execute(() -> {
            lastWakeAt = System.currentTimeMillis();
            store.abandonStaleEvents(System.currentTimeMillis() - 5 * MINUTE);
            dedupeOpenTodos();
            resolveDuplicateCards();
            store.prune();
            int cleaned = MemoryService.get(context).store()
                    .deletePendingCreamPreferences();
            if (cleaned > 0) {
                prefs.edit().remove("pref_active").apply();
                Log.i(TAG, "removed " + cleaned + " canned preference questions");
                bumpRevision();
            }
            NotificationAnalyzer.get(context).migratePendingPreferences();
            dismissNotificationDerivedCards();
            scheduleTick();
            scheduleMorning();
            restoreReminders();
            main.postDelayed(this::onTick, 25_000L);
            main.postDelayed(this::onUserPresent, 8_000L);
            if (debugLoopEnabled() && activityRef.get() == activity) {
                main.removeCallbacks(debugTicker);
                main.post(debugTicker);
            }
        });
    }

    void detach(MainActivity activity) {
        MainActivity current = activityRef == null ? null : activityRef.get();
        if (activity != null && current != null && current != activity) {
            return;
        }
        main.removeCallbacks(debugTicker);
        unregisterUserPresent();
        this.listener = null;
        this.activityRef = null;
    }

    int revision() {
        return revision;
    }

    /** True while the proactive planner is thinking. */
    boolean isThinking() {
        return thinking;
    }

    private void setThinking(boolean value) {
        if (thinking == value) return;
        thinking = value;
        main.post(() -> {
            if (listener != null) listener.onProactiveChanged();
        });
    }

    List<ProactiveStore.Suggestion> recentSuggestions(int limit) {
        return store.recentSuggestions(limit);
    }

    List<ProactiveStore.Suggestion> recentHeartbeatThreads(int limit) {
        return store.recentHeartbeatThreads(limit);
    }

    /** LLM-designed buttons, or a safe primary + later + archive fallback. */
    JSONArray actionsFor(ProactiveStore.Suggestion suggestion) {
        if (suggestion == null) return new JSONArray();
        JSONArray clean = new JSONArray();
        try {
            clean = ReportActions.sanitize(new JSONArray(
                    suggestion.actions == null || suggestion.actions.isEmpty()
                            ? "[]" : suggestion.actions));
        } catch (Exception ignored) {
        }
        if (clean.length() > 0) {
            return ReportActions.withClose(withoutTrackedTodoActions(clean,
                    suggestion.category));
        }
        JSONArray fallback = new JSONArray();
        try {
            if (!suggestion.action.isEmpty() && !"none".equals(suggestion.action)) {
                String label = suggestion.actionLabel == null
                        || suggestion.actionLabel.isEmpty()
                        ? ReportActions.defaultLabel(suggestion.action)
                        : suggestion.actionLabel;
                JSONObject primary = new JSONObject().put("label", label)
                        .put("function", suggestion.action);
                JSONObject args = parse(suggestion.actionArgs);
                if (args.length() > 0) primary.put("args", args);
                fallback.put(primary);
            } else {
                fallback.put(new JSONObject().put("label", "GOT IT")
                        .put("function", ReportActions.NONE));
            }
            fallback.put(new JSONObject().put("label", "LATER")
                    .put("function", ReportActions.DEFER)
                    .put("args", new JSONObject().put("minutes", 240)));
            fallback.put(new JSONObject().put("label", "CLOSE")
                    .put("function", ReportActions.DISMISS));
        } catch (Exception ignored) {
        }
        return ReportActions.withClose(withoutTrackedTodoActions(fallback,
                suggestion.category));
    }

    /**
     * Idle and task cards are about things that already exist. They must not
     * offer to add a todo again; use the todo list instead. This is a policy
     * by card source, not a text-similarity guess.
     */
    private static JSONArray withoutTrackedTodoActions(JSONArray actions,
                                                       String category) {
        if (actions == null || actions.length() == 0) return actions;
        if (!CAT_IDLE.equals(category) && !CAT_TASK.equals(category)
                && !CAT_HEARTBEAT.equals(category) && !CAT_DEBUG.equals(category)) {
            return actions;
        }
        JSONArray out = new JSONArray();
        boolean hasTasks = false;
        boolean removed = false;
        for (int i = 0; i < actions.length(); i++) {
            JSONObject action = actions.optJSONObject(i);
            if (action == null) continue;
            String function = action.optString("function", "");
            if (ReportActions.TODO.equals(function)) {
                removed = true;
                continue;
            }
            if (ReportActions.OPEN_TASKS.equals(function)) hasTasks = true;
            out.put(action);
        }
        if (removed && !hasTasks && out.length() < ReportActions.MAX) {
            try {
                out.put(new JSONObject().put("label", "看全部待办")
                        .put("function", ReportActions.OPEN_TASKS));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    void archive(ProactiveStore.Suggestion suggestion) {
        if (suggestion == null) return;
        store.setSuggestionStatus(suggestion.id, "archived", 0L);
        store.setEventStatus(suggestion.eventId, "archived");
        prefs.edit().putLong("proactive_last_shown", System.currentTimeMillis()).apply();
        resolveRelated(suggestion);
        bumpRevision();
    }

    /** Closes a card without creating a task, reminder or memory. */
    void dismiss(ProactiveStore.Suggestion suggestion) {
        if (suggestion == null) return;
        store.setSuggestionStatus(suggestion.id, "dismissed", 0L);
        store.setEventStatus(suggestion.eventId, "dismissed");
        prefs.edit().putLong("proactive_last_shown", System.currentTimeMillis()).apply();
        resolveRelated(suggestion);
        bumpRevision();
    }

    List<ProactiveStore.Suggestion> pendingSuggestions(int limit) {
        return store.pendingSuggestions(limit);
    }

    ProactiveStore.Suggestion suggestion(String id) {
        return store.suggestion(id);
    }

    List<ProactiveStore.Event> events(int limit) {
        return store.events(limit);
    }

    List<ProactiveStore.Stat> stats() {
        return store.stats(System.currentTimeMillis() - 7 * DAY);
    }

    // ------------------------------------------------------------------
    // settings
    // ------------------------------------------------------------------

    String level() {
        return prefs.getString("proactive_level", "normal");
    }

    String cycleLevel() {
        String next;
        switch (level()) {
            case "off": next = "gentle"; break;
            case "gentle": next = "normal"; break;
            case "normal": next = "aggressive"; break;
            default: next = "off"; break;
        }
        prefs.edit().putString("proactive_level", next).apply();
        return next;
    }

    boolean quietEnabled() {
        return prefs.getBoolean("proactive_quiet", true);
    }

    boolean debugLoopEnabled() {
        return prefs.getBoolean("proactive_debug_loop", false);
    }

    /** Toggles the one-minute debug tick and reschedules the alarm. */
    void toggleDebugLoop() {
        boolean enabled = !debugLoopEnabled();
        prefs.edit().putBoolean("proactive_debug_loop", enabled).apply();
        main.removeCallbacks(debugTicker);
        if (enabled) {
            main.post(debugTicker);
        }
        worker.execute(this::scheduleTick);
    }

    String quietLabel() {
        if (!quietEnabled()) return "OFF";
        return String.format(Locale.ENGLISH, "%02d:00–%02d:00",
                prefs.getInt("proactive_quiet_start", 23),
                prefs.getInt("proactive_quiet_end", 7));
    }

    void toggleQuiet() {
        prefs.edit().putBoolean("proactive_quiet", !quietEnabled()).apply();
    }

    /** Cycles through common quiet windows, ending with OFF. */
    void cycleQuiet() {
        if (!quietEnabled()) {
            prefs.edit().putBoolean("proactive_quiet", true)
                    .putInt("proactive_quiet_start", 23)
                    .putInt("proactive_quiet_end", 7).apply();
            return;
        }
        int start = prefs.getInt("proactive_quiet_start", 23);
        int end = prefs.getInt("proactive_quiet_end", 7);
        if (start == 23 && end == 7) {
            prefs.edit().putInt("proactive_quiet_start", 22)
                    .putInt("proactive_quiet_end", 6).apply();
        } else if (start == 22 && end == 6) {
            prefs.edit().putInt("proactive_quiet_start", 0)
                    .putInt("proactive_quiet_end", 8).apply();
        } else {
            prefs.edit().putBoolean("proactive_quiet", false).apply();
        }
    }

    String levelLabel() {
        switch (level()) {
            case "off": return "OFF";
            case "gentle": return "GENTLE · 2/H";
            case "aggressive": return "AGGRESSIVE · 12/H";
            default: return "NORMAL · 6/H";
        }
    }

    String minGapLabel() {
        if ("off".equals(level())) return "OFF";
        long minutes = minGapMs() / MINUTE;
        return minutes + " MIN";
    }

    boolean calendarAccess() {
        return hasCalendarPermission();
    }

    boolean locationAccess() {
        return hasLocationPermission();
    }

    void toggleCuriosity() {
        prefs.edit().putBoolean("pref_curiosity", !curious()).apply();
    }

    /** Removes past cards and events; settings, reminders and answers stay. */
    void clearHistory() {
        try {
            android.database.sqlite.SQLiteDatabase db = store.getWritableDatabase();
            db.delete("events", null, null);
            db.delete("suggestions", null, null);
            db.delete("heartbeat_threads", null, null);
            prefs.edit().remove("proactive_last_shown").apply();
            bumpRevision();
        } catch (Exception error) {
            Log.w(TAG, "clear history failed", error);
        }
    }

    boolean categoryEnabled(String category) {
        return prefs.getBoolean("proactive_cat_" + category, true);
    }

    void toggleCategory(String category) {
        prefs.edit().putBoolean("proactive_cat_" + category,
                !categoryEnabled(category)).apply();
    }

    static String[] categories() {
        return CATEGORIES.clone();
    }

    static String categoryLabel(String category) {
        switch (category) {
            case CAT_MORNING: return "MORNING BRIEF";
            case CAT_CALENDAR: return "CALENDAR";
            case CAT_TASK: return "TASKS";
            case CAT_NOTIFICATION: return "NOTIFICATIONS";
            case CAT_LOCATION: return "LOCATION";
            case CAT_IDLE: return "IDLE CHECK-IN";
            case CAT_HEARTBEAT: return "HEARTBEAT";
            case CAT_DEBUG: return "DEBUG";
            case CAT_PREFERENCE: return "PREFERENCE QUESTIONS";
            case CAT_REMINDER: return "REMINDERS";
            default: return category.toUpperCase(Locale.ROOT);
        }
    }

    private static String sourceLabel(String kind) {
        switch (kind) {
            case CAT_MORNING: return "早晨简报";
            case CAT_CALENDAR: return "新日程";
            case CAT_TASK: return "已有待办（用户已经记录过）";
            case CAT_NOTIFICATION: return "新通知";
            case CAT_LOCATION: return "位置变化";
            case CAT_IDLE: return "首页空闲观察（不是待办事项）";
            case CAT_HEARTBEAT: return "定时心跳（不是任务）";
            case CAT_DEBUG: return "调试唤醒（不是任务）";
            case CAT_PREFERENCE: return "偏好提问";
            case CAT_REMINDER: return "提醒到期";
            case CAT_SCREENSHOT: return "截图分析";
            default: return kind;
        }
    }

    private int hourlyLimit() {
        switch (level()) {
            case "off": return 0;
            case "gentle": return 2;
            case "aggressive": return 12;
            default: return 6;
        }
    }

    private long minGapMs() {
        switch (level()) {
            case "off": return Long.MAX_VALUE;
            case "gentle": return 20 * MINUTE;
            case "aggressive": return 3 * MINUTE;
            default: return 8 * MINUTE;
        }
    }

    boolean curious() {
        return prefs.getBoolean("pref_curiosity", true);
    }

    private boolean isQuietNow() {
        if (!quietEnabled()) return false;
        int start = prefs.getInt("proactive_quiet_start", 23);
        int end = prefs.getInt("proactive_quiet_end", 7);
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (start == end) return false;
        if (start < end) return hour >= start && hour < end;
        return hour >= start || hour < end;
    }

    private boolean isBusyNow() {
        long now = System.currentTimeMillis();
        if (now - busyCheckedAt < 2 * MINUTE) return busyCached;
        busyCheckedAt = now;
        busyCached = false;
        try {
            MiniAppStore local = new MiniAppStore(context);
            for (MiniAppStore.CalendarEvent event : local.eventsOn(MiniAppStore.today())) {
                long start = localEventAt(event);
                if (start <= 0) continue;
                if (now >= start && now < start + HOUR) {
                    busyCached = true;
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        if (hasCalendarPermission()) {
            try {
                long begin = now - 2 * HOUR;
                long end = now + 2 * HOUR;
                Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
                ContentUris.appendId(builder, begin);
                ContentUris.appendId(builder, end);
                try (android.database.Cursor cursor = context.getContentResolver().query(
                        builder.build(),
                        new String[]{CalendarContract.Instances.BEGIN,
                                CalendarContract.Instances.END},
                        CalendarContract.Instances.ALL_DAY + "=0",
                        null, null)) {
                    if (cursor != null) {
                        while (cursor.moveToNext()) {
                            if (cursor.getLong(0) <= now && cursor.getLong(1) > now) {
                                busyCached = true;
                                break;
                            }
                        }
                    }
                }
            } catch (SecurityException ignored) {
            } catch (Exception ignored) {
            }
        }
        return busyCached;
    }

    void recordPreferenceAsked(String candidateId) {
        prefs.edit().putLong("proactive_last_shown", System.currentTimeMillis()).apply();
        store.logEvent(CAT_PREFERENCE, "pref:" + candidateId,
                "Preference question", "", "shown");
        bumpRevision();
    }

    boolean canShowPreference(String candidateId) {
        return allow(CAT_PREFERENCE, "pref:" + candidateId, false, false);
    }

    // ------------------------------------------------------------------
    // trigger entry points
    // ------------------------------------------------------------------

    void onHomeIdle() {
        long now = System.currentTimeMillis();
        if (idleRunning || now - lastIdleAt < MINUTE) return;
        if (now - prefs.getLong("proactive_idle_skip_at", 0L) < 15 * MINUTE) return;
        idleRunning = true;
        lastIdleAt = now;
        worker.execute(() -> {
            try {
                if (!pendingSuggestions(1).isEmpty()) return;
                Ctx ctx = buildContext(CAT_IDLE, "");
                runEvent(CAT_IDLE, CAT_IDLE, "idle:" + minuteBucket(now),
                        "Idle check",
                        "No specific event. This is an optional check-in; skip is fine.",
                        ctx, false, false);
            } finally {
                idleRunning = false;
            }
        });
    }

    /**
     * Notification content is owned by NotificationAnalyzer / the notification
     * report. Proactive cards must not re-post the same event as a heartbeat
     * or notification card. Retire existing pending cards that duplicate a
     * notification report or were created from notification input.
     */
    private void dismissNotificationDerivedCards() {
        try {
            List<NotificationInsights.Insight> insights =
                    NotificationInsights.getInstance(context).list();
            boolean changed = false;
            for (ProactiveStore.Suggestion suggestion : store.pendingSuggestions(60)) {
                if (suggestion == null) continue;
                boolean drop = CAT_NOTIFICATION.equals(suggestion.category)
                        || CAT_PREFERENCE.equals(suggestion.category);
                if (!drop && (CAT_HEARTBEAT.equals(suggestion.category)
                        || CAT_IDLE.equals(suggestion.category)
                        || CAT_DEBUG.equals(suggestion.category)
                        || CAT_MORNING.equals(suggestion.category))) {
                    String cardText = (suggestion.title == null ? ""
                            : suggestion.title) + "\n"
                            + (suggestion.body == null ? "" : suggestion.body);
                    for (NotificationInsights.Insight insight : insights) {
                        if (insight == null) continue;
                        String noticeText = (insight.headline == null ? ""
                                : insight.headline) + "\n"
                                + (insight.summary == null ? "" : insight.summary);
                        if (similarText(cardText, noticeText)) {
                            drop = true;
                            break;
                        }
                    }
                }
                if (!drop) continue;
                store.setSuggestionStatus(suggestion.id, "dismissed", 0L);
                store.setEventStatus(suggestion.eventId, "dismissed");
                changed = true;
            }
            if (changed) bumpRevision();
        } catch (Exception error) {
            Log.w(TAG, "dismiss notification-derived cards failed", error);
        }
    }

    void onScreenshot(String path) {
        store.logEvent(CAT_SCREENSHOT, path == null ? "" : path,
                "Screenshot captured", "", "agent");
    }

    void onSystemBroadcast(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (ReportActions.ACTION_DEFER.equals(action)) {
            ReportActions.restoreDeferred(context,
                    intent.getStringExtra(ReportActions.EXTRA_REPORT_ID));
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            onBoot();
        } else if (ACTION_TICK.equals(action)) {
            scheduleTick();
            onTick();
        } else if (ACTION_MORNING.equals(action)) {
            scheduleMorning();
            runMorning(false);
        } else if (ACTION_REMIND.equals(action)) {
            String id = intent.getStringExtra(EXTRA_REMINDER_ID);
            deliverReminder(id);
        }
    }

    void onUserPresent() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (hour >= 6 && hour < 11) {
            runMorning(false);
        }
    }

    void onTick() {
        onTick(false);
    }

    private void onTick(boolean debug) {
        long now = System.currentTimeMillis();
        if (!debug && now - lastTickAt < 20_000L) return;
        lastTickAt = now;
        worker.execute(() -> {
            try {
                if (store.restoreDeferredSuggestions(now) > 0) bumpRevision();
                checkReminders();
                UsageArchive.get(context).syncAsync();
                if (debug) {
                    if (!thinking) debugPulse();
                } else {
                    checkCalendar();
                    checkTasks();
                    checkLocation();
                    int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                    if (hour >= 6 && hour < 11) runMorning(false);
                    if (System.currentTimeMillis() - lastWakeAt >= 25 * MINUTE) {
                        Ctx ctx = buildContext(CAT_HEARTBEAT, "");
                        runEvent(CAT_HEARTBEAT, CAT_HEARTBEAT,
                                "heartbeat:" + minuteBucket(now),
                                "Heartbeat",
                                "A periodic check. There is no expected card; skip is fine.",
                                ctx, false, false);
                    }
                }
                store.prune();
            } catch (Exception error) {
                Log.w(TAG, "tick failed", error);
            }
        });
    }

    /**
     * Debug mode: one planned wake every minute. The model may skip; the
     * previous debug card is only retired after a new card lands.
     */
    private void debugPulse() {
        long now = System.currentTimeMillis();
        Ctx ctx = buildContext(CAT_DEBUG, "");
        boolean shown = runEvent(CAT_DEBUG, CAT_DEBUG, "debug:pulse:" + now,
                "Debug wake",
                "One-minute debug wake. There is no expected card; skip is allowed.",
                ctx, true, true);
        if (shown) {
            store.archivePendingFingerprintsBefore("debug:pulse:", now);
            bumpRevision();
        }
    }

    private void runMorning(boolean force) {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (!force && (hour < 6 || hour >= 11)) return;
        String today = dateKey();
        if (!force && today.equals(prefs.getString("proactive_morning_date", ""))) {
            return;
        }
        prefs.edit().putString("proactive_morning_date", today).apply();
        worker.execute(() -> {
            Ctx ctx = buildContext(CAT_MORNING, "Start of the day.");
            runEvent(CAT_MORNING, CAT_MORNING, "morning:" + today,
                    "Morning", "Start of the day. A short check-in is optional.",
                    ctx, true, force);
        });
    }

    private void checkCalendar() {
        CalendarItem next = nextCalendarItem();
        if (next == null) return;
        long now = System.currentTimeMillis();
        if (next.start - now > 45 * MINUTE || next.start <= now) return;
        Ctx ctx = buildContext(CAT_CALENDAR, next.title);
        String fingerprint = "calendar:" + next.source + ":" + next.id + ":"
                + next.start;
        runEvent(CAT_CALENDAR, CAT_CALENDAR, fingerprint,
                next.title,
                "Upcoming calendar event at " + time(next.start)
                        + (next.location.isEmpty() ? "" : " · " + next.location)
                        + ". This is a new event; it may or may not need a card.",
                ctx, true, false);
    }

    private void checkTasks() {
        long now = System.currentTimeMillis();
        MiniAppStore todos = new MiniAppStore(context);
        for (MiniAppStore.Todo todo : todos.todos()) {
            if (todo.done) continue;
            if (now - todo.created < 3 * HOUR) continue;
            String fingerprint = "task:" + todo.id;
            if (store.latestFingerprint(fingerprint, now - 24 * HOUR) != null) {
                return;
            }
            Ctx ctx = buildContext(CAT_TASK, todo.text);
            runEvent(CAT_TASK, CAT_TASK, fingerprint, todo.text,
                    "This is an existing todo and is already tracked. "
                            + "Mention or open it; never suggest adding it again.",
                    ctx, false, false);
            return;
        }
    }

    private void checkLocation() {
        if (!hasLocationPermission()) return;
        LocationTracker.get(context).start();
        LocationTracker.get(context).captureNow();
        long now = System.currentTimeMillis();
        if (now - prefs.getLong("proactive_location_at", 0L) < 20 * MINUTE) return;
        Location location = lastLocation();
        if (location == null) return;
        prefs.edit().putLong("proactive_location_at", now).apply();
        double lat = prefs.getFloat("proactive_home_lat", 0f);
        double lng = prefs.getFloat("proactive_home_lng", 0f);
        boolean charging = isCharging();
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (lat == 0 && lng == 0) {
            if (charging && (hour >= 22 || hour < 6)) {
                prefs.edit().putFloat("proactive_home_lat", (float) location.getLatitude())
                        .putFloat("proactive_home_lng", (float) location.getLongitude())
                        .apply();
            }
            return;
        }
        Location home = new Location("home");
        home.setLatitude(lat);
        home.setLongitude(lng);
        float distance = location.distanceTo(home);
        boolean far = prefs.getBoolean("proactive_location_far", false);
        String today = dateKey();
        if (!far && distance > 800f) {
            prefs.edit().putBoolean("proactive_location_far", true).apply();
            Ctx ctx = buildContext(CAT_LOCATION, "left home");
            runEvent(CAT_LOCATION, CAT_LOCATION, "location:left:" + today,
                    "Left home", "The phone moved away from the usual home location.",
                    ctx, false, false);
        } else if (far && distance < 250f) {
            prefs.edit().putBoolean("proactive_location_far", false).apply();
            Ctx ctx = buildContext(CAT_LOCATION, "arrived home");
            runEvent(CAT_LOCATION, CAT_LOCATION, "location:home:" + today,
                    "Arrived home", "The phone is back at the usual home location.",
                    ctx, false, false);
        }
    }

    private void checkReminders() {
        long now = System.currentTimeMillis();
        for (ProactiveStore.Reminder reminder : store.remindersDue(now)) {
            store.markReminderFired(reminder.id);
            postReminderNotification(reminder.id, reminder.title, reminder.body);
            ProactiveStore.Suggestion suggestion = new ProactiveStore.Suggestion();
            suggestion.id = UUID.randomUUID().toString();
            suggestion.fingerprint = "reminder:" + reminder.id;
            suggestion.category = CAT_REMINDER;
            suggestion.title = "提醒：" + reminder.title;
            suggestion.body = reminder.body == null || reminder.body.isEmpty()
                    ? "时间到了。" : reminder.body;
            suggestion.why = "你之前设置的提醒。";
            suggestion.action = "none";
            suggestion.actionLabel = "GOT IT";
            suggestion.priority = 5;
            suggestion.createdAt = now;
            suggestion.updatedAt = now;
            seedConversation(suggestion, now);
            store.insertSuggestion(suggestion);
            store.markSuggestionShown(suggestion.id);
            prefs.edit().putLong("proactive_last_shown", now).apply();
            store.logEvent(CAT_REMINDER, suggestion.fingerprint,
                    suggestion.title, suggestion.body, "shown");
            bumpRevision();
        }
    }

    // ------------------------------------------------------------------
    // core loop
    // ------------------------------------------------------------------

    private boolean runEvent(String kind, String category, String fingerprint,
                             String title, String detail, Ctx ctx, boolean urgent,
                             boolean force) {
        lastWakeAt = System.currentTimeMillis();
        long eventId = store.logEvent(kind, fingerprint, title, detail, "received");
        if (!force && !allow(category, fingerprint, urgent, false)) {
            store.setEventStatus(eventId, "suppressed");
            return false;
        }
        setThinking(true);
        try {
            PlanResult result;
            try {
                result = plan(kind, category, fingerprint, title, detail, ctx);
            } catch (Exception error) {
                Log.w(TAG, "plan failed", error);
                store.setEventStatus(eventId, "error");
                return false;
            }
            if (result == null) {
                store.setEventStatus(eventId, "error");
                return false;
            }
            if (result.skip) {
                long now = System.currentTimeMillis();
                if (CAT_IDLE.equals(kind)) {
                    prefs.edit().putLong("proactive_idle_skip_at", now).apply();
                }
                if (CAT_HEARTBEAT.equals(kind)) {
                    recordHeartbeatSkip(eventId, fingerprint, title, ctx, result, now);
                }
                store.setEventStatus(eventId, "skipped");
                bumpRevision();
                return false;
            }
            ProactiveStore.Suggestion suggestion = result.suggestion;
            if (suggestion == null) {
                store.setEventStatus(eventId, "skipped");
                bumpRevision();
                return false;
            }
            long now = System.currentTimeMillis();
            suggestion.id = UUID.randomUUID().toString();
            suggestion.eventId = eventId;
            suggestion.fingerprint = fingerprint;
            suggestion.category = category;
            suggestion.status = "pending";
            suggestion.createdAt = now;
            suggestion.updatedAt = now;
            if (suggestion.actionLabel.isEmpty()) {
                suggestion.actionLabel = "OK".equalsIgnoreCase(suggestion.action)
                        ? "GOT IT" : "DO IT";
            }
            if (CAT_HEARTBEAT.equals(category)) {
                seedHeartbeatConversation(suggestion, ctx, now);
            } else {
                seedConversation(suggestion, now);
            }
            store.insertSuggestion(suggestion);
            store.markSuggestionShown(suggestion.id);
            prefs.edit().putLong("proactive_last_shown", now).apply();
            store.setEventStatus(eventId, "shown");
            bumpRevision();
            Log.i(TAG, "shown " + category + " · " + suggestion.title);
            return true;
        } finally {
            setThinking(false);
        }
    }

    private static boolean similarText(String first, String second) {
        Set<String> a = topicTokens(first);
        Set<String> b = topicTokens(second);
        if (a.size() < 6 || b.size() < 6) return false;
        int common = 0;
        for (String token : a) {
            if (b.contains(token)) common++;
        }
        double overlap = common / (double) Math.min(a.size(), b.size());
        return common >= 6 && overlap >= 0.45;
    }

    private static Set<String> topicTokens(String text) {
        Set<String> tokens = new HashSet<>();
        if (text == null) return tokens;
        String normalized = text.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", "");
        for (int i = 0; i + 1 < normalized.length(); i++) {
            tokens.add(normalized.substring(i, i + 2));
        }
        return tokens;
    }

    private boolean allow(String category, String fingerprint, boolean urgent,
                          boolean forced) {
        if (forced) return true;
        if ("off".equals(level())) return false;
        if (CAT_PREFERENCE.equals(category) && !curious()) return false;
        if (!categoryEnabled(category)) return false;
        if (!urgent && (isQuietNow() || isBusyNow())) return false;
        long now = System.currentTimeMillis();
        if (now - prefs.getLong("proactive_last_shown", 0L) < minGapMs()) {
            return false;
        }
        if (store.countSince(now - HOUR) >= hourlyLimit()) return false;
        if (fingerprint != null && !fingerprint.isEmpty()) {
            ProactiveStore.Suggestion prior = store.latestFingerprint(
                    fingerprint, now - 30 * DAY);
            if (prior != null && ("never".equals(prior.status)
                    || now - prior.createdAt < 6 * HOUR)) {
                return false;
            }
        }
        long last = store.lastCategoryAt(category);
        long gap = CAT_PREFERENCE.equals(category) ? 15 * MINUTE
                : CAT_IDLE.equals(category) ? 10 * MINUTE
                : CAT_HEARTBEAT.equals(category) ? 20 * MINUTE : 2 * HOUR;
        if (CAT_PREFERENCE.equals(category)) {
            long asked = prefs.getLong("pref_last_ask", 0L);
            if (asked > 0 && now - asked < gap) return false;
        }
        return last <= 0 || now - last >= gap;
    }

    private PlanResult plan(String kind, String category,
                            String fingerprint, String title,
                            String detail, Ctx ctx) {
        ProviderStore.Config provider = ProviderStore.active(context);
        if (provider == null || !provider.usable()) return null;
        try {
            return planWithModel(provider, kind, category, title, detail, ctx);
        } catch (Exception error) {
            Log.w(TAG, "planner failed", error);
            return null;
        }
    }

    private PlanResult planWithModel(ProviderStore.Config provider, String kind,
                                     String category, String title,
                                     String detail, Ctx ctx)
            throws Exception {
        String system = "你是棱跃的主动层，住在用户手机桌面里。"
                + "你决定现在是否值得出现，不执行消息、付款或删除。\n"
                + "只输出一个 JSON 对象，不要 Markdown：\n"
                + "{\"decide\":\"skip|card\",\"title\":\"短标题，24字内\","
                + "\"body\":\"一到两句具体的话，120字内\",\"why\":\"为什么现在，60字内\","
                + "\"action\":\"none|todo|reminder|memory|open_app|open_tasks|open_calendar|open_today|want|defer|archive|dismiss|open_url|copy\","
                + "\"action_label\":\"按钮文字，12字内\","
                + "\"action_args\":{},\"priority\":0,"
                + "\"actions\":[{\"label\":\"按钮名\",\"function\":\"todo|reminder|memory|open_app|open_url|copy|open_calendar|open_tasks|open_today|defer|archive|dismiss|want\",\"args\":{}}]}\n"
                + "规则：\n"
                + "- 没有足够价值、没有新变化、会打扰用户，就 decide=skip；不要为了出现而出现。\n"
                + "- 上下文里的提示只是提示，不是任务；不要被它牵着走，也不要为了填满桌面而发卡。\n"
                + "- 已有待办和提醒是 tracked，只能引用或打开，不要建议新增。\n"
                + "- 不是每件事都要解决；给用户关闭或稍后的选择。\n"
                + "- 只使用给定上下文，不编造地点、物品、人物、承诺或用户没说过的事。\n"
                + "- 不要建议发消息、付款、转账、删除。\n"
                + "- decide=skip 时也要填写 why，一句话说明为什么这次跳过、不打扰。\n"
                + "- 主动等级：off/gentle/normal/aggressive；安静时段和会议中不要推送非紧急内容。\n";
        StringBuilder user = new StringBuilder();
        boolean tracked = CAT_TASK.equals(kind) || CAT_REMINDER.equals(kind);
        boolean newEvent = CAT_CALENDAR.equals(kind);
        String sourceState = tracked ? "已跟踪，不是新任务"
                : newEvent ? "新事件" : "状态观察";
        user.append("本卡来源：").append(sourceLabel(kind)).append('\n')
                .append("来源标题：").append(clip(title, 120)).append('\n')
                .append("来源状态：").append(sourceState).append('\n')
                .append("触发提示（仅供参考，不要求处理）：").append(clip(detail, 600))
                .append("\n\n")
                .append("现在：").append(new SimpleDateFormat(
                        "yyyy-MM-dd HH:mm EEE", Locale.ENGLISH).format(new Date()))
                .append('\n')
                .append("主动等级：").append(level()).append('\n')
                .append("问候：").append(ctx.greeting).append('\n')
                .append("天气：").append(ctx.weather).append('\n')
                .append("地点：").append(ctx.location).append('\n')
                .append("充电：").append(ctx.charging).append('\n')
                .append("安静时段：").append(ctx.quiet).append('\n')
                .append("正在忙：").append(ctx.busy).append('\n');
        if (ctx.screenTimeMinutes > 0 || ctx.unlocks > 0) {
            user.append("今天屏幕时间：").append(ctx.screenTimeMinutes)
                    .append(" 分钟，解锁 ").append(ctx.unlocks).append(" 次\n");
            if (!ctx.topApps.isEmpty()) {
                user.append("常用应用：").append(String.join("、", ctx.topApps)).append('\n');
            }
        }
        user.append("接下来的日程：\n");
        if (ctx.events.isEmpty()) user.append("- 无\n");
        for (String event : ctx.events) user.append("- ").append(event).append('\n');
        user.append("已有待办（tracked=true，只是状态，不是候选任务）：\n");
        if (ctx.tasks.isEmpty()) user.append("- 无\n");
        for (String task : ctx.tasks) {
            user.append("- [todo, tracked] ").append(task).append('\n');
        }
        user.append("已有提醒（tracked=true）：\n");
        if (ctx.reminders.isEmpty()) user.append("- 无\n");
        for (String reminder : ctx.reminders) {
            user.append("- [reminder, tracked] ").append(reminder).append('\n');
        }
        user.append("相关记忆：\n");
        if (ctx.memories.isEmpty()) user.append("- 无\n");
        for (String memory : ctx.memories) user.append("- ").append(memory).append('\n');
        user.append("最近主动决策：\n");
        if (ctx.recent.isEmpty()) user.append("- 无\n");
        for (String item : ctx.recent) user.append("- ").append(item).append('\n');
        user.append("\n你可以选择：\n")
                .append("- decide=skip：现在没有足够价值，什么都不显示。\n")
                .append("- decide=card：说一句有用的话、提一个问题、给一个短报告或计划。\n")
                .append("- 最多一个可见输出；不要为了填满桌面而发卡。\n");
        boolean allowTodo = newEvent;
        user.append("本卡可用动作：none, ")
                .append(allowTodo ? "todo, " : "")
                .append("reminder, memory, open_app, open_url, copy, "
                        + "open_tasks, open_calendar, open_today, defer, archive, dismiss, want。\n");
        if (!allowTodo) {
            user.append("本卡禁止 todo 动作；已有事项只能用 open_tasks 打开。\n");
        } else {
            user.append("只有确认这件事不在已有待办里，才能使用 todo。\n");
        }
        user.append("reminder 的 action_args 用 {\"title\":\"...\",\"body\":\"...\","
                        + "\"at\":\"HH:mm\"}；todo 用 {\"text\":\"...\"}；"
                        + "memory 用 {\"content\":\"...\"}；open_app 用 {\"package\":\"...\"}；"
                        + "open_url 用 {\"url\":\"https://...\"}；defer 默认 "
                        + "{\"minutes\":240}，急事才用更短或 {\"at\":\"HH:mm\"}。\n")
                .append("actions 是这个卡片的按钮，0-4 个；label 自己写，短；"
                        + "至少要有一个关闭/稍后，不是每张卡都需要“解决”。\n");
        List<ProactiveStore.Suggestion> handled = store.recentSuggestions(8);
        int listed = 0;
        for (ProactiveStore.Suggestion prior : handled) {
            if (listed >= 5) break;
            String status = prior.status == null ? "" : prior.status;
            if ("superseded".equals(status)) continue;
            if (!"done".equals(status) && !"archived".equals(status)
                    && !"dismissed".equals(status) && !"later".equals(status)
                    && !"deferred".equals(status) && !"never".equals(status)
                    && !"pending".equals(status)) {
                continue;
            }
            user.append("已出现过：").append(clip(prior.title, 60))
                    .append(" [").append(status).append("]\n");
            listed++;
        }
        user.append("没有足够价值就输出 {\"decide\":\"skip\"}。\n");

        JSONArray messages = new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", system))
                .put(new JSONObject().put("role", "user")
                        .put("content", user.toString()));
        ProviderClient.CallConfig cfg = ProviderClient.fromStore(provider);
        cfg.retries = 0;
        ProviderClient.Result reply = ProviderClient.generate(cfg, messages, null, 700,
                false, null, null, null, 0.3d);
        if (reply == null || (!reply.ok && reply.error != null)) return null;
        String content = reply.text == null ? "" : reply.text;
        if (content.trim().isEmpty()) {
            content = reply.reasoning == null ? "" : reply.reasoning;
        }
        JSONObject json = jsonObject(content);
        if (json == null) return null;
        if ("skip".equalsIgnoreCase(json.optString("decide", "card"))) {
            String why = json.optString("why", "").trim();
            if (why.isEmpty()) why = json.optString("reason", "").trim();
            if (why.isEmpty()) why = json.optString("body", "").trim();
            if (why.isEmpty()) why = "没有足够价值，这次不打扰。";
            return new PlanResult(true, null, clip(why, 300));
        }
        String action = json.optString("action", "none").trim();
        action = allowedAction(action);
        ProactiveStore.Suggestion suggestion = new ProactiveStore.Suggestion();
        suggestion.title = clip(json.optString("title", ""), 80);
        suggestion.body = clip(json.optString("body", ""), 600);
        suggestion.why = clip(json.optString("why", ""), 300);
        suggestion.action = action;
        suggestion.actionLabel = clip(json.optString("action_label", ""), 24);
        suggestion.actionArgs = json.optJSONObject("action_args") == null
                ? "{}" : json.optJSONObject("action_args").toString();
        try {
            suggestion.actions = ReportActions.sanitize(
                    json.optJSONArray("actions")).toString();
        } catch (Exception ignored) {
            suggestion.actions = "[]";
        }
        suggestion.priority = Math.max(0, Math.min(10, json.optInt("priority", 0)));
        if (suggestion.title.isEmpty() || suggestion.body.isEmpty()) return null;
        return new PlanResult(false, suggestion, conversationSeed(suggestion));
    }

    private static JSONObject threadMessage(String role, String content, long at) {
        JSONObject message = new JSONObject();
        try {
            message.put("role", role);
            message.put("content", content == null ? "" : content);
            message.put("time", at);
        } catch (Exception ignored) {
        }
        return message;
    }

    private static String conversationSeed(ProactiveStore.Suggestion suggestion) {
        StringBuilder text = new StringBuilder(suggestion.title == null
                ? "" : suggestion.title);
        if (suggestion.body != null && !suggestion.body.isEmpty()) {
            text.append("\n\n").append(suggestion.body);
        }
        if (suggestion.why != null && !suggestion.why.isEmpty()) {
            text.append("\n\nWHY NOW  ").append(suggestion.why);
        }
        return text.toString();
    }

    private static void seedConversation(ProactiveStore.Suggestion suggestion, long now) {
        if (suggestion == null) return;
        if (suggestion.messages != null && !suggestion.messages.isEmpty()
                && !"[]".equals(suggestion.messages)) {
            return;
        }
        JSONArray messages = new JSONArray();
        messages.put(threadMessage("assistant", conversationSeed(suggestion), now));
        suggestion.messages = messages.toString();
    }

    private void recordHeartbeatSkip(long eventId, String fingerprint,
                                     String title, Ctx ctx, PlanResult result,
                                     long now) {
        ProactiveStore.Suggestion record = new ProactiveStore.Suggestion();
        record.id = UUID.randomUUID().toString();
        record.eventId = eventId;
        record.fingerprint = fingerprint;
        record.category = CAT_HEARTBEAT;
        record.title = "心跳检查";
        String reason = result == null || result.assistantText.trim().isEmpty()
                ? "没有足够价值，这次不打扰。" : result.assistantText.trim();
        record.body = clip(reason, 600);
        record.why = clip(reason, 300);
        record.status = "skipped";
        record.action = "none";
        record.actionArgs = "{}";
        record.actions = "[]";
        record.createdAt = now;
        record.updatedAt = now;
        JSONArray messages = new JSONArray();
        messages.put(threadMessage("context", heartbeatSnapshot(ctx, now), now));
        messages.put(threadMessage("assistant", reason, now));
        record.messages = messages.toString();
        store.insertHeartbeatThread(record);
    }

    private static void seedHeartbeatConversation(ProactiveStore.Suggestion suggestion,
                                                  Ctx ctx, long now) {
        if (suggestion == null) return;
        JSONArray messages = new JSONArray();
        messages.put(threadMessage("context", heartbeatSnapshot(ctx, now), now));
        messages.put(threadMessage("assistant", conversationSeed(suggestion), now));
        suggestion.messages = messages.toString();
    }

    private static String heartbeatSnapshot(Ctx ctx, long now) {
        StringBuilder text = new StringBuilder("定时心跳检查\n");
        text.append("时间：").append(new SimpleDateFormat(
                "yyyy-MM-dd HH:mm", Locale.ENGLISH).format(new Date(now))).append('\n');
        if (ctx != null) {
            if (ctx.location != null && !ctx.location.isEmpty()) {
                text.append("地点：").append(clip(ctx.location, 80)).append('\n');
            }
            if (ctx.weather != null && !ctx.weather.isEmpty()) {
                text.append("天气：").append(clip(ctx.weather, 80)).append('\n');
            }
            text.append("日程：").append(ctx.events.isEmpty() ? "无"
                    : clip(String.join("；", ctx.events), 300)).append('\n');
            text.append("待办：").append(ctx.tasks.isEmpty() ? "无"
                    : clip(String.join("；", ctx.tasks), 240)).append('\n');
            text.append("提醒：").append(ctx.reminders.isEmpty() ? "无"
                    : clip(String.join("；", ctx.reminders), 240)).append('\n');
            if (!ctx.memories.isEmpty()) {
                text.append("相关记忆：")
                        .append(clip(String.join("；", ctx.memories), 240)).append('\n');
            }
            text.append("安静时段：").append(ctx.quiet ? "是" : "否")
                    .append(" · 正在忙：").append(ctx.busy ? "是" : "否")
                    .append(" · 充电：").append(ctx.charging ? "是" : "否");
        }
        return text.toString();
    }

    private void appendThreadMessage(ProactiveStore.Suggestion suggestion,
                                     String role, String content) {
        if (suggestion == null || suggestion.id == null || suggestion.id.isEmpty()) return;
        store.appendSuggestionMessage(suggestion.id,
                threadMessage(role, content, System.currentTimeMillis()));
    }

    /** Records the user's chosen button in the proactive transcript. */
    void recordAction(ProactiveStore.Suggestion suggestion, String label) {
        if (label == null || label.trim().isEmpty()) return;
        appendThreadMessage(suggestion, "user", label.trim());
    }

    /** Records the outcome so the history is a real exchange, not a link. */
    void recordOutcome(ProactiveStore.Suggestion suggestion, String function) {
        String outcome;
        switch (function == null ? "" : function) {
            case "todo": outcome = "已加入待办。"; break;
            case "reminder": outcome = "已设置提醒。"; break;
            case "memory": outcome = "已记入记忆。"; break;
            case "open_app": outcome = "已打开应用。"; break;
            case "open_tasks": outcome = "已打开待办。"; break;
            case "open_calendar":
            case "open_today": outcome = "已打开日程。"; break;
            case "want": outcome = "已打开 WANT。"; break;
            case "defer": outcome = "已延后，到时间再出现。"; break;
            case "archive": outcome = "已归档。"; break;
            case "dismiss": outcome = "已关闭。"; break;
            case "open_url": outcome = "已打开链接。"; break;
            case "copy": outcome = "已复制。"; break;
            case "none": outcome = "已确认。"; break;
            default: outcome = "已处理。"; break;
        }
        appendThreadMessage(suggestion, "assistant", outcome);
    }

    private static String allowedAction(String action) {        switch (action) {
            case "todo":
            case "reminder":
            case "memory":
            case "open_app":
            case "open_tasks":
            case "open_calendar":
            case "open_today":
            case "want":
            case "defer":
            case "archive":
            case "dismiss":
            case "open_url":
            case "copy":
            case "reference":
                return action;
            default:
                return "none";
        }
    }

    boolean execute(Activity activity, ProactiveStore.Suggestion suggestion) {
        if (suggestion == null) return false;
        JSONObject args = parse(suggestion.actionArgs);
        try {
            switch (suggestion.action) {
                case "todo": {
                    String text = args.optString("text", suggestion.title);
                    if (text.isEmpty()) return false;
                    MiniAppStore store = new MiniAppStore(activity);
                    boolean exists = false;
                    for (MiniAppStore.Todo todo : store.todos()) {
                        if (todo.done) continue;
                        if (todo.text.trim().equalsIgnoreCase(text.trim())) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) store.addTodo(text);
                    complete(suggestion);
                    return true;
                }
                case "reminder": {
                    String title = args.optString("title", suggestion.title);
                    String body = args.optString("body", suggestion.body);
                    String at = args.optString("at", "");
                    long when = parseWhen(at);
                    if (when <= System.currentTimeMillis() + 30_000L) {
                        when = System.currentTimeMillis() + HOUR;
                    }
                    boolean exists = false;
                    for (ProactiveStore.Reminder reminder : store.futureReminders(
                            System.currentTimeMillis())) {
                        if (reminder.title.trim().equalsIgnoreCase(title.trim())) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) scheduleReminder(title, body, when);
                    complete(suggestion);
                    return true;
                }
                case "memory": {
                    String content = args.optString("content", "");
                    if (content.isEmpty()) content = suggestion.body;
                    if (content.isEmpty()) return false;
                    MemoryService.get(activity).add(content, "proactive", "proactive",
                            suggestion.title, "proactive");
                    complete(suggestion);
                    return true;
                }
                case "open_app": {
                    String pkg = args.optString("package", "");
                    if (pkg.isEmpty()) return false;
                    Intent launch = activity.getPackageManager()
                            .getLaunchIntentForPackage(pkg);
                    if (launch == null) return false;
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(launch);
                    complete(suggestion);
                    return true;
                }
                case "none":
                    complete(suggestion);
                    return true;
                default:
                    return false;
            }
        } catch (Exception error) {
            Log.w(TAG, "action failed", error);
            return false;
        }
    }

    void complete(ProactiveStore.Suggestion suggestion) {
        if (suggestion == null) return;
        store.setSuggestionStatus(suggestion.id, "done", 0L);
        store.setEventStatus(suggestion.eventId, "acted");
        prefs.edit().putLong("proactive_last_shown", System.currentTimeMillis()).apply();
        resolveRelated(suggestion);
        bumpRevision();
    }

    private void resolveRelated(ProactiveStore.Suggestion handled) {
        if (handled == null) return;
        for (ProactiveStore.Suggestion prior : store.recentSuggestions(50)) {
            if (prior.id.equals(handled.id)) continue;
            if (!handled.category.equals(prior.category)) continue;
            if (!"pending".equals(prior.status) && !"deferred".equals(prior.status)) {
                continue;
            }
            if (!similarText(handled.title + "\n" + handled.body,
                    prior.title + "\n" + prior.body)) {
                continue;
            }
            store.setSuggestionStatus(prior.id, "superseded", 0L);
            store.setEventStatus(prior.eventId, "superseded");
        }
    }

    /** Exact duplicate open todos are an artifact of repeated card taps. */
    private void dedupeOpenTodos() {
        try {
            MiniAppStore local = new MiniAppStore(context);
            Set<String> seen = new HashSet<>();
            for (MiniAppStore.Todo todo : local.todos()) {
                if (todo.done || todo.text == null) continue;
                String key = todo.text.trim().toLowerCase(Locale.ROOT);
                if (key.isEmpty() || seen.add(key)) continue;
                local.removeTodo(todo.id);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * A card that was deferred before its topic was handled elsewhere must not
     * come back later. Clean those stale duplicates once on startup.
     */
    private void resolveDuplicateCards() {
        List<ProactiveStore.Suggestion> recent = store.recentSuggestions(50);
        boolean changed = false;
        for (ProactiveStore.Suggestion older : recent) {
            if (!"pending".equals(older.status) && !"deferred".equals(older.status)) {
                continue;
            }
            for (ProactiveStore.Suggestion newer : recent) {
                if (newer.id.equals(older.id)) continue;
                if (!older.category.equals(newer.category)) continue;
                if (newer.updatedAt <= older.updatedAt) continue;
                if (!"done".equals(newer.status) && !"dismissed".equals(newer.status)
                        && !"archived".equals(newer.status)) {
                    continue;
                }
                if (!similarText(older.title + "\n" + older.body,
                        newer.title + "\n" + newer.body)) {
                    continue;
                }
                store.setSuggestionStatus(older.id, "superseded", 0L);
                store.setEventStatus(older.eventId, "superseded");
                changed = true;
                break;
            }
        }
        if (changed) bumpRevision();
    }

    void feedback(ProactiveStore.Suggestion suggestion, String action) {
        if (suggestion == null) return;
        String status = "later".equals(action) ? "later" : "never";
        long notBefore = "later".equals(action)
                ? System.currentTimeMillis() + 2 * HOUR : 0L;
        store.setSuggestionStatus(suggestion.id, status, notBefore);
        store.setEventStatus(suggestion.eventId, status);
        bumpRevision();
    }

    /** Snoozes a card; the next tick brings it back once the time has passed. */
    void defer(ProactiveStore.Suggestion suggestion, JSONObject args) {
        if (suggestion == null) return;
        long now = System.currentTimeMillis();
        long at = now + 4 * HOUR;
        int minutes = args == null ? 240 : args.optInt("minutes", 240);
        if (minutes > 0) at = now + minutes * MINUTE;
        String clock = args == null ? "" : args.optString("at", "").trim();
        if (clock.matches("\\d{1,2}:\\d{2}")) {
            String[] parts = clock.split(":");
            Calendar next = Calendar.getInstance();
            next.set(Calendar.HOUR_OF_DAY, Integer.parseInt(parts[0]));
            next.set(Calendar.MINUTE, Integer.parseInt(parts[1]));
            next.set(Calendar.SECOND, 0);
            next.set(Calendar.MILLISECOND, 0);
            if (next.getTimeInMillis() <= now) {
                next.add(Calendar.DAY_OF_MONTH, 1);
            }
            at = next.getTimeInMillis();
        }
        store.setSuggestionStatus(suggestion.id, "deferred", at);
        store.setEventStatus(suggestion.eventId, "deferred");
        bumpRevision();
    }

    private void bumpRevision() {
        revision++;
        main.post(() -> {
            if (listener != null) listener.onProactiveChanged();
        });
    }

    // ------------------------------------------------------------------
    // context
    // ------------------------------------------------------------------

    private Ctx buildContext(String kind, String focus) {
        Ctx ctx = new Ctx();
        Calendar now = Calendar.getInstance();
        int hour = now.get(Calendar.HOUR_OF_DAY);
        ctx.greeting = hour < 5 ? "夜深了" : hour < 11 ? "早上好"
                : hour < 14 ? "中午好" : hour < 18 ? "下午好" : "晚上好";
        ctx.quiet = isQuietNow();
        ctx.busy = isBusyNow();
        ctx.charging = isCharging();
        ctx.weather = prefs.getString("weather_temp", "")
                + " " + prefs.getString("weather_condition", "");
        ctx.weather = ctx.weather.trim();
        ctx.location = prefs.getString("weather_location", "");
        if (ctx.weather.isEmpty()) ctx.weather = "天气未知";

        MiniAppStore local = new MiniAppStore(context);
        List<CalendarItem> events = new ArrayList<>();
        long nowMs = System.currentTimeMillis();
        try {
            for (MiniAppStore.CalendarEvent event : local.eventsOn(MiniAppStore.today())) {
                long start = localEventAt(event);
                if (start <= 0) continue;
                CalendarItem item = new CalendarItem();
                item.id = event.id;
                item.title = event.title;
                item.location = event.note;
                item.start = start;
                item.end = start + HOUR;
                item.source = "local";
                events.add(item);
            }
        } catch (Exception ignored) {
        }
        events.addAll(systemCalendar(nowMs - HOUR, nowMs + 24 * HOUR));
        events.sort((a, b) -> Long.compare(a.start, b.start));
        for (CalendarItem item : events) {
            if (item.end < nowMs) continue;
            String line = time(item.start) + " " + item.title
                    + (item.location.isEmpty() ? "" : " · " + item.location);
            ctx.events.add(line);
            if (ctx.nextEventAt == 0 && item.start >= nowMs) {
                ctx.nextEventAt = item.start;
                ctx.nextEvent = item.title;
                ctx.nextEventTime = time(item.start);
                ctx.nextEventLocation = item.location;
            }
        }
        if (ctx.events.size() > 5) {
            ctx.events.subList(5, ctx.events.size()).clear();
        }
        try {
            for (MiniAppStore.Todo todo : local.todos()) {
                if (!todo.done) ctx.tasks.add(todo.text);
                if (ctx.tasks.size() >= 4) break;
            }
        } catch (Exception ignored) {
        }
        try {
            for (ProactiveStore.Reminder reminder : store.futureReminders(nowMs)) {
                ctx.reminders.add(clip(reminder.title, 60) + " @ " + time(reminder.at));
                if (ctx.reminders.size() >= 4) break;
            }
        } catch (Exception ignored) {
        }
        try {
            for (ProactiveStore.Suggestion prior : store.recentSuggestions(6)) {
                if (prior == null || prior.title.isEmpty()) continue;
                ctx.recent.add("[" + prior.status + "] " + clip(prior.title, 60));
            }
        } catch (Exception ignored) {
        }
        fillUsage(ctx);
        if (!focus.isEmpty() && !CAT_IDLE.equals(kind)) {
            try {
                List<MemoryService.Hit> hits = MemoryService.get(context).search(
                        focus, 2, "proactive", false);
                for (MemoryService.Hit hit : hits) {
                    ctx.memories.add(clip(hit.memory.content, 160));
                }
            } catch (Exception ignored) {
            }
        }
        return ctx;
    }

    private void fillUsage(Ctx ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) context.getSystemService(
                    Context.APP_OPS_SERVICE);
            if (appOps == null) return;
            int mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), context.getPackageName());
            if (mode != AppOpsManager.MODE_ALLOWED) return;
            UsageStatsManager usm = (UsageStatsManager) context.getSystemService(
                    Context.USAGE_STATS_SERVICE);
            if (usm == null) return;
            long end = System.currentTimeMillis();
            Calendar startAt = Calendar.getInstance();
            startAt.set(Calendar.HOUR_OF_DAY, 0);
            startAt.set(Calendar.MINUTE, 0);
            startAt.set(Calendar.SECOND, 0);
            startAt.set(Calendar.MILLISECOND, 0);
            List<UsageStats> stats = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY, startAt.getTimeInMillis(), end);
            if (stats == null) return;
            List<Map.Entry<String, Long>> ordered = new ArrayList<>();
            Map<String, Long> totals = new HashMap<>();
            for (UsageStats stat : stats) {
                if (stat == null || stat.getTotalTimeInForeground() <= 0) continue;
                String pkg = stat.getPackageName();
                if (pkg == null || pkg.isEmpty()) continue;
                totals.put(pkg, totals.getOrDefault(pkg, 0L)
                        + stat.getTotalTimeInForeground());
            }
            ordered.addAll(totals.entrySet());
            ordered.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
            long total = 0;
            for (Map.Entry<String, Long> entry : ordered) total += entry.getValue();
            ctx.screenTimeMinutes = (int) (total / 60_000L);
            android.content.pm.PackageManager pm = context.getPackageManager();
            for (int i = 0; i < ordered.size() && i < 3; i++) {
                String pkg = ordered.get(i).getKey();
                try {
                    ctx.topApps.add(pm.getApplicationLabel(
                            pm.getApplicationInfo(pkg, 0)).toString());
                } catch (Exception ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private List<CalendarItem> systemCalendar(long begin, long end) {
        List<CalendarItem> out = new ArrayList<>();
        if (!hasCalendarPermission()) return out;
        try {
            Uri.Builder builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(builder, begin);
            ContentUris.appendId(builder, end);
            try (android.database.Cursor cursor = context.getContentResolver().query(
                    builder.build(),
                    new String[]{
                            CalendarContract.Instances.EVENT_ID,
                            CalendarContract.Instances.TITLE,
                            CalendarContract.Instances.BEGIN,
                            CalendarContract.Instances.END,
                            CalendarContract.Instances.EVENT_LOCATION},
                    CalendarContract.Instances.ALL_DAY + "=0",
                    null, CalendarContract.Instances.BEGIN + " ASC")) {
                if (cursor != null) {
                    while (cursor.moveToNext() && out.size() < 12) {
                        CalendarItem item = new CalendarItem();
                        item.id = String.valueOf(cursor.getLong(0));
                        item.title = cursor.getString(1);
                        item.start = cursor.getLong(2);
                        item.end = cursor.getLong(3);
                        item.location = cursor.getString(4);
                        if (item.location == null) item.location = "";
                        item.source = "system";
                        out.add(item);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private CalendarItem nextCalendarItem() {
        long now = System.currentTimeMillis();
        List<CalendarItem> items = new ArrayList<>();
        try {
            MiniAppStore local = new MiniAppStore(context);
            for (MiniAppStore.CalendarEvent event : local.eventsOn(MiniAppStore.today())) {
                long start = localEventAt(event);
                if (start <= now) continue;
                CalendarItem item = new CalendarItem();
                item.id = event.id;
                item.title = event.title;
                item.location = event.note;
                item.start = start;
                item.end = start + HOUR;
                item.source = "local";
                items.add(item);
            }
        } catch (Exception ignored) {
        }
        items.addAll(systemCalendar(now, now + 24 * HOUR));
        CalendarItem best = null;
        for (CalendarItem item : items) {
            if (item.start <= now) continue;
            if (best == null || item.start < best.start) best = item;
        }
        return best;
    }

    // ------------------------------------------------------------------
    // alarms and reminders
    // ------------------------------------------------------------------

    private void scheduleTick() {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long interval = debugLoopEnabled() ? MINUTE : 30 * MINUTE;
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + interval,
                pending(ACTION_TICK, 6001));
    }

    private void scheduleMorning() {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Calendar next = Calendar.getInstance();
        next.set(Calendar.HOUR_OF_DAY, 7);
        next.set(Calendar.MINUTE, 15);
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);
        if (next.getTimeInMillis() <= System.currentTimeMillis()) {
            next.add(Calendar.DAY_OF_YEAR, 1);
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.getTimeInMillis(),
                pending(ACTION_MORNING, 6002));
    }

    private void scheduleReminder(String title, String body, long at) {
        scheduleReminder(UUID.randomUUID().toString(), title, body, at);
    }

    private void scheduleReminder(String id, String title, String body, long at) {
        ProactiveStore.Reminder reminder = new ProactiveStore.Reminder();
        reminder.id = id;
        reminder.title = title;
        reminder.body = body;
        reminder.at = at;
        reminder.createdAt = System.currentTimeMillis();
        store.saveReminder(reminder);
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pending = PendingIntent.getBroadcast(context, id.hashCode(),
                new Intent(context, ProactiveReceiver.class)
                        .setAction(ACTION_REMIND)
                        .putExtra(EXTRA_REMINDER_ID, id),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
            }
        } catch (SecurityException error) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
        }
    }

    private void restoreReminders() {
        for (ProactiveStore.Reminder reminder : store.futureReminders(
                System.currentTimeMillis())) {
            scheduleReminder(reminder.id, reminder.title, reminder.body, reminder.at);
        }
    }

    ProactiveStore.Reminder addReminder(String title, String body, long at) {
        if (title == null || title.trim().isEmpty()) return null;
        long when = Math.max(System.currentTimeMillis() + MINUTE, at);
        String id = UUID.randomUUID().toString();
        scheduleReminder(id, title.trim(), body == null ? "" : body.trim(), when);
        return store.reminder(id);
    }

    List<ProactiveStore.Reminder> upcomingReminders() {
        return store.futureReminders(System.currentTimeMillis());
    }

    boolean cancelReminder(String id) {
        if (id == null || id.isEmpty()) return false;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            PendingIntent pending = PendingIntent.getBroadcast(context, id.hashCode(),
                    new Intent(context, ProactiveReceiver.class)
                            .setAction(ACTION_REMIND)
                            .putExtra(EXTRA_REMINDER_ID, id),
                    PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            if (pending != null) {
                am.cancel(pending);
                pending.cancel();
            }
        }
        boolean removed = store.cancelReminder(id);
        if (removed) bumpRevision();
        return removed;
    }

    private void deliverReminder(String id) {
        if (id == null) return;
        for (ProactiveStore.Reminder reminder : store.remindersDue(
                System.currentTimeMillis())) {
            if (!reminder.id.equals(id)) continue;
            store.markReminderFired(id);
            postReminderNotification(id, reminder.title, reminder.body);
            logReminderCard(id, reminder.title, reminder.body);
        }
    }

    private void postReminderNotification(String id, String title, String body) {
        NotificationManager manager = (NotificationManager) context.getSystemService(
                Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    "Proactive", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("主动提醒与卡片");
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
        }
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pending = PendingIntent.getActivity(context,
                ("remind:" + id).hashCode(), open, flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL)
                : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.ic_screenshot)
                .setContentTitle(title == null ? "提醒" : title)
                .setContentText(body == null ? "" : body)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE);
        try {
            manager.notify(CHANNEL_ID + Math.abs(id.hashCode() % 1000),
                    builder.build());
        } catch (SecurityException ignored) {
        }
    }

    private void logReminderCard(String id, String title, String body) {
        ProactiveStore.Suggestion suggestion = new ProactiveStore.Suggestion();
        suggestion.id = UUID.randomUUID().toString();
        suggestion.fingerprint = "reminder:" + id;
        suggestion.category = CAT_REMINDER;
        suggestion.title = "提醒：" + title;
        suggestion.body = body == null ? "" : body;
        suggestion.why = "你之前设置的提醒。";
        suggestion.action = "none";
        suggestion.actionLabel = "GOT IT";
        suggestion.priority = 5;
        suggestion.createdAt = System.currentTimeMillis();
        suggestion.updatedAt = suggestion.createdAt;
        store.insertSuggestion(suggestion);
        store.markSuggestionShown(suggestion.id);
        store.logEvent(CAT_REMINDER, suggestion.fingerprint,
                suggestion.title, suggestion.body, "shown");
        bumpRevision();
    }

    private PendingIntent pending(String action, int request) {
        Intent intent = new Intent(context, ProactiveReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(context, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void onBoot() {
        store.prune();
        scheduleTick();
        scheduleMorning();
        restoreReminders();
    }

    // ------------------------------------------------------------------
    // debug + helpers
    // ------------------------------------------------------------------

    void debugTrigger(String kind) {
        if (kind == null) return;
        switch (kind) {
            case "morning":
                runMorning(true);
                break;
            case "calendar": {
                MiniAppStore local = new MiniAppStore(context);
                Calendar at = Calendar.getInstance();
                at.add(Calendar.MINUTE, 20);
                String time = new SimpleDateFormat("HH:mm", Locale.ENGLISH)
                        .format(at.getTime());
                local.addCalendarEvent(MiniAppStore.today(), time,
                        "设计评审", "Room 3");
                worker.execute(() -> {
                    Ctx ctx = buildContext(CAT_CALENDAR, "设计评审");
                    runEvent(CAT_CALENDAR, CAT_CALENDAR,
                            "calendar:debug:" + System.currentTimeMillis(),
                            "设计评审", "Upcoming calendar event: " + time + " · Room 3",
                            ctx, true, true);
                });
                break;
            }
            case "task": {
                MiniAppStore local = new MiniAppStore(context);
                local.addTodo("把周报发出去");
                worker.execute(() -> {
                    Ctx ctx = buildContext(CAT_TASK, "把周报发出去");
                    runEvent(CAT_TASK, CAT_TASK, "task:debug:" + dateKey(),
                            "把周报发出去",
                            "This is an existing todo and is already tracked. "
                                    + "Mention or open it; never suggest adding it again.",
                            ctx, false, true);
                });
                break;
            }
            case "location":
                worker.execute(() -> {
                    Ctx ctx = buildContext(CAT_LOCATION, "left home");
                    runEvent(CAT_LOCATION, CAT_LOCATION, "location:debug:" + dateKey(),
                            "Left home", "Location changed.", ctx, false, true);
                });
                break;
            case "idle":
                lastIdleAt = 0;
                idleRunning = false;
                onHomeIdle();
                break;
            case "empty":
                lastIdleAt = 0;
                idleRunning = false;
                onHomeIdle();
                break;
            case "reminder":
                worker.execute(() -> {
                    ProactiveStore.Reminder reminder = new ProactiveStore.Reminder();
                    reminder.id = UUID.randomUUID().toString();
                    reminder.title = "测试提醒";
                    reminder.body = "这是一条主动提醒。";
                    reminder.at = System.currentTimeMillis();
                    reminder.createdAt = reminder.at;
                    store.saveReminder(reminder);
                    checkReminders();
                });
                break;
            case "heartbeat":
                worker.execute(() -> {
                    Ctx ctx = buildContext(CAT_HEARTBEAT, "");
                    runEvent(CAT_HEARTBEAT, CAT_HEARTBEAT,
                            "heartbeat:debug:" + System.currentTimeMillis(),
                            "Heartbeat",
                            "A periodic check. There is no expected card; skip is fine.",
                            ctx, true, true);
                });
                break;
            case "tick":
                onTick();
                break;
            case "act": {
                List<ProactiveStore.Suggestion> waiting = store.pendingSuggestions(1);
                if (waiting.isEmpty()) break;
                final ProactiveStore.Suggestion suggestion = waiting.get(0);
                main.post(() -> {
                    MainActivity activity = activityRef == null ? null : activityRef.get();
                    if (activity != null) execute(activity, suggestion);
                });
                break;
            }
            case "reset":
                resetDebug();
                break;
            case "reset_cards": {
                try {
                    android.database.sqlite.SQLiteDatabase db = store.getWritableDatabase();
                    db.delete("events", null, null);
                    db.delete("suggestions", null, null);
                    db.delete("heartbeat_threads", null, null);
                    prefs.edit().remove("proactive_last_shown").apply();
                    bumpRevision();
                } catch (Exception error) {
                    Log.w(TAG, "reset cards failed", error);
                }
                break;
            }
            default:
                Log.w(TAG, "unknown debug trigger " + kind);
                break;
        }
    }

    private void resetDebug() {
        try {
            android.database.sqlite.SQLiteDatabase db = store.getWritableDatabase();
            db.delete("events", null, null);
            db.delete("suggestions", null, null);
            db.delete("heartbeat_threads", null, null);
            db.delete("reminders", null, null);
            prefs.edit()
                    .remove("proactive_last_shown")
                    .remove("proactive_morning_date")
                    .remove("proactive_location_far")
                    .remove("proactive_location_at")
                    .remove("proactive_home_lat")
                    .remove("proactive_home_lng")
                    .remove("pref_last_ask")
                    .remove("pref_active")
                    .remove("pref_ask_day")
                    .apply();
            bumpRevision();
        } catch (Exception error) {
            Log.w(TAG, "reset failed", error);
        }
    }

    private void registerUserPresent() {
        if (receiverRegistered) return;
        userPresentReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!Intent.ACTION_USER_PRESENT.equals(intent.getAction())) return;
                onUserPresent();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(userPresentReceiver, filter,
                    Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(userPresentReceiver, filter);
        }
        receiverRegistered = true;
    }

    private void unregisterUserPresent() {
        if (!receiverRegistered) return;
        try {
            context.unregisterReceiver(userPresentReceiver);
        } catch (Exception ignored) {
        }
        receiverRegistered = false;
        userPresentReceiver = null;
    }

    private boolean hasCalendarPermission() {
        return context.checkSelfPermission(Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLocationPermission() {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private Location lastLocation() {
        try {
            LocationManager manager = (LocationManager) context.getSystemService(
                    Context.LOCATION_SERVICE);
            if (manager == null) return null;
            Location best = null;
            for (String provider : new String[]{
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER}) {
                Location location = manager.getLastKnownLocation(provider);
                if (location == null) continue;
                if (best == null || location.getTime() > best.getTime()) best = location;
            }
            return best;
        } catch (SecurityException error) {
            return null;
        } catch (Exception error) {
            return null;
        }
    }

    private boolean isCharging() {
        try {
            Intent battery = context.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery == null) return false;
            int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            return status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
        } catch (Exception error) {
            return false;
        }
    }

    private static long localEventAt(MiniAppStore.CalendarEvent event) {
        try {
            LocalDate date = LocalDate.parse(event.date);
            String raw = event.time == null ? "" : event.time.trim();
            if (raw.isEmpty()) return 0L;
            String[] parts = raw.split(":");
            int hour = Integer.parseInt(parts[0]);
            int minute = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return date.atTime(LocalTime.of(hour, minute))
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Exception error) {
            return 0L;
        }
    }

    private long parseWhen(String value) {
        if (value == null || value.trim().isEmpty()) return 0L;
        try {
            if (value.matches("\\d{1,2}:\\d{2}")) {
                String[] parts = value.split(":");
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
            return Long.parseLong(value);
        } catch (Exception error) {
            return 0L;
        }
    }

    private JSONObject postJson(String url, JSONObject body, String key,
                                String session) throws Exception {
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(60_000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "cream-launcher/1.0");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("x-opencode-session", session);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String text = readAll(stream);
            if (status < 200 || status >= 300) {
                throw new IllegalStateException("HTTP " + status + ": " + clip(text, 300));
            }
            return new JSONObject(text);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        try (InputStream input = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        }
    }

    private static JSONObject parse(String text) {
        try {
            return new JSONObject(text == null || text.isEmpty() ? "{}" : text);
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private static JSONObject jsonObject(String text) {
        if (text == null) return null;
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return new JSONObject(text.substring(start, end + 1));
        } catch (Exception error) {
            return null;
        }
    }

    private static String time(long at) {
        return new SimpleDateFormat("HH:mm", Locale.ENGLISH).format(new Date(at));
    }

    private static String dateKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(new Date());
    }

    private static String bucket(long at) {
        return new SimpleDateFormat("yyyy-MM-dd-HH", Locale.ENGLISH)
                .format(new Date(at));
    }

    private static String minuteBucket(long at) {
        return new SimpleDateFormat("yyyy-MM-dd-HH-mm", Locale.ENGLISH)
                .format(new Date(at));
    }

    private static String clip(String value, int length) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= length ? clean : clean.substring(0, length);
    }
}
