package com.cream.launcher;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.util.Log;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Indexes every image MediaStore knows about. The first full scan becomes the
 * baseline; new media ids after that are the photos that need AI analysis.
 */
final class PhotoLibrary {

    private static final String TAG = "CreamPhotos";
    private static final int INITIAL_ANALYZE = 10;
    private static final long SCAN_DEBOUNCE_MS = 1_200L;

    static final class SyncResult {
        boolean permission;
        boolean partial;
        int total;
        int added;
        int existing;
        int missing;
        String error = "";
    }

    private static volatile PhotoLibrary instance;

    private final Context context;
    private final ContentResolver resolver;
    private final PhotoStore store;
    private final HandlerThread thread;
    private final Handler handler;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Object syncLock = new Object();
    private volatile boolean registered;

    private final Runnable scanRunnable = () -> syncAsync(true);

    private final ContentObserver observer = new ContentObserver(
            new Handler(android.os.Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange) {
            handler.removeCallbacks(scanRunnable);
            handler.postDelayed(scanRunnable, SCAN_DEBOUNCE_MS);
        }

        @Override
        public void onChange(boolean selfChange, Uri uri) {
            onChange(selfChange);
        }
    };

    static synchronized PhotoLibrary get(Context context) {
        if (instance == null) {
            instance = new PhotoLibrary(context.getApplicationContext());
        }
        return instance;
    }

    private PhotoLibrary(Context context) {
        this.context = context;
        this.resolver = context.getContentResolver();
        this.store = PhotoStore.get(context);
        thread = new HandlerThread("cream-photos");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /** Idempotent: registers the MediaStore observer once permission is there. */
    synchronized boolean start() {
        if (registered) return true;
        if (!hasAnyPermission(context)) return false;
        try {
            resolver.registerContentObserver(collection(), true, observer);
            registered = true;
            handler.postDelayed(scanRunnable, 900L);
            Log.i(TAG, "MediaStore observer registered");
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Unable to observe photos", error);
            return false;
        }
    }

    void syncAsync(boolean analyze) {
        worker.execute(() -> syncNow(analyze));
    }

    SyncResult syncNow(boolean analyze) {
        synchronized (syncLock) {
            SyncResult result = new SyncResult();
            if (!hasAnyPermission(context)) {
                result.permission = false;
                result.error = "没有照片读取权限";
                return result;
            }
            result.permission = true;
            result.partial = isPartial(context);
            boolean firstRun = store.count() == 0;
            boolean complete = false;
            int added = 0;
            int existing = 0;
            int newCount = 0;
            Set<Long> seen = new HashSet<>();
            Cursor cursor = null;
            try {
                cursor = resolver.query(collection(), projection(), "is_pending=0",
                        null, MediaStore.Images.Media.DATE_TAKEN + " DESC, "
                                + MediaStore.Images.Media.DATE_ADDED + " DESC, "
                                + MediaStore.Images.Media._ID + " DESC");
                if (cursor == null) {
                    result.error = "MediaStore 查询返回空";
                    return result;
                }
                while (cursor.moveToNext()) {
                    PhotoStore.Photo photo = read(cursor);
                    if (photo == null || photo.mediaId <= 0) continue;
                    String state = firstRun && newCount >= INITIAL_ANALYZE
                            ? "skipped" : "new";
                    boolean isNew = store.upsert(photo, state);
                    if (isNew) {
                        added++;
                        newCount++;
                    } else {
                        existing++;
                    }
                    seen.add(photo.mediaId);
                }
                complete = true;
            } catch (SecurityException error) {
                result.error = "没有照片读取权限";
                Log.w(TAG, "Photo query denied", error);
            } catch (Throwable error) {
                result.error = error.getClass().getSimpleName();
                Log.w(TAG, "Photo query failed", error);
            } finally {
                if (cursor != null) cursor.close();
            }

            int missing = 0;
            if (complete && !result.partial) {
                missing = store.markMissing(seen);
            }
            result.total = store.count();
            result.added = added;
            result.existing = existing;
            result.missing = missing;
            Log.i(TAG, "sync total=" + result.total + " added=" + added
                    + " existing=" + existing + " missing=" + missing
                    + " partial=" + result.partial + " first=" + firstRun
                    + (result.error.isEmpty() ? "" : " error=" + result.error));

            if (analyze && result.error.isEmpty()) {
                PhotoAnalyzer.get(context).analyzePending();
            }
            return result;
        }
    }

    private PhotoStore.Photo read(Cursor cursor) {
        long mediaId = cursor.getLong(cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media._ID));
        PhotoStore.Photo photo = new PhotoStore.Photo();
        photo.mediaId = mediaId;
        photo.uri = ContentUris.withAppendedId(collection(), mediaId).toString();
        photo.name = text(cursor, MediaStore.Images.Media.DISPLAY_NAME);
        if (photo.name.isEmpty()) photo.name = "IMG_" + mediaId;
        photo.bucket = text(cursor, MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
        photo.relativePath = text(cursor, MediaStore.Images.Media.RELATIVE_PATH);
        if (photo.bucket.isEmpty()) {
            String path = photo.relativePath;
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            int slash = path.lastIndexOf('/');
            photo.bucket = slash >= 0 ? path.substring(slash + 1) : path;
        }
        if (photo.bucket.isEmpty()) photo.bucket = "Pictures";
        photo.mime = text(cursor, MediaStore.Images.Media.MIME_TYPE);
        photo.size = cursor.getLong(cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.SIZE));
        photo.width = cursor.getInt(cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.WIDTH));
        photo.height = cursor.getInt(cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.HEIGHT));

        long taken = number(cursor, MediaStore.Images.Media.DATE_TAKEN);
        long added = number(cursor, MediaStore.Images.Media.DATE_ADDED);
        long modified = number(cursor, MediaStore.Images.Media.DATE_MODIFIED);
        photo.dateAdded = added > 0 ? added * 1000L : 0L;
        photo.dateModified = modified > 0 ? modified * 1000L : 0L;
        if (taken > 0) {
            photo.dateTaken = taken;
            photo.dateSource = "taken";
        } else if (photo.dateAdded > 0) {
            photo.dateTaken = photo.dateAdded;
            photo.dateSource = "added";
        } else if (photo.dateModified > 0) {
            photo.dateTaken = photo.dateModified;
            photo.dateSource = "modified";
        } else {
            photo.dateTaken = System.currentTimeMillis();
            photo.dateSource = "seen";
        }

        int latIndex = cursor.getColumnIndex(MediaStore.Images.Media.LATITUDE);
        int lonIndex = cursor.getColumnIndex(MediaStore.Images.Media.LONGITUDE);
        if (latIndex >= 0 && !cursor.isNull(latIndex)) {
            photo.latitude = cursor.getDouble(latIndex);
        }
        if (lonIndex >= 0 && !cursor.isNull(lonIndex)) {
            photo.longitude = cursor.getDouble(lonIndex);
        }
        return photo;
    }

    private Uri collection() {
        return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
    }

    private static String[] projection() {
        return new String[]{
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.LATITUDE,
                MediaStore.Images.Media.LONGITUDE
        };
    }

    private static String text(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        if (index < 0 || cursor.isNull(index)) return "";
        String value = cursor.getString(index);
        return value == null ? "" : value.trim();
    }

    private static long number(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? 0L : cursor.getLong(index);
    }

    static boolean hasFullPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasSelectedPermission(Context context) {
        return context.checkSelfPermission(
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasAnyPermission(Context context) {
        return hasFullPermission(context) || hasSelectedPermission(context);
    }

    static boolean isPartial(Context context) {
        return !hasFullPermission(context) && hasSelectedPermission(context);
    }
}
