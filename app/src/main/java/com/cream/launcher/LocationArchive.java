package com.cream.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.location.Location;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Append-only location points used by the movement tools and the PLACES view. */
final class LocationArchive extends SQLiteOpenHelper {

    private static final String DB_NAME = "location_log.db";
    private static final int DB_VERSION = 1;
    private static volatile LocationArchive instance;

    static final class Point {
        long id;
        long time;
        double lat;
        double lng;
        double accuracy;
        double speed;
        double bearing;
        double altitude;
        String provider = "";
        String source = "";
    }

    private LocationArchive(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    static synchronized LocationArchive get(Context context) {
        if (instance == null) {
            instance = new LocationArchive(context);
        }
        return instance;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE points ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "time INTEGER NOT NULL,"
                + "lat REAL NOT NULL,"
                + "lng REAL NOT NULL,"
                + "accuracy REAL,"
                + "speed REAL,"
                + "bearing REAL,"
                + "altitude REAL,"
                + "provider TEXT,"
                + "source TEXT)");
        db.execSQL("CREATE INDEX idx_points_time ON points(time)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
    }

    synchronized long insert(Location location, String source) {
        if (location == null) return -1L;
        ContentValues values = new ContentValues();
        values.put("time", location.getTime() > 0L
                ? location.getTime() : System.currentTimeMillis());
        values.put("lat", location.getLatitude());
        values.put("lng", location.getLongitude());
        values.put("accuracy", location.hasAccuracy() ? location.getAccuracy() : -1f);
        values.put("speed", location.hasSpeed() ? location.getSpeed() : -1f);
        values.put("bearing", location.hasBearing() ? location.getBearing() : -1f);
        values.put("altitude", location.hasAltitude() ? location.getAltitude() : 0d);
        values.put("provider", location.getProvider() == null
                ? "" : location.getProvider());
        values.put("source", source == null ? "" : source);
        return getWritableDatabase().insert("points", null, values);
    }

    synchronized Point last() {
        try (Cursor cursor = getReadableDatabase().query("points", null,
                null, null, null, null, "time DESC", "1")) {
            return cursor.moveToFirst() ? read(cursor) : null;
        }
    }

    synchronized List<Point> recent(int limit) {
        List<Point> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("points", null,
                null, null, null, null, "time DESC",
                String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) out.add(read(cursor));
        }
        return out;
    }

    /** Points in ascending time order, keeping the newest rows in the window. */
    synchronized List<Point> path(long since, int limit) {
        List<Point> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("points", null,
                "time>=?", new String[]{String.valueOf(Math.max(0L, since))},
                null, null, "time DESC", String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) out.add(read(cursor));
        }
        Collections.reverse(out);
        return out;
    }

    synchronized int count() {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM points", null)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    synchronized int countSince(long since) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM points WHERE time>=?",
                new String[]{String.valueOf(since)})) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    private static Point read(Cursor cursor) {
        Point point = new Point();
        point.id = cursor.getLong(cursor.getColumnIndexOrThrow("id"));
        point.time = cursor.getLong(cursor.getColumnIndexOrThrow("time"));
        point.lat = cursor.getDouble(cursor.getColumnIndexOrThrow("lat"));
        point.lng = cursor.getDouble(cursor.getColumnIndexOrThrow("lng"));
        point.accuracy = cursor.getDouble(cursor.getColumnIndexOrThrow("accuracy"));
        point.speed = cursor.getDouble(cursor.getColumnIndexOrThrow("speed"));
        point.bearing = cursor.getDouble(cursor.getColumnIndexOrThrow("bearing"));
        point.altitude = cursor.getDouble(cursor.getColumnIndexOrThrow("altitude"));
        point.provider = cursor.getString(cursor.getColumnIndexOrThrow("provider"));
        point.source = cursor.getString(cursor.getColumnIndexOrThrow("source"));
        return point;
    }
}
