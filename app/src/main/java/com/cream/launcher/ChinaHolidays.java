package com.cream.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Chinese public-holiday data from timor.tech, cached per year on device.
 * A holiday entry can be a day off (holiday=true) or an adjusted workday
 * (holiday=false, the "调休上班" days).
 */
public final class ChinaHolidays {
    private static final String TAG = "CreamHoliday";
    private static final String PREFS = "china_holidays";
    private static final String API = "https://timor.tech/api/holiday/year/";
    private static final long FRESH_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long RETRY_MS = 30L * 60L * 1000L;

    private static final Map<Integer, Map<String, Holiday>> CACHE = new HashMap<>();
    private static final Set<Integer> LOADING = Collections.synchronizedSet(new HashSet<>());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Holiday> FALLBACK_2026 = new HashMap<>();

    static {
        addFallback("2026-01-01", "元旦", "", true, 3);
        addFallback("2026-01-02", "元旦", "", true, 2);
        addFallback("2026-01-03", "元旦", "", true, 2);
        addFallback("2026-01-04", "元旦后补班", "元旦", false, 1);
        addFallback("2026-02-14", "春节前补班", "春节", false, 1);
        addFallback("2026-02-15", "春节", "", true, 2);
        addFallback("2026-02-16", "除夕", "", true, 3);
        addFallback("2026-02-17", "初一", "", true, 3);
        addFallback("2026-02-18", "初二", "", true, 3);
        addFallback("2026-02-19", "初三", "", true, 3);
        addFallback("2026-02-20", "初四", "", true, 2);
        addFallback("2026-02-21", "初五", "", true, 2);
        addFallback("2026-02-22", "初六", "", true, 2);
        addFallback("2026-02-23", "初七", "", true, 2);
        addFallback("2026-02-28", "春节后补班", "春节", false, 1);
        addFallback("2026-04-04", "清明节", "", true, 2);
        addFallback("2026-04-05", "清明节", "", true, 3);
        addFallback("2026-04-06", "清明节", "", true, 2);
        addFallback("2026-05-01", "劳动节", "", true, 3);
        addFallback("2026-05-02", "劳动节", "", true, 3);
        addFallback("2026-05-03", "劳动节", "", true, 2);
        addFallback("2026-05-04", "劳动节", "", true, 2);
        addFallback("2026-05-05", "劳动节", "", true, 2);
        addFallback("2026-05-09", "劳动节后补班", "劳动节", false, 1);
        addFallback("2026-06-19", "端午节", "", true, 3);
        addFallback("2026-06-20", "端午节", "", true, 2);
        addFallback("2026-06-21", "端午节", "", true, 2);
        addFallback("2026-09-20", "国庆节前补班", "国庆节", false, 1);
        addFallback("2026-09-25", "中秋节", "", true, 3);
        addFallback("2026-09-26", "中秋节", "", true, 2);
        addFallback("2026-09-27", "中秋节", "", true, 2);
        addFallback("2026-10-01", "国庆节", "", true, 3);
        addFallback("2026-10-02", "国庆节", "", true, 3);
        addFallback("2026-10-03", "国庆节", "", true, 3);
        addFallback("2026-10-04", "国庆节", "", true, 2);
        addFallback("2026-10-05", "国庆节", "", true, 2);
        addFallback("2026-10-06", "国庆节", "", true, 2);
        addFallback("2026-10-07", "国庆节", "", true, 2);
        addFallback("2026-10-10", "国庆节后补班", "国庆节", false, 1);
    }

    private static void addFallback(String date, String name, String target,
                                    boolean holiday, int wage) {
        FALLBACK_2026.put(date, new Holiday(date, name, target, holiday, wage));
    }

    public static final class Holiday {
        public final String date;
        public final String name;
        public final String target;
        public final boolean holiday;
        public final int wage;

        Holiday(String date, String name, String target, boolean holiday, int wage) {
            this.date = date;
            this.name = name == null ? "" : name;
            this.target = target == null ? "" : target;
            this.holiday = holiday;
            this.wage = wage;
        }
    }

    private ChinaHolidays() {
    }

    public static Map<String, Holiday> get(Context context, int year) {
        synchronized (CACHE) {
            Map<String, Holiday> cached = CACHE.get(year);
            if (cached != null) return cached;
        }
        SharedPreferences preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Map<String, Holiday> parsed = parse(preferences.getString("data_" + year, ""));
        if (parsed.isEmpty() && year == 2026) {
            parsed = new HashMap<>(FALLBACK_2026);
        }
        synchronized (CACHE) {
            CACHE.put(year, parsed);
        }
        return parsed;
    }

    /** Load the year from cache immediately, then refresh it in the background. */
    public static void ensure(Context context, int year, Runnable onReady) {
        Context app = context.getApplicationContext();
        SharedPreferences preferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long savedAt = preferences.getLong("saved_" + year, 0L);
        if (savedAt > 0 && System.currentTimeMillis() - savedAt < FRESH_MS) {
            return;
        }
        long attemptedAt = preferences.getLong("attempt_" + year, 0L);
        if (attemptedAt > 0 && System.currentTimeMillis() - attemptedAt < RETRY_MS) {
            return;
        }
        if (!LOADING.add(year)) return;
        preferences.edit().putLong("attempt_" + year, System.currentTimeMillis()).apply();
        IO.execute(() -> {
            String body = fetch(year);
            Map<String, Holiday> parsed = body == null ? null : parse(body);
            if (parsed != null) {
                preferences.edit()
                        .putString("data_" + year, body)
                        .putLong("saved_" + year, System.currentTimeMillis())
                        .apply();
                synchronized (CACHE) {
                    CACHE.put(year, parsed);
                }
            }
            LOADING.remove(year);
            if (parsed != null && onReady != null) {
                MAIN.post(onReady);
            }
        });
    }

    public static Holiday day(Context context, LocalDate date) {
        if (date == null) return null;
        return get(context, date.getYear()).get(date.toString());
    }

    /** A compact "春节 15–23 · 国庆节 1–7" line for the visible month. */
    public static String monthSummary(Context context, YearMonth month) {
        Map<String, Holiday> map = get(context, month.getYear());
        List<LocalDate> holidays = new ArrayList<>();
        for (int day = 1; day <= month.lengthOfMonth(); day++) {
            LocalDate date = month.atDay(day);
            Holiday value = map.get(date.toString());
            if (value != null && value.holiday) holidays.add(date);
        }
        if (holidays.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        int index = 0;
        while (index < holidays.size()) {
            LocalDate first = holidays.get(index);
            LocalDate last = first;
            while (index + 1 < holidays.size()
                    && holidays.get(index + 1).equals(last.plusDays(1))) {
                index++;
                last = holidays.get(index);
            }
            Holiday holiday = map.get(first.toString());
            String name = holiday == null || holiday.name.isEmpty() ? "假期" : holiday.name;
            if (out.length() > 0) out.append(" · ");
            out.append(name).append(' ');
            if (first.equals(last)) {
                out.append(first.getDayOfMonth());
            } else {
                out.append(first.getDayOfMonth()).append('–')
                        .append(last.getDayOfMonth());
            }
            index++;
        }
        return out.toString();
    }

    public static String recurrenceLabel(String recurrence) {
        if (recurrence == null) return "";
        switch (recurrence.toLowerCase(Locale.ROOT)) {
            case "daily":
                return "每天";
            case "weekly":
                return "每周";
            case "monthly":
                return "每月";
            case "yearly":
                return "每年";
            default:
                return "";
        }
    }

    private static String fetch(int year) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(API + year);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent",
                    "CreamLauncher/1.1 (Android; local calendar holiday cache)");
            int status = connection.getResponseCode();
            InputStream input = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            if (input == null) return null;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            input.close();
            if (status < 200 || status >= 300) return null;
            return output.toString(StandardCharsets.UTF_8.name());
        } catch (Exception error) {
            Log.w(TAG, "Unable to load holidays for " + year, error);
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static Map<String, Holiday> parse(String body) {
        Map<String, Holiday> out = new HashMap<>();
        if (body == null || body.trim().isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(body);
            if (root.optInt("code", -1) != 0) return out;
            JSONObject holiday = root.optJSONObject("holiday");
            if (holiday == null) return out;
            Iterator<String> keys = holiday.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject item = holiday.optJSONObject(key);
                if (item == null) continue;
                String date = item.optString("date", "");
                if (date.isEmpty()) continue;
                out.put(date, new Holiday(date,
                        item.optString("name", ""),
                        item.optString("target", ""),
                        item.optBoolean("holiday", false),
                        item.optInt("wage", 0)));
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to parse holiday response", error);
        }
        return out;
    }
}
