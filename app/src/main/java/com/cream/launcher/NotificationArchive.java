package com.cream.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Append-only archive of every notification Cream has seen. */
final class NotificationArchive extends SQLiteOpenHelper {

    private static final String DB_NAME = "notification_log.db";
    private static final int DB_VERSION = 2;
    private static volatile NotificationArchive instance;

    /**
     * Latest notification that was acknowledged ("知道了") for one notification
     * group (same app + title). Notifications newer than this marker form the
     * next stack shown on the home timeline.
     */
    static final class ReadMarker {
        String groupKey = "";
        String packageName = "";
        String title = "";
        String readId = "";
        long readPostTime;
        long readAt;
    }

    static final class Row {
        long id;
        String key = "";
        String packageName = "";
        String app = "";
        String title = "";
        String body = "";
        String category = "";
        long postTime;
        long capturedAt;
        int number;
    }

    private NotificationArchive(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    static synchronized NotificationArchive get(Context context) {
        if (instance == null) {
            instance = new NotificationArchive(context);
        }
        return instance;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE notifications ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "key TEXT,"
                + "package TEXT,"
                + "app TEXT,"
                + "title TEXT,"
                + "body TEXT,"
                + "category TEXT,"
                + "number INTEGER,"
                + "post_time INTEGER,"
                + "captured_at INTEGER)");
        db.execSQL("CREATE INDEX idx_notifications_time ON notifications(post_time)");
        db.execSQL("CREATE INDEX idx_notifications_package ON notifications(package)");
        db.execSQL("CREATE UNIQUE INDEX idx_notifications_unique"
                + " ON notifications(key, post_time, title, body)");
        createReadTable(db);
    }

    private static void createReadTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS notification_reads ("
                + "group_key TEXT PRIMARY KEY,"
                + "package TEXT,"
                + "title TEXT,"
                + "read_id TEXT,"
                + "read_post_time INTEGER,"
                + "read_at INTEGER)");
    }

    /** Same grouping key the home timeline uses: package (or app) + title. */
    static String groupKey(String packageName, String appLabel, String rawTitle) {
        String pkg = packageName == null ? "" : packageName.trim();
        String app = appLabel == null ? "" : appLabel.trim();
        String title = rawTitle == null ? "" : rawTitle.trim();
        if (title.isEmpty()) title = app;
        String software = pkg.isEmpty() ? app : pkg;
        return software.length() + ":" + software + "\u0000" + title;
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) createReadTable(db);
    }

    synchronized Map<String, ReadMarker> readMarkers() {
        Map<String, ReadMarker> out = new HashMap<>();
        try (Cursor cursor = getReadableDatabase().query("notification_reads", null,
                null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                ReadMarker marker = readMarkerRow(cursor);
                if (marker != null && !marker.groupKey.isEmpty()) {
                    out.put(marker.groupKey, marker);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    synchronized void markRead(ReadMarker marker) {
        if (marker == null || marker.groupKey == null || marker.groupKey.isEmpty()) return;
        try {
            ContentValues values = new ContentValues();
            values.put("group_key", marker.groupKey);
            values.put("package", marker.packageName == null ? "" : marker.packageName);
            values.put("title", marker.title == null ? "" : marker.title);
            values.put("read_id", marker.readId == null ? "" : marker.readId);
            values.put("read_post_time", marker.readPostTime);
            values.put("read_at", marker.readAt);
            getWritableDatabase().insertWithOnConflict("notification_reads", null, values,
                    SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    private static ReadMarker readMarkerRow(Cursor cursor) {
        ReadMarker marker = new ReadMarker();
        marker.groupKey = cursor.getString(cursor.getColumnIndexOrThrow("group_key"));
        marker.packageName = cursor.getString(cursor.getColumnIndexOrThrow("package"));
        marker.title = cursor.getString(cursor.getColumnIndexOrThrow("title"));
        marker.readId = cursor.getString(cursor.getColumnIndexOrThrow("read_id"));
        marker.readPostTime = cursor.getLong(cursor.getColumnIndexOrThrow("read_post_time"));
        marker.readAt = cursor.getLong(cursor.getColumnIndexOrThrow("read_at"));
        return marker;
    }

    synchronized void record(NotificationCenter.Item item) {
        if (item == null) return;
        try {
            ContentValues values = new ContentValues();
            values.put("key", item.key == null ? "" : item.key);
            values.put("package", item.packageName == null ? "" : item.packageName);
            values.put("app", item.appLabel == null ? "" : item.appLabel);
            values.put("title", item.title == null ? "" : item.title);
            values.put("body", item.body == null ? "" : item.body);
            values.put("category", item.category == null ? "" : item.category);
            values.put("number", item.number);
            values.put("post_time", item.postTime);
            values.put("captured_at", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("notifications", null, values,
                    SQLiteDatabase.CONFLICT_IGNORE);
        } catch (Exception ignored) {
        }
    }

    synchronized List<Row> query(String text, String packageName,
                                 long from, long to, int limit) {
        List<Row> out = new ArrayList<>();
        StringBuilder where = new StringBuilder("post_time>=? AND post_time<=?");
        List<String> args = new ArrayList<>();
        args.add(String.valueOf(Math.max(0L, from)));
        args.add(String.valueOf(to));
        if (packageName != null && !packageName.trim().isEmpty()) {
            where.append(" AND package=?");
            args.add(packageName.trim());
        }
        if (text != null && !text.trim().isEmpty()) {
            where.append(" AND (app LIKE ? OR package LIKE ? OR title LIKE ? OR body LIKE ?)");
            String like = "%" + text.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        try (Cursor cursor = getReadableDatabase().query("notifications", null,
                where.toString(), args.toArray(new String[0]),
                null, null, "post_time DESC, id DESC",
                String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) out.add(read(cursor));
        }
        return out;
    }

    synchronized int count() {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM notifications", null)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    private static Row read(Cursor cursor) {
        Row row = new Row();
        row.id = cursor.getLong(cursor.getColumnIndexOrThrow("id"));
        row.key = cursor.getString(cursor.getColumnIndexOrThrow("key"));
        row.packageName = cursor.getString(cursor.getColumnIndexOrThrow("package"));
        row.app = cursor.getString(cursor.getColumnIndexOrThrow("app"));
        row.title = cursor.getString(cursor.getColumnIndexOrThrow("title"));
        row.body = cursor.getString(cursor.getColumnIndexOrThrow("body"));
        row.category = cursor.getString(cursor.getColumnIndexOrThrow("category"));
        row.number = cursor.getInt(cursor.getColumnIndexOrThrow("number"));
        row.postTime = cursor.getLong(cursor.getColumnIndexOrThrow("post_time"));
        row.capturedAt = cursor.getLong(cursor.getColumnIndexOrThrow("captured_at"));
        return row;
    }
}
