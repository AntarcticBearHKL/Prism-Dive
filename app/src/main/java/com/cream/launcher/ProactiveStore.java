package com.cream.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** SQLite log for proactive triggers, suggestions and scheduled reminders. */
final class ProactiveStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "proactive.db";
    private static final int DB_VERSION = 4;
    private static volatile ProactiveStore instance;

    static final class Event {
        long id;
        String kind = "";
        String fingerprint = "";
        String title = "";
        String detail = "";
        String status = "new";
        long createdAt;
    }

    static final class Suggestion {
        String id = "";
        long eventId;
        String fingerprint = "";
        String category = "";
        String title = "";
        String body = "";
        String why = "";
        String action = "none";
        String actionLabel = "";
        String actionArgs = "{}";
        String actions = "[]";
        String messages = "[]";
        int priority;
        String status = "pending";
        long createdAt;
        long updatedAt;
        long notBefore;
        long shownAt;
        long feedbackAt;
    }

    static final class Reminder {
        String id = "";
        String title = "";
        String body = "";
        long at;
        long createdAt;
        boolean fired;
    }

    static final class Stat {
        String category = "";
        int done;
        int later;
        int never;
    }

    static synchronized ProactiveStore get(Context context) {
        if (instance == null) {
            instance = new ProactiveStore(context.getApplicationContext());
        }
        return instance;
    }

    private ProactiveStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE events ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, fingerprint TEXT,"
                + "title TEXT, detail TEXT, status TEXT, created_at INTEGER)");
        db.execSQL("CREATE TABLE suggestions ("
                + "id TEXT PRIMARY KEY, event_id INTEGER, fingerprint TEXT, category TEXT,"
                + "title TEXT, body TEXT, why TEXT, action TEXT, action_label TEXT,"
                + "action_args TEXT, actions TEXT, messages TEXT, priority INTEGER, status TEXT, created_at INTEGER,"
                + "updated_at INTEGER, not_before INTEGER, shown_at INTEGER, feedback_at INTEGER)");
        db.execSQL("CREATE TABLE reminders ("
                + "id TEXT PRIMARY KEY, title TEXT, body TEXT, at INTEGER,"
                + "created_at INTEGER, fired INTEGER)");
        db.execSQL("CREATE INDEX idx_events_created ON events(created_at)");
        db.execSQL("CREATE INDEX idx_suggestions_status ON suggestions(status, created_at)");
        createHeartbeatThreads(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE suggestions ADD COLUMN actions TEXT");
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE suggestions ADD COLUMN messages TEXT");
        }
        if (oldVersion < 4) createHeartbeatThreads(db);
    }

    private void createHeartbeatThreads(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS heartbeat_threads ("
                + "id TEXT PRIMARY KEY, fingerprint TEXT, title TEXT, body TEXT, why TEXT,"
                + "messages TEXT, status TEXT, created_at INTEGER, updated_at INTEGER)");
    }

    synchronized long logEvent(String kind, String fingerprint, String title,
                               String detail, String status) {
        ContentValues values = new ContentValues();
        values.put("kind", clean(kind));
        values.put("fingerprint", clean(fingerprint));
        values.put("title", clip(title, 300));
        values.put("detail", clip(detail, 1200));
        values.put("status", clean(status));
        values.put("created_at", System.currentTimeMillis());
        return getWritableDatabase().insert("events", null, values);
    }

    synchronized void setEventStatus(long id, String status) {
        ContentValues values = new ContentValues();
        values.put("status", clean(status));
        getWritableDatabase().update("events", values, "id=?",
                new String[]{String.valueOf(id)});
    }

    synchronized void abandonStaleEvents(long before) {
        ContentValues values = new ContentValues();
        values.put("status", "interrupted");
        getWritableDatabase().update("events", values,
                "status='received' AND created_at<?",
                new String[]{String.valueOf(before)});
    }

    synchronized List<Event> events(int limit) {
        List<Event> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("events", null, null, null,
                null, null, "created_at DESC", String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                Event event = new Event();
                event.id = cursor.getLong(cursor.getColumnIndexOrThrow("id"));
                event.kind = cursor.getString(cursor.getColumnIndexOrThrow("kind"));
                event.fingerprint = cursor.getString(
                        cursor.getColumnIndexOrThrow("fingerprint"));
                event.title = cursor.getString(cursor.getColumnIndexOrThrow("title"));
                event.detail = cursor.getString(cursor.getColumnIndexOrThrow("detail"));
                event.status = cursor.getString(cursor.getColumnIndexOrThrow("status"));
                event.createdAt = cursor.getLong(
                        cursor.getColumnIndexOrThrow("created_at"));
                out.add(event);
            }
        }
        return out;
    }

    synchronized void insertSuggestion(Suggestion suggestion) {
        if (suggestion == null || suggestion.id.isEmpty()) return;
        getWritableDatabase().insertWithOnConflict("suggestions", null,
                suggestionValues(suggestion), SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized void updateSuggestion(Suggestion suggestion) {
        if (suggestion == null || suggestion.id.isEmpty()) return;
        getWritableDatabase().update("suggestions", suggestionValues(suggestion),
                "id=?", new String[]{suggestion.id});
    }

    synchronized void setSuggestionStatus(String id, String status, long notBefore) {
        ContentValues values = new ContentValues();
        values.put("status", clean(status));
        values.put("updated_at", System.currentTimeMillis());
        values.put("feedback_at", System.currentTimeMillis());
        values.put("not_before", notBefore);
        getWritableDatabase().update("suggestions", values, "id=?", new String[]{id});
    }

    synchronized void markSuggestionShown(String id) {
        ContentValues values = new ContentValues();
        values.put("shown_at", System.currentTimeMillis());
        values.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("suggestions", values, "id=?", new String[]{id});
    }

    synchronized void appendSuggestionMessage(String id, org.json.JSONObject message) {
        if (id == null || id.isEmpty() || message == null) return;
        try (Cursor cursor = getReadableDatabase().query("suggestions",
                new String[]{"messages"}, "id=?", new String[]{id},
                null, null, null, "1")) {
            if (!cursor.moveToFirst()) return;
            String raw = cursor.getString(0);
            JSONArray messages;
            try {
                messages = new JSONArray(raw == null || raw.isEmpty() ? "[]" : raw);
            } catch (Exception error) {
                messages = new JSONArray();
            }
            messages.put(message);
            ContentValues values = new ContentValues();
            values.put("messages", clip(messages.toString(), 12000));
            values.put("updated_at", System.currentTimeMillis());
            getWritableDatabase().update("suggestions", values, "id=?", new String[]{id});
        } catch (Exception ignored) {
        }
    }

    synchronized Suggestion suggestion(String id) {
        if (id == null || id.isEmpty()) return null;
        try (Cursor cursor = getReadableDatabase().query("suggestions", null,
                "id=?", new String[]{id}, null, null, null, "1")) {
            return cursor.moveToFirst() ? readSuggestion(cursor) : null;
        }
    }

    synchronized List<Suggestion> pendingSuggestions(int limit) {
        List<Suggestion> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        try (Cursor cursor = getReadableDatabase().query("suggestions", null,
                "status='pending' AND not_before<=?",
                new String[]{String.valueOf(now)}, null, null,
                "priority DESC, created_at DESC", String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) out.add(readSuggestion(cursor));
        }
        return out;
    }

    synchronized int restoreDeferredSuggestions(long now) {
        ContentValues values = new ContentValues();
        values.put("status", "pending");
        values.put("not_before", 0L);
        values.put("updated_at", now);
        return getWritableDatabase().update("suggestions", values,
                "status='deferred' AND not_before>0 AND not_before<=?",
                new String[]{String.valueOf(now)});
    }

    synchronized void archivePendingFingerprintsBefore(String prefix, long before) {
        if (prefix == null || prefix.isEmpty()) return;
        ContentValues values = new ContentValues();
        values.put("status", "superseded");
        values.put("updated_at", System.currentTimeMillis());
        values.put("feedback_at", System.currentTimeMillis());
        getWritableDatabase().update("suggestions", values,
                "status='pending' AND fingerprint LIKE ? AND created_at<?",
                new String[]{prefix + "%", String.valueOf(before)});
    }

    synchronized List<Suggestion> recentSuggestions(int limit) {
        List<Suggestion> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("suggestions", null,
                null, null, null, null, "created_at DESC",
                String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) out.add(readSuggestion(cursor));
        }
        return out;
    }

    /** Skipped heartbeat checks are conversations too; they live outside suggestions. */
    synchronized void insertHeartbeatThread(Suggestion thread) {
        if (thread == null || thread.id == null || thread.id.isEmpty()) return;
        ContentValues values = new ContentValues();
        values.put("id", thread.id);
        values.put("fingerprint", clean(thread.fingerprint));
        values.put("title", clip(thread.title, 200));
        values.put("body", clip(thread.body, 800));
        values.put("why", clip(thread.why, 400));
        values.put("messages", clip(thread.messages, 12000));
        values.put("status", clean(thread.status));
        values.put("created_at", thread.createdAt);
        values.put("updated_at", thread.updatedAt);
        getWritableDatabase().insertWithOnConflict("heartbeat_threads", null, values,
                SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized List<Suggestion> recentHeartbeatThreads(int limit) {
        List<Suggestion> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("heartbeat_threads", null,
                null, null, null, null, "created_at DESC",
                String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                Suggestion thread = new Suggestion();
                thread.id = cursor.getString(cursor.getColumnIndexOrThrow("id"));
                thread.fingerprint = cursor.getString(
                        cursor.getColumnIndexOrThrow("fingerprint"));
                thread.category = ProactiveEngine.CAT_HEARTBEAT;
                thread.title = cursor.getString(cursor.getColumnIndexOrThrow("title"));
                thread.body = cursor.getString(cursor.getColumnIndexOrThrow("body"));
                thread.why = cursor.getString(cursor.getColumnIndexOrThrow("why"));
                thread.messages = cursor.getString(
                        cursor.getColumnIndexOrThrow("messages"));
                thread.status = cursor.getString(cursor.getColumnIndexOrThrow("status"));
                thread.createdAt = cursor.getLong(
                        cursor.getColumnIndexOrThrow("created_at"));
                thread.updatedAt = cursor.getLong(
                        cursor.getColumnIndexOrThrow("updated_at"));
                thread.action = "none";
                thread.actionArgs = "{}";
                thread.actions = "[]";
                out.add(thread);
            }
        }
        return out;
    }

    synchronized Suggestion latestFingerprint(String fingerprint, long since) {
        if (fingerprint == null || fingerprint.isEmpty()) return null;
        try (Cursor cursor = getReadableDatabase().query("suggestions", null,
                "fingerprint=? AND created_at>=?",
                new String[]{fingerprint, String.valueOf(since)},
                null, null, "created_at DESC", "1")) {
            return cursor.moveToFirst() ? readSuggestion(cursor) : null;
        }
    }

    synchronized long lastCategoryAt(String category) {
        try (Cursor cursor = getReadableDatabase().query("suggestions",
                new String[]{"created_at"}, "category=?",
                new String[]{clean(category)}, null, null, "created_at DESC", "1")) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0L;
        }
    }

    synchronized int countSince(long since) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM suggestions WHERE created_at>=?",
                new String[]{String.valueOf(since)})) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    synchronized void prune() {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        db.delete("events", "created_at<?", new String[]{
                String.valueOf(now - 14L * 24 * 60 * 60 * 1000)});
        db.delete("suggestions", "created_at<?", new String[]{
                String.valueOf(now - 30L * 24 * 60 * 60 * 1000)});
        db.delete("reminders", "fired=1 AND created_at<?", new String[]{
                String.valueOf(now - 7L * 24 * 60 * 60 * 1000)});
    }

    synchronized void saveReminder(Reminder reminder) {
        if (reminder == null || reminder.id.isEmpty()) return;
        ContentValues values = new ContentValues();
        values.put("id", reminder.id);
        values.put("title", clip(reminder.title, 200));
        values.put("body", clip(reminder.body, 800));
        values.put("at", reminder.at);
        values.put("created_at", reminder.createdAt);
        values.put("fired", reminder.fired ? 1 : 0);
        getWritableDatabase().insertWithOnConflict("reminders", null, values,
                SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized List<Reminder> remindersDue(long now) {
        List<Reminder> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("reminders", null,
                "fired=0 AND at<=?", new String[]{String.valueOf(now)},
                null, null, "at ASC")) {
            while (cursor.moveToNext()) out.add(readReminder(cursor));
        }
        return out;
    }

    synchronized List<Reminder> futureReminders(long now) {
        List<Reminder> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("reminders", null,
                "fired=0 AND at>?", new String[]{String.valueOf(now)},
                null, null, "at ASC")) {
            while (cursor.moveToNext()) out.add(readReminder(cursor));
        }
        return out;
    }

    synchronized Reminder reminder(String id) {
        if (id == null || id.isEmpty()) return null;
        try (Cursor cursor = getReadableDatabase().query("reminders", null,
                "id=?", new String[]{id}, null, null, null, "1")) {
            return cursor.moveToFirst() ? readReminder(cursor) : null;
        }
    }

    synchronized boolean cancelReminder(String id) {
        if (id == null || id.isEmpty()) return false;
        return getWritableDatabase().delete("reminders", "id=?", new String[]{id}) > 0;
    }

    synchronized void markReminderFired(String id) {
        ContentValues values = new ContentValues();
        values.put("fired", 1);
        getWritableDatabase().update("reminders", values, "id=?", new String[]{id});
    }

    synchronized List<Stat> stats(long since) {
        List<Stat> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT category, status, COUNT(*) FROM suggestions"
                        + " WHERE created_at>=? GROUP BY category, status",
                new String[]{String.valueOf(since)})) {
            while (cursor.moveToNext()) {
                String category = cursor.getString(0);
                String status = cursor.getString(1);
                int count = cursor.getInt(2);
                Stat stat = null;
                for (Stat candidate : out) {
                    if (candidate.category.equals(category)) {
                        stat = candidate;
                        break;
                    }
                }
                if (stat == null) {
                    stat = new Stat();
                    stat.category = category;
                    out.add(stat);
                }
                if ("done".equals(status)) stat.done += count;
                else if ("later".equals(status)) stat.later += count;
                else if ("never".equals(status)) stat.never += count;
            }
        }
        return out;
    }

    private ContentValues suggestionValues(Suggestion suggestion) {
        ContentValues values = new ContentValues();
        values.put("id", suggestion.id);
        values.put("event_id", suggestion.eventId);
        values.put("fingerprint", clean(suggestion.fingerprint));
        values.put("category", clean(suggestion.category));
        values.put("title", clip(suggestion.title, 200));
        values.put("body", clip(suggestion.body, 1200));
        values.put("why", clip(suggestion.why, 500));
        values.put("action", clean(suggestion.action));
        values.put("action_label", clip(suggestion.actionLabel, 60));
        values.put("action_args", clip(suggestion.actionArgs, 2000));
        values.put("actions", clip(suggestion.actions, 4000));
        values.put("messages", clip(suggestion.messages, 12000));
        values.put("priority", suggestion.priority);
        values.put("status", clean(suggestion.status));
        values.put("created_at", suggestion.createdAt);
        values.put("updated_at", suggestion.updatedAt);
        values.put("not_before", suggestion.notBefore);
        values.put("shown_at", suggestion.shownAt);
        values.put("feedback_at", suggestion.feedbackAt);
        return values;
    }

    private Suggestion readSuggestion(Cursor cursor) {
        Suggestion suggestion = new Suggestion();
        suggestion.id = cursor.getString(cursor.getColumnIndexOrThrow("id"));
        suggestion.eventId = cursor.getLong(cursor.getColumnIndexOrThrow("event_id"));
        suggestion.fingerprint = cursor.getString(
                cursor.getColumnIndexOrThrow("fingerprint"));
        suggestion.category = cursor.getString(cursor.getColumnIndexOrThrow("category"));
        suggestion.title = cursor.getString(cursor.getColumnIndexOrThrow("title"));
        suggestion.body = cursor.getString(cursor.getColumnIndexOrThrow("body"));
        suggestion.why = cursor.getString(cursor.getColumnIndexOrThrow("why"));
        suggestion.action = cursor.getString(cursor.getColumnIndexOrThrow("action"));
        suggestion.actionLabel = cursor.getString(
                cursor.getColumnIndexOrThrow("action_label"));
        suggestion.actionArgs = cursor.getString(
                cursor.getColumnIndexOrThrow("action_args"));
        int actionsIndex = cursor.getColumnIndex("actions");
        suggestion.actions = actionsIndex < 0 ? "[]"
                : cursor.getString(actionsIndex);
        if (suggestion.actions == null || suggestion.actions.isEmpty()) {
            suggestion.actions = "[]";
        }
        int messagesIndex = cursor.getColumnIndex("messages");
        suggestion.messages = messagesIndex < 0 ? "[]"
                : cursor.getString(messagesIndex);
        if (suggestion.messages == null || suggestion.messages.isEmpty()) {
            suggestion.messages = "[]";
        }
        suggestion.priority = cursor.getInt(cursor.getColumnIndexOrThrow("priority"));
        suggestion.status = cursor.getString(cursor.getColumnIndexOrThrow("status"));
        suggestion.createdAt = cursor.getLong(
                cursor.getColumnIndexOrThrow("created_at"));
        suggestion.updatedAt = cursor.getLong(
                cursor.getColumnIndexOrThrow("updated_at"));
        suggestion.notBefore = cursor.getLong(
                cursor.getColumnIndexOrThrow("not_before"));
        suggestion.shownAt = cursor.getLong(cursor.getColumnIndexOrThrow("shown_at"));
        suggestion.feedbackAt = cursor.getLong(
                cursor.getColumnIndexOrThrow("feedback_at"));
        return suggestion;
    }

    private Reminder readReminder(Cursor cursor) {
        Reminder reminder = new Reminder();
        reminder.id = cursor.getString(cursor.getColumnIndexOrThrow("id"));
        reminder.title = cursor.getString(cursor.getColumnIndexOrThrow("title"));
        reminder.body = cursor.getString(cursor.getColumnIndexOrThrow("body"));
        reminder.at = cursor.getLong(cursor.getColumnIndexOrThrow("at"));
        reminder.createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"));
        reminder.fired = cursor.getInt(cursor.getColumnIndexOrThrow("fired")) != 0;
        return reminder;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String clip(String value, int length) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= length ? clean : clean.substring(0, length);
    }
}
