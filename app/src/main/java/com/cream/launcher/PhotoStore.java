package com.cream.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** SQLite index of every photo in MediaStore, plus the AI analysis text. */
final class PhotoStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "photos.db";
    private static final int DB_VERSION = 1;
    private static volatile PhotoStore instance;

    static final class Photo {
        long mediaId;
        String uri = "";
        String name = "";
        String bucket = "";
        String relativePath = "";
        String mime = "";
        long size;
        int width;
        int height;
        long dateTaken;
        long dateAdded;
        long dateModified;
        String dateSource = "added";
        double latitude;
        double longitude;
        String analysis = "";
        String analysisJson = "{}";
        String tags = "";
        String analysisModel = "";
        long analysisAt;
        String analysisState = "new";
        String analysisError = "";
        long firstSeen;
        long lastSeen;
        boolean missing;
    }

    static final class Stats {
        int total;
        int analyzed;
        int pending;
        int skipped;
        int missing;
        long earliest;
        long latest;
        final List<String> buckets = new ArrayList<>();
    }

    static synchronized PhotoStore get(Context context) {
        if (instance == null) {
            instance = new PhotoStore(context.getApplicationContext());
        }
        return instance;
    }

    private PhotoStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE photos ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "media_id INTEGER UNIQUE NOT NULL,"
                + "uri TEXT, name TEXT, bucket TEXT, relative_path TEXT, mime TEXT,"
                + "size INTEGER, width INTEGER, height INTEGER,"
                + "date_taken INTEGER, date_added INTEGER, date_modified INTEGER,"
                + "date_source TEXT, latitude REAL, longitude REAL,"
                + "analysis TEXT, analysis_json TEXT, tags TEXT,"
                + "analysis_model TEXT, analysis_at INTEGER,"
                + "analysis_state TEXT, analysis_error TEXT,"
                + "first_seen INTEGER, last_seen INTEGER, missing INTEGER)");
        db.execSQL("CREATE INDEX idx_photos_date ON photos(date_taken)");
        db.execSQL("CREATE INDEX idx_photos_state ON photos(analysis_state)");
        db.execSQL("CREATE INDEX idx_photos_bucket ON photos(bucket)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
    }

    /**
     * Stores one MediaStore row. Returns true only when this media id was not
     * in the database before; analysis fields are never overwritten here.
     */
    synchronized boolean upsert(Photo photo, String initialState) {
        if (photo == null || photo.mediaId <= 0) return false;
        long now = System.currentTimeMillis();
        ContentValues values = metadataValues(photo);
        values.put("first_seen", now);
        values.put("last_seen", now);
        values.put("analysis_state", clean(initialState, "new"));
        values.put("analysis_error", "");
        values.put("missing", 0);
        long row = getWritableDatabase().insertWithOnConflict(
                "photos", null, values, SQLiteDatabase.CONFLICT_IGNORE);
        if (row != -1) return true;

        ContentValues update = metadataValues(photo);
        update.put("last_seen", now);
        update.put("missing", 0);
        getWritableDatabase().update("photos", update, "media_id=?",
                new String[]{String.valueOf(photo.mediaId)});
        return false;
    }

    private static ContentValues metadataValues(Photo photo) {
        ContentValues values = new ContentValues();
        values.put("media_id", photo.mediaId);
        values.put("uri", safe(photo.uri, ""));
        values.put("name", safe(photo.name, ""));
        values.put("bucket", safe(photo.bucket, ""));
        values.put("relative_path", safe(photo.relativePath, ""));
        values.put("mime", safe(photo.mime, ""));
        values.put("size", photo.size);
        values.put("width", photo.width);
        values.put("height", photo.height);
        values.put("date_taken", photo.dateTaken);
        values.put("date_added", photo.dateAdded);
        values.put("date_modified", photo.dateModified);
        values.put("date_source", safe(photo.dateSource, "added"));
        values.put("latitude", photo.latitude);
        values.put("longitude", photo.longitude);
        return values;
    }

    synchronized Set<Long> mediaIds() {
        Set<Long> ids = new HashSet<>();
        try (Cursor cursor = getReadableDatabase().query("photos",
                new String[]{"media_id"}, null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(cursor.getColumnIndexOrThrow("media_id")));
            }
        }
        return ids;
    }

    /** Marks rows that disappeared from MediaStore. Returns how many changed. */
    synchronized int markMissing(Set<Long> seen) {
        int count = 0;
        try (Cursor cursor = getReadableDatabase().query("photos",
                new String[]{"media_id"}, "missing=0", null, null, null, null)) {
            while (cursor.moveToNext()) {
                long mediaId = cursor.getLong(cursor.getColumnIndexOrThrow("media_id"));
                if (seen.contains(mediaId)) continue;
                ContentValues values = new ContentValues();
                values.put("missing", 1);
                count += getWritableDatabase().update("photos", values,
                        "media_id=?", new String[]{String.valueOf(mediaId)});
            }
        }
        return count;
    }

    synchronized int count() {
        return count("missing=0", null);
    }

    synchronized int countState(String state) {
        return count("missing=0 AND analysis_state=?", new String[]{state});
    }

    private int count(String selection, String[] args) {
        try (Cursor cursor = getWritableDatabase().rawQuery(
                "SELECT COUNT(*) FROM photos WHERE " + selection, args)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    synchronized List<Photo> list(String query, String bucket,
                                  long from, long to, int limit, int offset) {
        List<String> where = new ArrayList<>();
        List<String> args = new ArrayList<>();
        where.add("missing=0");
        if (from > 0) {
            where.add("date_taken>=?");
            args.add(String.valueOf(from));
        }
        if (to > 0) {
            where.add("date_taken<=?");
            args.add(String.valueOf(to));
        }
        if (bucket != null && !bucket.trim().isEmpty()) {
            where.add("bucket LIKE ?");
            args.add("%" + bucket.trim() + "%");
        }
        if (query != null && !query.trim().isEmpty()) {
            where.add("(name LIKE ? OR bucket LIKE ? OR analysis LIKE ?"
                    + " OR tags LIKE ? OR analysis_json LIKE ?)");
            String like = "%" + query.trim() + "%";
            for (int i = 0; i < 5; i++) args.add(like);
        }
        String sql = "SELECT * FROM photos WHERE " + String.join(" AND ", where)
                + " ORDER BY date_taken DESC, media_id DESC LIMIT ? OFFSET ?";
        args.add(String.valueOf(Math.max(1, Math.min(5000, limit))));
        args.add(String.valueOf(Math.max(0, offset)));
        List<Photo> photos = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                sql, args.toArray(new String[0]))) {
            while (cursor.moveToNext()) photos.add(read(cursor));
        }
        return photos;
    }

    synchronized List<Photo> pending(boolean includeSkipped, boolean retryErrors,
                                     int limit) {
        String state = includeSkipped
                ? "analysis_state IN ('new','skipped','error')"
                : retryErrors
                ? "analysis_state IN ('new','error')"
                : "analysis_state='new'";
        List<Photo> photos = new ArrayList<>();
        String sql = "SELECT * FROM photos WHERE missing=0 AND " + state
                + " ORDER BY date_taken DESC, media_id DESC LIMIT ?";
        try (Cursor cursor = getReadableDatabase().rawQuery(
                sql, new String[]{String.valueOf(Math.max(1, Math.min(200, limit)))})) {
            while (cursor.moveToNext()) photos.add(read(cursor));
        }
        return photos;
    }

    synchronized Photo find(long mediaId) {
        try (Cursor cursor = getReadableDatabase().query("photos", null,
                "media_id=?", new String[]{String.valueOf(mediaId)},
                null, null, null, "1")) {
            return cursor.moveToFirst() ? read(cursor) : null;
        }
    }

    synchronized Photo findByName(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        try (Cursor cursor = getReadableDatabase().query("photos", null,
                "name=? AND missing=0", new String[]{name.trim()},
                null, null, "date_taken DESC", "1")) {
            return cursor.moveToFirst() ? read(cursor) : null;
        }
    }

    synchronized void setState(long mediaId, String state, String error) {
        ContentValues values = new ContentValues();
        values.put("analysis_state", clean(state, "new"));
        values.put("analysis_error", clip(error, 600));
        values.put("analysis_at", System.currentTimeMillis());
        getWritableDatabase().update("photos", values, "media_id=?",
                new String[]{String.valueOf(mediaId)});
    }

    synchronized void saveAnalysis(long mediaId, String summary, String json,
                                   String tags, String model) {
        ContentValues values = new ContentValues();
        values.put("analysis", clip(summary, 2000));
        values.put("analysis_json", clip(json, 20000));
        values.put("tags", clip(tags, 2000));
        values.put("analysis_model", clean(model, ""));
        values.put("analysis_at", System.currentTimeMillis());
        values.put("analysis_state", "done");
        values.put("analysis_error", "");
        getWritableDatabase().update("photos", values, "media_id=?",
                new String[]{String.valueOf(mediaId)});
    }

    synchronized void resetAnalyzing() {
        ContentValues values = new ContentValues();
        values.put("analysis_state", "new");
        getWritableDatabase().update("photos", values,
                "analysis_state IN ('queued','analyzing')", null);
    }

    synchronized Stats stats() {
        Stats stats = new Stats();
        try (Cursor cursor = getWritableDatabase().rawQuery(
                "SELECT SUM(CASE WHEN missing=0 THEN 1 ELSE 0 END) total,"
                        + " SUM(CASE WHEN analysis_state='done' AND missing=0 THEN 1 ELSE 0 END) analyzed,"
                        + " SUM(CASE WHEN analysis_state IN ('new','queued','analyzing')"
                        + " AND missing=0 THEN 1 ELSE 0 END) pending,"
                        + " SUM(CASE WHEN analysis_state='skipped' AND missing=0 THEN 1 ELSE 0 END) skipped,"
                        + " SUM(CASE WHEN missing=1 THEN 1 ELSE 0 END) missing,"
                        + " MIN(CASE WHEN missing=0 THEN date_taken END) earliest,"
                        + " MAX(CASE WHEN missing=0 THEN date_taken END) latest"
                        + " FROM photos", null)) {
            if (cursor.moveToFirst()) {
                stats.total = cursor.getInt(0);
                stats.analyzed = cursor.getInt(1);
                stats.pending = cursor.getInt(2);
                stats.skipped = cursor.getInt(3);
                stats.missing = cursor.getInt(4);
                stats.earliest = cursor.isNull(5) ? 0 : cursor.getLong(5);
                stats.latest = cursor.isNull(6) ? 0 : cursor.getLong(6);
            }
        }
        try (Cursor cursor = getWritableDatabase().rawQuery(
                "SELECT bucket, COUNT(*) c FROM photos WHERE missing=0"
                        + " GROUP BY bucket ORDER BY c DESC LIMIT 12", null)) {
            while (cursor.moveToNext()) {
                String bucket = cursor.getString(0);
                if (bucket == null || bucket.isEmpty()) bucket = "未命名";
                stats.buckets.add(bucket + " · " + cursor.getInt(1));
            }
        }
        return stats;
    }

    private static Photo read(Cursor cursor) {
        Photo photo = new Photo();
        photo.mediaId = cursor.getLong(cursor.getColumnIndexOrThrow("media_id"));
        photo.uri = value(cursor, "uri");
        photo.name = value(cursor, "name");
        photo.bucket = value(cursor, "bucket");
        photo.relativePath = value(cursor, "relative_path");
        photo.mime = value(cursor, "mime");
        photo.size = cursor.getLong(cursor.getColumnIndexOrThrow("size"));
        photo.width = cursor.getInt(cursor.getColumnIndexOrThrow("width"));
        photo.height = cursor.getInt(cursor.getColumnIndexOrThrow("height"));
        photo.dateTaken = cursor.getLong(cursor.getColumnIndexOrThrow("date_taken"));
        photo.dateAdded = cursor.getLong(cursor.getColumnIndexOrThrow("date_added"));
        photo.dateModified = cursor.getLong(cursor.getColumnIndexOrThrow("date_modified"));
        photo.dateSource = value(cursor, "date_source");
        photo.latitude = cursor.getDouble(cursor.getColumnIndexOrThrow("latitude"));
        photo.longitude = cursor.getDouble(cursor.getColumnIndexOrThrow("longitude"));
        photo.analysis = value(cursor, "analysis");
        photo.analysisJson = value(cursor, "analysis_json");
        photo.tags = value(cursor, "tags");
        photo.analysisModel = value(cursor, "analysis_model");
        photo.analysisAt = cursor.getLong(cursor.getColumnIndexOrThrow("analysis_at"));
        photo.analysisState = value(cursor, "analysis_state");
        photo.analysisError = value(cursor, "analysis_error");
        photo.firstSeen = cursor.getLong(cursor.getColumnIndexOrThrow("first_seen"));
        photo.lastSeen = cursor.getLong(cursor.getColumnIndexOrThrow("last_seen"));
        photo.missing = cursor.getInt(cursor.getColumnIndexOrThrow("missing")) != 0;
        return photo;
    }

    private static String value(Cursor cursor, String column) {
        int index = cursor.getColumnIndexOrThrow(column);
        return cursor.isNull(index) ? "" : cursor.getString(index);
    }

    private static String safe(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static String clean(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }
}
