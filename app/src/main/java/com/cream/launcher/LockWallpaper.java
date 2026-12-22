package com.cream.launcher;

import android.app.WallpaperManager;
import android.content.Context;
import android.util.Log;

import java.io.IOException;

/**
 * Removes the separate lock-screen wallpaper so the lock screen falls back to
 * the system wallpaper with no quote text or extra artwork left behind.
 */
final class LockWallpaper {
    private static final String TAG = "CreamLockWallpaper";

    private LockWallpaper() {
    }

    static boolean apply(Context context) {
        WallpaperManager manager = WallpaperManager.getInstance(context);
        try {
            if (!manager.isWallpaperSupported() || !manager.isSetWallpaperAllowed()) {
                Log.w(TAG, "Wallpaper changes are not allowed");
                return false;
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to query wallpaper support", error);
            return false;
        }

        try {
            manager.clear(WallpaperManager.FLAG_LOCK);
            Log.i(TAG, "Lock wallpaper cleared");
            return true;
        } catch (IOException | SecurityException error) {
            Log.e(TAG, "Unable to clear lock wallpaper", error);
            return false;
        }
    }
}
