package com.cream.launcher;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Process;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Daily usage aggregates rebuilt from Android's UsageEvents.
 *
 * <p>Screen-on intervals, unlocks and app foreground intervals are split at
 * midnight so every row belongs to one local calendar day. Rebuilding a day
 * replaces only that day's rows; days with no system events are left alone.</p>
 */
final class UsageArchive extends SQLiteOpenHelper {

    private static final String DB_NAME = "usage_log.db";
    private static final int DB_VERSION = 2;
    private static final String PREF_LAST_FULL = "usage_last_full_sync";
    private static final long MIN_SYNC_GAP = 5L * 60L * 1000L;
    private static volatile UsageArchive instance;

    static final class DayDevice {
        String date = "";
        long screenOnMs;
        int screenOnCount;
        int unlocks;
    }

    static final class AppUsage {
        String date = "";
        String packageName = "";
        String app = "";
        long foregroundMs;
        int openCount;
        long firstUsed;
        long lastUsed;
    }

    static final class LauncherDay {
        String date = "";
        long openMs;
        int sessions;
    }

    static final class Session {
        long start;
        long end;
    }

    private final Context context;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean syncing = new AtomicBoolean(false);
    private final Map<String, String> labels = new HashMap<>();
    private long lastAttemptAt;

    private UsageArchive(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
        this.context = context.getApplicationContext();
    }

    static synchronized UsageArchive get(Context context) {
        if (instance == null) {
            instance = new UsageArchive(context);
        }
        return instance;
    }

    static boolean hasUsageAccess(Context context) {
        try {
            AppOpsManager ops = (AppOpsManager) context.getSystemService(
                    Context.APP_OPS_SERVICE);
            return ops != null && ops.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), context.getPackageName())
                    == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE daily_device ("
                + "day TEXT PRIMARY KEY,"
                + "screen_on_ms INTEGER,"
                + "screen_on_count INTEGER,"
                + "unlock_count INTEGER,"
                + "updated_at INTEGER)");
        db.execSQL("CREATE TABLE daily_app ("
                + "day TEXT,"
                + "package TEXT,"
                + "app TEXT,"
                + "foreground_ms INTEGER,"
                + "open_count INTEGER,"
                + "first_used INTEGER,"
                + "last_used INTEGER,"
                + "PRIMARY KEY(day, package))");
        db.execSQL("CREATE INDEX idx_daily_app_day ON daily_app(day, foreground_ms)");
        createLauncherTables(db);
    }

    private static void createLauncherTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS launcher_sessions ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "started INTEGER NOT NULL,"
                + "ended INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS daily_launcher ("
                + "day TEXT PRIMARY KEY,"
                + "open_ms INTEGER,"
                + "sessions INTEGER,"
                + "updated_at INTEGER)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_launcher_start"
                + " ON launcher_sessions(started)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        createLauncherTables(db);
    }

    void syncAsync() {
        if (!hasUsageAccess(context)) return;
        long now = System.currentTimeMillis();
        if (now - lastAttemptAt < MIN_SYNC_GAP) return;
        if (!syncing.compareAndSet(false, true)) return;
        lastAttemptAt = now;
        worker.execute(() -> {
            try {
                syncBlocking();
            } finally {
                syncing.set(false);
            }
        });
    }

    /** Tools call this to make sure the day they are reading is current. */
    synchronized void syncNow() {
        if (!hasUsageAccess(context)) return;
        syncBlocking();
    }

    synchronized void launcherOpened() {
        long now = System.currentTimeMillis();
        closeOpenSessions(now);
        android.content.ContentValues values = new android.content.ContentValues();
        values.put("started", now);
        values.put("ended", 0L);
        try {
            getWritableDatabase().insert("launcher_sessions", null, values);
        } catch (Exception ignored) {
        }
        refreshLauncherDays(2);
    }

    synchronized void launcherClosed() {
        try {
            android.content.ContentValues values = new android.content.ContentValues();
            values.put("ended", System.currentTimeMillis());
            getWritableDatabase().update("launcher_sessions", values, "ended=0",
                    null);
        } catch (Exception ignored) {
        }
        refreshLauncherDays(2);
    }

    private void closeOpenSessions(long now) {
        try (Cursor cursor = getReadableDatabase().query("launcher_sessions",
                new String[]{"id", "started"}, "ended=0", null, null, null, null)) {
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                long started = cursor.getLong(1);
                long ended = Math.min(now, started + 8L * 60L * 60L * 1000L);
                android.content.ContentValues values = new android.content.ContentValues();
                values.put("ended", Math.max(started, ended));
                getWritableDatabase().update("launcher_sessions", values,
                        "id=?", new String[]{String.valueOf(id)});
            }
        } catch (Exception ignored) {
        }
    }

    synchronized void refreshLauncherDays(int days) {
        long now = System.currentTimeMillis();
        LocalDate first = LocalDate.now().minusDays(Math.max(1, days) - 1L);
        long since = first.atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        Map<String, LauncherDay> out = new HashMap<>();
        try (Cursor cursor = getReadableDatabase().query("launcher_sessions",
                new String[]{"started", "ended"}, "ended=0 OR ended>=?",
                new String[]{String.valueOf(since)}, null, null, "started ASC")) {
            while (cursor.moveToNext()) {
                long start = cursor.getLong(0);
                long end = cursor.getLong(1);
                if (end == 0L) end = now;
                if (end <= start) continue;
                long cursorTime = start;
                while (cursorTime < end) {
                    String key = date(cursorTime).toString();
                    long dayEnd = endOfDay(cursorTime);
                    long chunkEnd = Math.min(end, dayEnd);
                    if (chunkEnd > cursorTime) {
                        LauncherDay day = out.get(key);
                        if (day == null) {
                            day = new LauncherDay();
                            day.date = key;
                            out.put(key, day);
                        }
                        day.openMs += chunkEnd - cursorTime;
                        if (cursorTime == start) day.sessions++;
                    }
                    cursorTime = chunkEnd;
                }
            }
        } catch (Exception ignored) {
        }
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            LocalDate day = first;
            while (!day.isAfter(LocalDate.now())) {
                String key = day.toString();
                db.delete("daily_launcher", "day=?", new String[]{key});
                LauncherDay value = out.get(key);
                if (value != null && value.openMs > 0) {
                    android.content.ContentValues row = new android.content.ContentValues();
                    row.put("day", key);
                    row.put("open_ms", value.openMs);
                    row.put("sessions", value.sessions);
                    row.put("updated_at", now);
                    db.insertWithOnConflict("daily_launcher", null, row,
                            SQLiteDatabase.CONFLICT_REPLACE);
                }
                day = day.plusDays(1);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    List<LauncherDay> launcherDays(int limit) {
        List<LauncherDay> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("daily_launcher", null,
                null, null, null, null, "day DESC",
                String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                LauncherDay day = new LauncherDay();
                day.date = cursor.getString(cursor.getColumnIndexOrThrow("day"));
                day.openMs = cursor.getLong(
                        cursor.getColumnIndexOrThrow("open_ms"));
                day.sessions = cursor.getInt(
                        cursor.getColumnIndexOrThrow("sessions"));
                out.add(day);
            }
        }
        return out;
    }

    LauncherDay launcherDay(String date) {
        try (Cursor cursor = getReadableDatabase().query("daily_launcher", null,
                "day=?", new String[]{date}, null, null, "1")) {
            if (!cursor.moveToFirst()) return null;
            LauncherDay day = new LauncherDay();
            day.date = date;
            day.openMs = cursor.getLong(cursor.getColumnIndexOrThrow("open_ms"));
            day.sessions = cursor.getInt(cursor.getColumnIndexOrThrow("sessions"));
            return day;
        }
    }

    List<Session> recentLauncherSessions(int limit) {
        List<Session> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("launcher_sessions",
                new String[]{"started", "ended"}, null, null, null, null,
                "started DESC", String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                Session session = new Session();
                session.start = cursor.getLong(0);
                session.end = cursor.getLong(1);
                out.add(session);
            }
        }
        return out;
    }

    private synchronized void syncBlocking() {
        String today = LocalDate.now().toString();
        String lastFull = context.getSharedPreferences("cream_launcher",
                Context.MODE_PRIVATE).getString(PREF_LAST_FULL, "");
        int days = today.equals(lastFull) ? 2 : 7;
        try {
            long end = System.currentTimeMillis();
            LocalDate first = LocalDate.now().minusDays(Math.max(1, days) - 1L);
            long start = first.atStartOfDay(ZoneId.systemDefault())
                    .toInstant().toEpochMilli();
            Aggregate aggregate = aggregate(start, end);
            store(aggregate, today);
            if (!today.equals(lastFull)) {
                context.getSharedPreferences("cream_launcher", Context.MODE_PRIVATE)
                        .edit().putString(PREF_LAST_FULL, today).apply();
            }
        } catch (Exception ignored) {
        }
    }

    private Aggregate aggregate(long start, long end) {
        Aggregate result = new Aggregate();
        UsageStatsManager usm = (UsageStatsManager)
                context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return result;
        UsageEvents events = usm.queryEvents(start, end);
        if (events == null) return result;
        List<Event> list = new ArrayList<>();
        UsageEvents.Event event = new UsageEvents.Event();
        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            flushEvent(event, list);
        }
        list.sort((a, b) -> Long.compare(a.time, b.time));

        Long screenOn = null;
        for (Event item : list) {
            if (item.type == UsageEvents.Event.SCREEN_INTERACTIVE) {
                if (screenOn == null) screenOn = item.time;
            } else if (item.type == UsageEvents.Event.SCREEN_NON_INTERACTIVE
                    || item.type == UsageEvents.Event.DEVICE_SHUTDOWN) {
                if (screenOn != null) {
                    addScreen(result, screenOn, item.time);
                    screenOn = null;
                }
            }
            if (item.type == UsageEvents.Event.KEYGUARD_HIDDEN) {
                Day day = result.day(item.time);
                day.unlocks++;
            }
        }
        if (screenOn != null) {
            long close = Math.min(end, endOfDay(screenOn));
            if (close > screenOn) addScreen(result, screenOn, close);
        }

        Map<String, Long> foreground = new HashMap<>();
        for (Event item : list) {
            String pkg = item.packageName;
            if (pkg == null || pkg.isEmpty()) continue;
            if (isForegroundStart(item.type)) {
                if (!foreground.containsKey(pkg)) {
                    foreground.put(pkg, item.time);
                    result.day(item.time).app(pkg).opens++;
                }
            } else if (isForegroundEnd(item.type)) {
                Long began = foreground.remove(pkg);
                if (began != null) addApp(result, pkg, began, item.time);
            }
        }
        for (Map.Entry<String, Long> entry : foreground.entrySet()) {
            long began = entry.getValue();
            long close = Math.min(end, endOfDay(began));
            if (close > began) addApp(result, entry.getKey(), began, close);
        }
        return result;
    }

    private void flushEvent(UsageEvents.Event event, List<Event> out) {
        Event item = new Event();
        item.type = event.getEventType();
        item.time = event.getTimeStamp();
        item.packageName = event.getPackageName();
        if (item.packageName == null) item.packageName = "";
        out.add(item);
    }

    private static boolean isForegroundStart(int type) {
        return type == UsageEvents.Event.ACTIVITY_RESUMED
                || type == UsageEvents.Event.MOVE_TO_FOREGROUND;
    }

    private static boolean isForegroundEnd(int type) {
        return type == UsageEvents.Event.ACTIVITY_PAUSED
                || type == UsageEvents.Event.MOVE_TO_BACKGROUND;
    }

    private void addScreen(Aggregate aggregate, long start, long end) {
        long cursor = start;
        while (cursor < end) {
            LocalDate date = date(cursor);
            long dayEnd = endOfDay(cursor);
            long chunkEnd = Math.min(end, dayEnd);
            if (chunkEnd > cursor) {
                Day day = aggregate.day(cursor);
                day.screenOnMs += chunkEnd - cursor;
                if (cursor == start) day.screenOnCount++;
            }
            cursor = chunkEnd;
        }
    }

    private void addApp(Aggregate aggregate, String pkg, long start, long end) {
        long cursor = start;
        while (cursor < end) {
            long dayEnd = endOfDay(cursor);
            long chunkEnd = Math.min(end, dayEnd);
            if (chunkEnd > cursor) {
                Day day = aggregate.day(cursor);
                Day.App app = day.app(pkg);
                app.foregroundMs += chunkEnd - cursor;
                if (app.first == 0L || cursor < app.first) app.first = cursor;
                if (chunkEnd > app.last) app.last = chunkEnd;
            }
            cursor = chunkEnd;
        }
    }

    private void store(Aggregate aggregate, String today) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Map.Entry<String, Day> entry : aggregate.days.entrySet()) {
                Day day = entry.getValue();
                boolean hasData = day.screenOnMs > 0 || day.screenOnCount > 0
                        || day.unlocks > 0 || !day.apps.isEmpty();
                if (!hasData && !entry.getKey().equals(today)) continue;
                db.delete("daily_device", "day=?", new String[]{entry.getKey()});
                db.delete("daily_app", "day=?", new String[]{entry.getKey()});
                android.content.ContentValues device = new android.content.ContentValues();
                device.put("day", entry.getKey());
                device.put("screen_on_ms", day.screenOnMs);
                device.put("screen_on_count", day.screenOnCount);
                device.put("unlock_count", day.unlocks);
                device.put("updated_at", System.currentTimeMillis());
                db.insertWithOnConflict("daily_device", null, device,
                        SQLiteDatabase.CONFLICT_REPLACE);
                for (Day.App app : day.apps.values()) {
                    if (app.foregroundMs <= 0 && app.opens <= 0) continue;
                    android.content.ContentValues row = new android.content.ContentValues();
                    row.put("day", entry.getKey());
                    row.put("package", app.packageName);
                    row.put("app", label(app.packageName));
                    row.put("foreground_ms", app.foregroundMs);
                    row.put("open_count", app.opens);
                    row.put("first_used", app.first);
                    row.put("last_used", app.last);
                    db.insertWithOnConflict("daily_app", null, row,
                            SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private String label(String packageName) {
        String cached = labels.get(packageName);
        if (cached != null) return cached;
        String label = packageName;
        try {
            PackageManager pm = context.getPackageManager();
            label = pm.getApplicationLabel(
                    pm.getApplicationInfo(packageName, 0)).toString();
        } catch (Exception ignored) {
        }
        labels.put(packageName, label);
        return label;
    }

    private static LocalDate date(long time) {
        return Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate();
    }

    private static long endOfDay(long time) {
        return date(time).plusDays(1).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
    }

    List<DayDevice> days(int limit) {
        List<DayDevice> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("daily_device", null,
                null, null, null, null, "day DESC",
                String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                DayDevice day = new DayDevice();
                day.date = cursor.getString(cursor.getColumnIndexOrThrow("day"));
                day.screenOnMs = cursor.getLong(
                        cursor.getColumnIndexOrThrow("screen_on_ms"));
                day.screenOnCount = cursor.getInt(
                        cursor.getColumnIndexOrThrow("screen_on_count"));
                day.unlocks = cursor.getInt(
                        cursor.getColumnIndexOrThrow("unlock_count"));
                out.add(day);
            }
        }
        return out;
    }

    DayDevice day(String date) {
        try (Cursor cursor = getReadableDatabase().query("daily_device", null,
                "day=?", new String[]{date}, null, null, "1")) {
            if (!cursor.moveToFirst()) return null;
            DayDevice day = new DayDevice();
            day.date = date;
            day.screenOnMs = cursor.getLong(
                    cursor.getColumnIndexOrThrow("screen_on_ms"));
            day.screenOnCount = cursor.getInt(
                    cursor.getColumnIndexOrThrow("screen_on_count"));
            day.unlocks = cursor.getInt(
                    cursor.getColumnIndexOrThrow("unlock_count"));
            return day;
        }
    }

    List<AppUsage> topApps(String date, int limit) {
        List<AppUsage> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("daily_app", null,
                "day=?", new String[]{date}, null, null,
                "foreground_ms DESC", String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                AppUsage app = new AppUsage();
                app.date = date;
                app.packageName = cursor.getString(
                        cursor.getColumnIndexOrThrow("package"));
                app.app = cursor.getString(cursor.getColumnIndexOrThrow("app"));
                app.foregroundMs = cursor.getLong(
                        cursor.getColumnIndexOrThrow("foreground_ms"));
                app.openCount = cursor.getInt(
                        cursor.getColumnIndexOrThrow("open_count"));
                app.firstUsed = cursor.getLong(
                        cursor.getColumnIndexOrThrow("first_used"));
                app.lastUsed = cursor.getLong(
                        cursor.getColumnIndexOrThrow("last_used"));
                out.add(app);
            }
        }
        return out;
    }

    private static final class Event {
        int type;
        long time;
        String packageName = "";
    }

    private static final class Aggregate {
        final Map<String, Day> days = new LinkedHashMap<>();

        Day day(long time) {
            String key = date(time).toString();
            Day day = days.get(key);
            if (day == null) {
                day = new Day(key);
                days.put(key, day);
            }
            return day;
        }
    }

    private static final class Day {
        final String date;
        long screenOnMs;
        int screenOnCount;
        int unlocks;
        final Map<String, App> apps = new LinkedHashMap<>();

        Day(String date) {
            this.date = date;
        }

        App app(String packageName) {
            App app = apps.get(packageName);
            if (app == null) {
                app = new App(packageName);
                apps.put(packageName, app);
            }
            return app;
        }

        static final class App {
            final String packageName;
            long foregroundMs;
            int opens;
            long first;
            long last;

            App(String packageName) {
                this.packageName = packageName;
            }
        }
    }
}
