package com.cream.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** Local data for the small tools: to-do, calendar, diary, money and contacts. */
public final class MiniAppStore {

    public interface Listener {
        void onMiniAppsChanged();
    }

    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    public static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) LISTENERS.add(listener);
    }

    public static void removeListener(Listener listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        for (Listener listener : LISTENERS) {
            try {
                listener.onMiniAppsChanged();
            } catch (Exception ignored) {
            }
        }
    }

    private static final String PREFS = "mini_apps";
    private static final String KEY_TODO = "todos";
    private static final String KEY_CALENDAR = "calendar";
    private static final String KEY_DIARY = "diary";
    private static final String KEY_LEDGER = "ledger";
    private static final String KEY_CONTACTS = "contacts";
    private static final Object LOCK = new Object();

    private final SharedPreferences preferences;

    public MiniAppStore(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String today() {
        return LocalDate.now().toString();
    }

    public static final class Todo {
        public final String id;
        public String text;
        public boolean done;
        public final long created;

        Todo(String id, String text, boolean done, long created) {
            this.id = id;
            this.text = text;
            this.done = done;
            this.created = created;
        }

        JSONObject toJson() {
            JSONObject object = new JSONObject();
            try {
                object.put("id", id).put("text", text).put("done", done)
                        .put("created", created);
            } catch (Exception ignored) {
            }
            return object;
        }
    }

    public static final class CalendarEvent {
        public final String id;
        public final String date;
        public final String time;
        public final String title;
        public final String note;
        public final String recurrence;
        public final String until;

        CalendarEvent(String id, String date, String time, String title, String note,
                      String recurrence, String until) {
            this.id = id;
            this.date = date;
            this.time = time == null ? "" : time;
            this.title = title;
            this.note = note == null ? "" : note;
            this.recurrence = normalizeRecurrence(recurrence);
            this.until = until == null ? "" : until.trim();
        }

        JSONObject toJson() {
            JSONObject object = new JSONObject();
            try {
                object.put("id", id).put("date", date).put("time", time)
                        .put("title", title).put("note", note)
                        .put("recurrence", recurrence).put("until", until);
            } catch (Exception ignored) {
            }
            return object;
        }
    }

    public static final class CalendarOccurrence {
        public final CalendarEvent event;
        public final String date;

        CalendarOccurrence(CalendarEvent event, String date) {
            this.event = event;
            this.date = date;
        }
    }

    private static String normalizeRecurrence(String value) {
        if (value == null) return "none";
        switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "daily":
            case "weekly":
            case "monthly":
            case "yearly":
                return value.trim().toLowerCase(Locale.ROOT);
            default:
                return "none";
        }
    }

    public static final class DiaryEntry {
        public final String id;
        public final String date;
        public final String title;
        public final String body;
        public final List<String> images;
        public final long created;

        DiaryEntry(String id, String date, String title, String body,
                   List<String> images, long created) {
            this.id = id;
            this.date = date;
            this.title = title;
            this.body = body;
            this.images = images == null ? new ArrayList<>() : new ArrayList<>(images);
            this.created = created;
        }

        JSONObject toJson() {
            JSONObject object = new JSONObject();
            try {
                JSONArray imageArray = new JSONArray();
                for (String image : images) imageArray.put(image);
                object.put("id", id).put("date", date).put("title", title)
                        .put("body", body).put("images", imageArray)
                        .put("created", created);
            } catch (Exception ignored) {
            }
            return object;
        }
    }

    public static final class LedgerEntry {
        public final String id;
        public final String date;
        public final String type;
        public final String note;
        public final double amount;
        public final long created;

        LedgerEntry(String id, String date, String type, String note,
                    double amount, long created) {
            this.id = id;
            this.date = date;
            this.type = type;
            this.note = note == null || note.isEmpty() ? "—" : note;
            this.amount = amount;
            this.created = created;
        }

        JSONObject toJson() {
            JSONObject object = new JSONObject();
            try {
                object.put("id", id).put("date", date).put("type", type)
                        .put("note", note).put("amount", amount).put("created", created);
            } catch (Exception ignored) {
            }
            return object;
        }
    }

    public static final class Contact {
        public final String id;
        public String name;
        public String phone;
        public String email;
        public String company;
        public String note;
        public final long created;
        public long updated;

        Contact(String id, String name, String phone, String email,
                String company, String note, long created, long updated) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.phone = phone == null ? "" : phone;
            this.email = email == null ? "" : email;
            this.company = company == null ? "" : company;
            this.note = note == null ? "" : note;
            this.created = created;
            this.updated = updated;
        }

        JSONObject toJson() {
            JSONObject object = new JSONObject();
            try {
                object.put("id", id).put("name", name).put("phone", phone)
                        .put("email", email).put("company", company)
                        .put("note", note).put("created", created)
                        .put("updated", updated);
            } catch (Exception ignored) {
            }
            return object;
        }
    }

    public List<Todo> todos() {
        synchronized (LOCK) {
            List<Todo> items = new ArrayList<>();
            JSONArray array = load(KEY_TODO);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                items.add(new Todo(object.optString("id"),
                        object.optString("text"), object.optBoolean("done"),
                        object.optLong("created")));
            }
            items.sort((a, b) -> Long.compare(b.created, a.created));
            return items;
        }
    }

    public Todo addTodo(String text) {
        synchronized (LOCK) {
            String clean = text == null ? "" : text.trim();
            if (clean.isEmpty()) return null;
            Todo todo = new Todo(UUID.randomUUID().toString(), clean, false,
                    System.currentTimeMillis());
            JSONArray array = load(KEY_TODO);
            array.put(todo.toJson());
            save(KEY_TODO, array);
            notifyListeners();
            return todo;
        }
    }

    public Todo toggleTodo(String id) {
        synchronized (LOCK) {
            JSONArray array = load(KEY_TODO);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null || !id.equals(object.optString("id"))) continue;
                boolean done = !object.optBoolean("done");
                try {
                    object.put("done", done);
                } catch (Exception ignored) {
                }
                save(KEY_TODO, array);
                notifyListeners();
                return new Todo(object.optString("id"), object.optString("text"),
                        done, object.optLong("created"));
            }
            return null;
        }
    }

    public boolean removeTodo(String id) {
        synchronized (LOCK) {
            JSONArray array = load(KEY_TODO);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null && id.equals(object.optString("id"))) {
                    array.remove(i);
                    save(KEY_TODO, array);
                    notifyListeners();
                    return true;
                }
            }
            return false;
        }
    }

    public List<CalendarEvent> calendarEvents() {
        synchronized (LOCK) {
            List<CalendarEvent> items = new ArrayList<>();
            JSONArray array = load(KEY_CALENDAR);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                items.add(new CalendarEvent(object.optString("id"),
                        object.optString("date"), object.optString("time"),
                        object.optString("title"), object.optString("note"),
                        object.optString("recurrence", "none"),
                        object.optString("until", "")));
            }
            items.sort(Comparator.comparing((CalendarEvent event) -> event.date)
                    .thenComparing(event -> event.time)
                    .thenComparing(event -> event.title,
                            Comparator.nullsFirst(String::compareTo)));
            return items;
        }
    }

    public List<CalendarEvent> eventsOn(String date) {
        List<CalendarEvent> items = new ArrayList<>();
        List<CalendarEvent> all = calendarEvents();
        if (date == null || date.isEmpty()) return all;
        LocalDate target;
        try {
            target = LocalDate.parse(date);
        } catch (Exception error) {
            return items;
        }
        for (CalendarEvent event : all) {
            if (occursOn(event, target)) items.add(event);
        }
        return items;
    }

    public List<CalendarOccurrence> calendarOccurrences(String from, String to) {
        List<CalendarOccurrence> out = new ArrayList<>();
        LocalDate start;
        LocalDate end;
        try {
            start = LocalDate.parse(from);
            end = LocalDate.parse(to);
        } catch (Exception error) {
            return out;
        }
        if (end.isBefore(start)) return out;
        LocalDate last = start.plusDays(365);
        if (end.isAfter(last)) end = last;
        List<CalendarEvent> all = calendarEvents();
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            for (CalendarEvent event : all) {
                if (occursOn(event, date)) {
                    out.add(new CalendarOccurrence(event, date.toString()));
                }
            }
        }
        return out;
    }

    private static boolean occursOn(CalendarEvent event, LocalDate target) {
        LocalDate start;
        try {
            start = LocalDate.parse(event.date);
        } catch (Exception error) {
            return false;
        }
        if (target.isBefore(start)) return false;
        if (event.until != null && !event.until.isEmpty()) {
            try {
                if (target.isAfter(LocalDate.parse(event.until))) return false;
            } catch (Exception ignored) {
                // An invalid end date should not hide the whole series.
            }
        }
        switch (event.recurrence == null ? "none" : event.recurrence) {
            case "daily":
                return true;
            case "weekly":
                return start.getDayOfWeek() == target.getDayOfWeek();
            case "monthly":
                return start.getDayOfMonth() == target.getDayOfMonth();
            case "yearly":
                return start.getMonthValue() == target.getMonthValue()
                        && start.getDayOfMonth() == target.getDayOfMonth();
            default:
                return start.equals(target);
        }
    }

    public CalendarEvent addCalendarEvent(String date, String time, String title, String note) {
        return addCalendarEvent(date, time, title, note, "none", "");
    }

    public CalendarEvent addCalendarEvent(String date, String time, String title, String note,
                                          String recurrence, String until) {
        synchronized (LOCK) {
            String cleanTitle = title == null ? "" : title.trim();
            if (cleanTitle.isEmpty()) return null;
            CalendarEvent event = new CalendarEvent(UUID.randomUUID().toString(),
                    date == null || date.isEmpty() ? today() : date,
                    time == null ? "" : time.trim(), cleanTitle,
                    note == null ? "" : note.trim(),
                    recurrence, until);
            JSONArray array = load(KEY_CALENDAR);
            array.put(event.toJson());
            save(KEY_CALENDAR, array);
            notifyListeners();
            return event;
        }
    }

    public boolean removeCalendarEvent(String id) {
        synchronized (LOCK) {
            JSONArray array = load(KEY_CALENDAR);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null && id.equals(object.optString("id"))) {
                    array.remove(i);
                    save(KEY_CALENDAR, array);
                    notifyListeners();
                    return true;
                }
            }
            return false;
        }
    }

    public List<DiaryEntry> diary() {
        synchronized (LOCK) {
            List<DiaryEntry> items = new ArrayList<>();
            JSONArray array = load(KEY_DIARY);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                List<String> images = new ArrayList<>();
                JSONArray imageArray = object.optJSONArray("images");
                if (imageArray != null) {
                    for (int j = 0; j < imageArray.length(); j++) {
                        String path = imageArray.optString(j, "");
                        if (!path.isEmpty()) images.add(path);
                    }
                }
                items.add(new DiaryEntry(object.optString("id"),
                        object.optString("date"), object.optString("title"),
                        object.optString("body"), images, object.optLong("created")));
            }
            items.sort((a, b) -> {
                int byDate = b.date.compareTo(a.date);
                if (byDate != 0) return byDate;
                return Long.compare(b.created, a.created);
            });
            return items;
        }
    }

    public DiaryEntry addDiary(String date, String title, String body) {
        return addDiary(date, title, body, null);
    }

    public DiaryEntry addDiary(String date, String title, String body,
                               List<String> images) {
        synchronized (LOCK) {
            String cleanBody = body == null ? "" : body.trim();
            String cleanTitle = title == null ? "" : title.trim();
            if (cleanTitle.isEmpty() && cleanBody.isEmpty()
                    && (images == null || images.isEmpty())) return null;
            if (cleanTitle.isEmpty()) {
                int line = cleanBody.indexOf('\n');
                cleanTitle = (line > 0 ? cleanBody.substring(0, line) : cleanBody).trim();
                if (cleanTitle.length() > 40) cleanTitle = cleanTitle.substring(0, 40) + "…";
                if (cleanTitle.isEmpty()) cleanTitle = "IMAGE";
            }
            DiaryEntry entry = new DiaryEntry(UUID.randomUUID().toString(),
                    date == null || date.isEmpty() ? today() : date,
                    cleanTitle, cleanBody, images, System.currentTimeMillis());
            JSONArray array = load(KEY_DIARY);
            array.put(entry.toJson());
            save(KEY_DIARY, array);
            return entry;
        }
    }

    public boolean removeDiary(String id) {
        synchronized (LOCK) {
            JSONArray array = load(KEY_DIARY);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null && id.equals(object.optString("id"))) {
                    array.remove(i);
                    save(KEY_DIARY, array);
                    return true;
                }
            }
            return false;
        }
    }

    public List<LedgerEntry> ledger() {
        synchronized (LOCK) {
            List<LedgerEntry> items = new ArrayList<>();
            JSONArray array = load(KEY_LEDGER);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                items.add(new LedgerEntry(object.optString("id"),
                        object.optString("date"), object.optString("type"),
                        object.optString("note"), object.optDouble("amount", 0),
                        object.optLong("created")));
            }
            items.sort((a, b) -> {
                int byDate = b.date.compareTo(a.date);
                if (byDate != 0) return byDate;
                return Long.compare(b.created, a.created);
            });
            return items;
        }
    }

    public LedgerEntry addLedger(String date, String type, String note, double amount) {
        synchronized (LOCK) {
            if (amount <= 0 || Double.isNaN(amount) || Double.isInfinite(amount)) return null;
            String cleanType = "income".equals(type) ? "income" : "expense";
            LedgerEntry entry = new LedgerEntry(UUID.randomUUID().toString(),
                    date == null || date.isEmpty() ? today() : date,
                    cleanType, note, amount, System.currentTimeMillis());
            JSONArray array = load(KEY_LEDGER);
            array.put(entry.toJson());
            save(KEY_LEDGER, array);
            return entry;
        }
    }

    public boolean removeLedger(String id) {
        synchronized (LOCK) {
            JSONArray array = load(KEY_LEDGER);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null && id.equals(object.optString("id"))) {
                    array.remove(i);
                    save(KEY_LEDGER, array);
                    return true;
                }
            }
            return false;
        }
    }

    public List<Contact> contacts() {
        synchronized (LOCK) {
            List<Contact> items = new ArrayList<>();
            JSONArray array = load(KEY_CONTACTS);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                items.add(new Contact(object.optString("id"),
                        object.optString("name"), object.optString("phone"),
                        object.optString("email"), object.optString("company"),
                        object.optString("note"), object.optLong("created"),
                        object.optLong("updated")));
            }
            items.sort((a, b) -> {
                int byName = a.name.compareToIgnoreCase(b.name);
                if (byName != 0) return byName;
                return a.phone.compareTo(b.phone);
            });
            return items;
        }
    }

    public List<Contact> searchContacts(String query, int limit) {
        int max = limit <= 0 ? 20 : Math.min(limit, 200);
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Contact> out = new ArrayList<>();
        for (Contact contact : contacts()) {
            if (out.size() >= max) break;
            if (needle.isEmpty()) {
                out.add(contact);
                continue;
            }
            String haystack = (contact.name + " " + contact.phone + " "
                    + contact.email + " " + contact.company + " "
                    + contact.note).toLowerCase(Locale.ROOT);
            if (haystack.contains(needle)) out.add(contact);
        }
        return out;
    }

    public Contact addContact(String name, String phone, String email,
                              String company, String note) {
        synchronized (LOCK) {
            String cleanName = name == null ? "" : name.trim();
            String cleanPhone = phone == null ? "" : phone.trim();
            if (cleanName.isEmpty() && cleanPhone.isEmpty()) return null;
            if (cleanName.isEmpty()) cleanName = cleanPhone;
            long now = System.currentTimeMillis();
            Contact contact = new Contact(UUID.randomUUID().toString(), cleanName,
                    cleanPhone, email == null ? "" : email.trim(),
                    company == null ? "" : company.trim(),
                    note == null ? "" : note.trim(), now, now);
            JSONArray array = load(KEY_CONTACTS);
            array.put(contact.toJson());
            save(KEY_CONTACTS, array);
            return contact;
        }
    }

    /** Null keeps the existing value; use an empty string to clear one. */
    public Contact updateContact(String id, String name, String phone, String email,
                                 String company, String note) {
        synchronized (LOCK) {
            JSONArray array = load(KEY_CONTACTS);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null || !id.equals(object.optString("id"))) continue;
                String nextName = name == null ? object.optString("name") : name.trim();
                String nextPhone = phone == null ? object.optString("phone") : phone.trim();
                if (nextName.isEmpty() && nextPhone.isEmpty()) return null;
                if (nextName.isEmpty()) nextName = nextPhone;
                Contact updated = new Contact(id, nextName, nextPhone,
                        email == null ? object.optString("email") : email.trim(),
                        company == null ? object.optString("company") : company.trim(),
                        note == null ? object.optString("note") : note.trim(),
                        object.optLong("created"),
                        System.currentTimeMillis());
                JSONArray next = new JSONArray();
                for (int j = 0; j < array.length(); j++) {
                    next.put(j == i ? updated.toJson() : array.opt(j));
                }
                save(KEY_CONTACTS, next);
                return updated;
            }
            return null;
        }
    }

    public boolean removeContact(String id) {
        synchronized (LOCK) {
            JSONArray array = load(KEY_CONTACTS);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null && id.equals(object.optString("id"))) {
                    array.remove(i);
                    save(KEY_CONTACTS, array);
                    return true;
                }
            }
            return false;
        }
    }

    public double balance() {
        double total = 0;
        for (LedgerEntry entry : ledger()) {
            total += "income".equals(entry.type) ? entry.amount : -entry.amount;
        }
        return total;
    }

    public double incomeTotal() {
        double total = 0;
        for (LedgerEntry entry : ledger()) {
            if ("income".equals(entry.type)) total += entry.amount;
        }
        return total;
    }

    public double expenseTotal() {
        double total = 0;
        for (LedgerEntry entry : ledger()) {
            if (!"income".equals(entry.type)) total += entry.amount;
        }
        return total;
    }

    public static String money(double amount) {
        return String.format(Locale.US, "%.2f", amount);
    }

    private JSONArray load(String key) {
        try {
            return new JSONArray(preferences.getString(key, "[]"));
        } catch (Exception ignored) {
            return new JSONArray();
        }
    }

    private void save(String key, JSONArray array) {
        preferences.edit().putString(key, array.toString()).apply();
    }
}
