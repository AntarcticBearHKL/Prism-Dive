package com.cream.launcher;

import android.content.Context;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import androidx.annotation.Nullable;

/**
 * Builds the single chronological agenda shown on the home screen: to-dos,
 * calendar events, notifications/messages and agent reports/surfaces.
 */
final class AgendaFeed {

    static final int KIND_TODO = 0;
    static final int KIND_EVENT = 1;
    static final int KIND_NOTIFICATION = 2;
    static final int KIND_REPORT = 3;
    static final int KIND_REPLY = 4;
    static final int KIND_SURFACE = 5;

    static final class Item {
        long sortTime;
        boolean allDay;
        int kind;
        String id = "";
        String label = "";
        String title = "";
        String subtitle = "";
        String body = "";
        String markdown = "";
        String meta = "";
        String refId = "";
        String packageName = "";
        LocalDate date;
        boolean done;
        AgentSurface surface;
        /** True when this TODO entry is the per-day checklist card. */
        boolean todoSummary;
        /** Concrete to-dos created on this day, shown inline in the home card. */
        @Nullable
        List<MiniAppStore.Todo> groupedTodos;
        /** Number of notifications folded into this entry (same app + same title). */
        int groupCount = 1;
        /** Grouping key (package/app + title) used for the read marker. */
        String groupKey = "";
        /** Folded notifications for a notification entry, newest first. */
        @Nullable
        List<NotificationCenter.Item> groupedNotices;
    }

    static final class Day {
        LocalDate date;
        String weather = "";
        String weekday = "";
        String month = "";
        int dayOfMonth;
        boolean today;
        final List<Item> items = new ArrayList<>();
    }

    final List<Day> days = new ArrayList<>();
    int todayIndex = 0;
    long builtAt;

    private static final DateTimeFormatter TIME_LABEL =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter TIME_24 =
            DateTimeFormatter.ofPattern("H:mm", Locale.ENGLISH);
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ENGLISH);

    private AgendaFeed() {
    }

    static AgendaFeed build(MiniAppStore store, AgentSurfaceStore surfaceStore,
                            NotificationCenter notificationCenter,
                            Map<String, Long> conversationCreated,
                            String todayWeather, Map<String, String> dailyWeather) {
        AgendaFeed feed = new AgendaFeed();
        long now = System.currentTimeMillis();
        feed.builtAt = now;
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        LocalDate minDate = today.minusDays(14);
        LocalDate maxDate = today.plusDays(4);
        List<Item> candidates = new ArrayList<>();

        // 1. To-dos: one checklist card per creation day with the actual items
        //    inline on the home timeline; the full list stays in the TODO page.
        if (store != null) {
            TreeMap<LocalDate, List<MiniAppStore.Todo>> todoGroups = new TreeMap<>();
            for (MiniAppStore.Todo todo : store.todos()) {
                if (todo == null || todo.text == null || todo.text.trim().isEmpty()) continue;
                LocalDate date = dateOf(todo.created, zone);
                if (date == null || date.isBefore(minDate) || date.isAfter(today.plusDays(60))) {
                    continue;
                }
                List<MiniAppStore.Todo> group = todoGroups.get(date);
                if (group == null) {
                    group = new ArrayList<>();
                    todoGroups.put(date, group);
                }
                group.add(todo);
            }
            for (Map.Entry<LocalDate, List<MiniAppStore.Todo>> summary : todoGroups.entrySet()) {
                List<MiniAppStore.Todo> group = summary.getValue();
                if (group == null || group.isEmpty()) continue;
                int count = group.size();
                Item item = new Item();
                item.kind = KIND_TODO;
                item.id = "todo-summary:" + summary.getKey();
                item.date = summary.getKey();
                item.allDay = true;
                item.sortTime = 0L;
                item.label = "TODO";
                item.title = count + " 条待办";
                item.meta = "待办";
                item.todoSummary = true;
                item.groupCount = count;
                item.groupedTodos = new ArrayList<>(group);
                candidates.add(item);
            }

            // 2. Calendar events inside the visible range (recurrence handled by the store).
            LocalDate eventStart = today.minusDays(14);
            LocalDate eventEnd = today.plusDays(60);
            for (MiniAppStore.CalendarOccurrence occurrence
                    : store.calendarOccurrences(eventStart.toString(), eventEnd.toString())) {
                MiniAppStore.CalendarEvent event = occurrence.event;
                if (event == null) continue;
                LocalDate date = parseDate(occurrence.date);
                if (date == null || date.isBefore(eventStart) || date.isAfter(eventEnd)) continue;
                Item item = new Item();
                item.kind = KIND_EVENT;
                item.id = "event:" + event.id + ":" + occurrence.date;
                item.refId = event.id;
                item.date = date;
                timePoint(item, event.time, zone);
                item.allDay = item.sortTime <= 0L;
                item.label = !item.allDay
                        ? formatTimeLabel(item.sortTime, zone) : "TODO";
                item.title = event.title == null ? "" : event.title.trim();
                if (item.title.isEmpty()) continue;
                item.body = event.note == null ? "" : event.note.trim();
                item.subtitle = item.body;
                item.meta = "日程";
                candidates.add(item);
            }
        }

        // 3. Notifications & messages, merged with the archive, then folded by
        //    package + title: one entry at the latest time, showing the newest
        //    body and how many notifications were folded into it. Notifications
        //    at or before the group's latest acknowledged ("知道了") marker stay
        //    hidden; only the stack after that marker is shown.
        if (notificationCenter != null) {
            LinkedHashMap<String, NotificationCenter.Item> merged = new LinkedHashMap<>();
            for (NotificationCenter.Item item : notificationCenter.history()) {
                if (item != null && item.id != null && !item.id.isEmpty()) {
                    merged.put(item.id, item);
                }
            }
            for (NotificationCenter.Item item : notificationCenter.list()) {
                if (item != null && item.id != null && !item.id.isEmpty()) {
                    merged.put(item.id, item);
                }
            }
            LinkedHashMap<String, List<NotificationCenter.Item>> groups = new LinkedHashMap<>();
            for (NotificationCenter.Item notice : merged.values()) {
                if (notice == null || notice.postTime <= 0L) continue;
                LocalDate date = dateOf(notice.postTime, zone);
                // Notifications/messages cannot exist on future dates.
                if (date == null || date.isAfter(today) || date.isBefore(minDate)) continue;
                String body = notice.body == null ? "" : notice.body.trim();
                String app = notice.appLabel == null ? "" : notice.appLabel.trim();
                String title = notice.title == null ? "" : notice.title.trim();
                if (title.isEmpty()) title = app;
                if (title.isEmpty() && body.isEmpty()) continue;
                String key = NotificationArchive.groupKey(
                        notice.packageName, notice.appLabel, notice.title);
                List<NotificationCenter.Item> group = groups.get(key);
                if (group == null) {
                    group = new ArrayList<>();
                    groups.put(key, group);
                }
                group.add(notice);
            }
            Map<String, NotificationArchive.ReadMarker> readMarkers =
                    notificationCenter.readMarkers();
            for (Map.Entry<String, List<NotificationCenter.Item>> entry : groups.entrySet()) {
                String groupKey = entry.getKey();
                List<NotificationCenter.Item> group =
                        unreadNotices(entry.getValue(), readMarkers.get(groupKey));
                if (group.isEmpty()) continue;
                NotificationCenter.Item latest = group.get(0);
                LocalDate date = dateOf(latest.postTime, zone);
                if (date == null) continue;
                String app = latest.appLabel == null ? "" : latest.appLabel.trim();
                String title = latest.title == null ? "" : latest.title.trim();
                if (title.isEmpty()) title = app;
                String body = latest.body == null ? "" : latest.body.trim();
                Item item = new Item();
                item.kind = KIND_NOTIFICATION;
                item.id = "notice:" + latest.id;
                item.refId = latest.id;
                item.groupKey = groupKey;
                item.packageName = latest.packageName == null ? "" : latest.packageName;
                item.date = date;
                item.sortTime = latest.postTime;
                item.label = formatTimeLabel(latest.postTime, zone);
                item.title = title;
                item.subtitle = body;
                item.body = body;
                item.meta = app.isEmpty() ? "通知" : app;
                item.groupCount = group.size();
                item.groupedNotices = group;
                candidates.add(item);
            }
        }

        // 4. Active reports / replies and other live agent surfaces.
        if (surfaceStore != null) {
            LinkedHashMap<String, AgentSurface> included = new LinkedHashMap<>();
            for (AgentSurface surface : surfaceStore.allSurfaces()) {
                if (!isReportLike(surface)) continue;
                if (surface.id == null || surface.id.startsWith(ProactiveEngine.PREFIX)) continue;
                // Only live reports/replies stay on the home timeline. Archived,
                // dismissed or superseded ones live in the archive page instead.
                if (!surface.isOpen()) continue;
                included.put(surface.id, surface);
            }
            for (AgentSurface surface : surfaceStore.activeHomeSurfaces()) {
                if (surface == null || surface.id == null) continue;
                if (surface.id.startsWith(ProactiveEngine.PREFIX)) continue;
                if (AgentSurface.TYPE_NOTIFICATION_DIGEST.equals(surface.type)) continue;
                included.put(surface.id, surface);
            }
            for (AgentSurface surface : included.values()) {
                long time = surface.createdAt > 0L ? surface.createdAt : now;
                if (isReportLike(surface) && conversationCreated != null
                        && surface.conversationId != null) {
                    Long questionTime = conversationCreated.get(surface.conversationId);
                    if (questionTime != null && questionTime > 0L) time = questionTime;
                }
                LocalDate date = dateOf(time, zone);
                if (date == null) date = today;
                if (date.isBefore(minDate)) {
                    // Older active reports are clamped to the start of the window.
                    date = minDate;
                }
                if (date.isAfter(today.plusDays(60))) date = today.plusDays(60);

                Item item;
                if (isReportLike(surface)) {
                    item = archiveItem(surface);
                    item.sortTime = time;
                    item.date = date;
                    item.label = formatTimeLabel(time, zone);
                } else {
                    item = new Item();
                    item.id = "surface:" + surface.id;
                    item.refId = surface.id == null ? "" : surface.id;
                    item.kind = KIND_SURFACE;
                    item.date = date;
                    item.sortTime = time;
                    item.label = formatTimeLabel(time, zone);
                    item.surface = surface;
                    item.title = surface.title == null || surface.title.trim().isEmpty()
                            ? surfaceTypeLabel(surface.type) : surface.title.trim();
                    item.subtitle = surface.subtitle == null ? "" : surface.subtitle.trim();
                    item.body = item.subtitle;
                    item.meta = surfaceTypeLabel(surface.type);
                }
                candidates.add(item);
            }
        }

        // Clamp old reports/todos to the start edge and extend the future edge for events.
        for (Item item : candidates) {
            if (item.date == null) continue;
            if (item.date.isBefore(minDate)) item.date = minDate;
            if (item.date.isAfter(maxDate)) maxDate = item.date;
        }
        // Fill every day in the visible range so quiet days still appear faded.
        TreeMap<LocalDate, Day> byDate = new TreeMap<>();
        for (LocalDate date = minDate; !date.isAfter(maxDate); date = date.plusDays(1)) {
            byDate.put(date, newDay(date, today, todayWeather, dailyWeather));
        }
        for (Item item : candidates) {
            if (item.date == null) continue;
            Day day = byDate.get(item.date);
            if (day != null) day.items.add(item);
        }

        for (Day day : byDate.values()) {
            day.items.sort((a, b) -> {
                if (a.allDay != b.allDay) return a.allDay ? -1 : 1;
                int byTime = Long.compare(a.sortTime, b.sortTime);
                if (byTime != 0) return byTime;
                int byKind = Integer.compare(a.kind, b.kind);
                if (byKind != 0) return byKind;
                return a.title.compareToIgnoreCase(b.title);
            });
            if (day.today) feed.todayIndex = feed.days.size();
            feed.days.add(day);
        }
        feed.todayIndex = Math.max(0, Math.min(feed.days.size() - 1, feed.todayIndex));
        return feed;
    }

    static boolean isReportLike(AgentSurface surface) {
        return surface != null && (AgentSurface.TYPE_REPORT.equals(surface.type)
                || AgentSurface.TYPE_REPLY.equals(surface.type));
    }

    /** A report/reply detail item usable both in the stream and the report drawer. */
    @Nullable
    static Item archiveItem(AgentSurface surface) {
        if (surface == null) return null;
        ZoneId zone = ZoneId.systemDefault();
        long time = surface.createdAt > 0L ? surface.createdAt : surface.updatedAt;
        Item item = new Item();
        item.id = "surface:" + surface.id;
        item.refId = surface.id == null ? "" : surface.id;
        item.sortTime = time;
        item.date = dateOf(time, zone);
        item.label = formatTimeLabel(time, zone);
        item.surface = surface;
        boolean reply = AgentSurface.TYPE_REPLY.equals(surface.type);
        String markdown = ReportMarkdown.markdownFor(surface);
        item.kind = reply ? KIND_REPLY : KIND_REPORT;
        item.markdown = markdown;
        item.body = markdown;
        item.title = surfaceDisplayTitle(surface, markdown);
        String summary = surface.subtitle == null ? "" : surface.subtitle.trim();
        if (summary.isEmpty()) {
            String plain = ReportMarkdown.plainText(markdown);
            String title = item.title == null ? "" : item.title;
            if (!title.isEmpty() && plain.startsWith(title)) {
                plain = plain.substring(title.length());
                int start = 0;
                while (start < plain.length()) {
                    char c = plain.charAt(start);
                    if (!Character.isWhitespace(c) && c != '：' && c != ':' && c != '·' && c != '-') break;
                    start++;
                }
                plain = plain.substring(start);
            }
            summary = RichText.excerpt(plain, 180);
        }
        item.subtitle = summary;
        item.meta = reply ? "回复" : "报告";
        return item;
    }

    private static Day newDay(LocalDate date, LocalDate today, String todayWeather,
                              Map<String, String> dailyWeather) {
        Day day = new Day();
        day.date = date;
        day.today = date.equals(today);
        day.dayOfMonth = date.getDayOfMonth();
        day.weekday = date.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
        day.month = date.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
        String weather = "";
        if (dailyWeather != null) {
            String forecast = dailyWeather.get(date.toString());
            if (forecast != null) weather = forecast.trim();
        }
        if (date.equals(today) && todayWeather != null && !todayWeather.trim().isEmpty()) {
            weather = todayWeather.trim();
        }
        day.weather = weather;
        return day;
    }

    private static void timePoint(Item item, String rawTime, ZoneId zone) {
        item.sortTime = 0L;
        if (rawTime == null || rawTime.trim().isEmpty() || item.date == null) return;
        try {
            LocalTime time = LocalTime.parse(rawTime.trim(), TIME_24);
            item.sortTime = item.date.atTime(time).atZone(zone).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            // Leave as an all-day item if the time is not parseable.
        }
    }

    static LocalDate dateOf(long millis, ZoneId zone) {
        if (millis <= 0L) return null;
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            return LocalDate.parse(value);
        } catch (Exception ignored) {
            return null;
        }
    }

    static String formatTimeLabel(long millis, ZoneId zone) {
        if (millis <= 0L) return "";
        LocalTime time = Instant.ofEpochMilli(millis).atZone(zone).toLocalTime();
        return TIME_LABEL.format(time);
    }

    /**
     * Returns the notifications that came after the group's latest read marker,
     * newest first. When the marker itself is no longer present in the merged
     * history, every notification posted after its post time counts as unread.
     */
    private static List<NotificationCenter.Item> unreadNotices(
            List<NotificationCenter.Item> notices,
            @Nullable NotificationArchive.ReadMarker marker) {
        List<NotificationCenter.Item> sorted = new ArrayList<>(notices);
        sorted.sort((a, b) -> Long.compare(b.postTime, a.postTime));
        if (marker == null) return sorted;
        int readIndex = -1;
        if (marker.readId != null && !marker.readId.isEmpty()) {
            for (int i = 0; i < sorted.size(); i++) {
                if (marker.readId.equals(sorted.get(i).id)) {
                    readIndex = i;
                    break;
                }
            }
        }
        if (readIndex >= 0) {
            return readIndex == 0
                    ? new ArrayList<>() : new ArrayList<>(sorted.subList(0, readIndex));
        }
        List<NotificationCenter.Item> unread = new ArrayList<>();
        for (NotificationCenter.Item notice : sorted) {
            if (notice.postTime > marker.readPostTime) unread.add(notice);
        }
        return unread;
    }

    static String formatNotificationStamp(long millis, ZoneId zone) {
        if (millis <= 0L) return "";
        return STAMP.format(Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime());
    }

    static String monthAbbr(LocalDate date) {
        return date == null ? "" : date.getMonth()
                .getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toUpperCase(Locale.ENGLISH);
    }

    static String weatherLine(Context context, String temperature, String condition) {
        String temp = temperature == null ? "" : temperature.trim();
        temp = temp.replace("°C", "°").replace("°c", "°");
        if (temp.endsWith("C") || temp.endsWith("c")) {
            temp = temp.substring(0, temp.length() - 1) + "°";
        }
        if (temp.isEmpty() || "--°".equals(temp)) return "";
        String cond = localizedWeather(condition);
        return cond.isEmpty() ? temp : temp + " " + cond;
    }

    static String localizedWeather(String raw) {
        if (raw == null) return "";
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (value.isEmpty() || "WEATHER".equals(value)) return "";
        if (value.contains("THUNDER")) return "雷阵雨";
        if (value.contains("SNOW") || value.contains("SLEET")) return "雪";
        if (value.contains("RAIN") || value.contains("SHOWER") || value.contains("DRIZZLE")) return "雨";
        if (value.contains("FOG") || value.contains("MIST") || value.contains("HAZE")) return "雾";
        if (value.contains("WIND")) return "大风";
        if (value.contains("PARTLY")) return "多云";
        if (value.contains("CLOUD") || value.contains("OVERCAST")) return "阴";
        if (value.contains("CLEAR") || value.contains("SUN") || value.contains("FAIR")) return "晴";
        return raw.trim();
    }

    static String surfaceDisplayTitle(AgentSurface surface, String markdown) {
        String title = surface == null || surface.title == null ? "" : surface.title.trim();
        if (!title.isEmpty()) return title;
        String plain = ReportMarkdown.plainText(markdown == null ? "" : markdown);
        int newline = plain.indexOf('\n');
        String first = (newline >= 0 ? plain.substring(0, newline) : plain).trim();
        if (first.length() > 28) first = first.substring(0, 28) + "…";
        if (!first.isEmpty()) return first;
        return AgentSurface.TYPE_REPLY.equals(surface == null ? "" : surface.type) ? "回复" : "报告";
    }

    static String surfaceTypeLabel(String type) {
        if (AgentSurface.TYPE_REPORT.equals(type)) return "报告";
        if (AgentSurface.TYPE_REPLY.equals(type)) return "回复";
        if (AgentSurface.TYPE_HTML.equals(type)) return "页面";
        if (AgentSurface.TYPE_QUESTION.equals(type)) return "提问";
        if (AgentSurface.TYPE_CONFIRMATION.equals(type)) return "确认";
        if (AgentSurface.TYPE_FORM.equals(type)) return "表单";
        if (AgentSurface.TYPE_CHECKLIST.equals(type)) return "清单";
        if (AgentSurface.TYPE_PROGRESS.equals(type)) return "进度";
        if (AgentSurface.TYPE_TIMELINE.equals(type)) return "时间线";
        if (AgentSurface.TYPE_COMPARISON.equals(type)) return "对比";
        if (AgentSurface.TYPE_ALERT.equals(type)) return "提醒";
        if (AgentSurface.TYPE_ARTIFACT.equals(type)) return "结果";
        return "条目";
    }
}
