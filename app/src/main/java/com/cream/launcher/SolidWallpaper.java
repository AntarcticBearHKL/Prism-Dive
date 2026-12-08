package com.cream.launcher;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.IOException;

/** Applies the same solid cream colour as the home background to the wallpaper. */
final class SolidWallpaper {
    private static final String TAG = "CreamWallpaper";

    private SolidWallpaper() {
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

        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int width = Math.max(1, metrics.widthPixels);
        int height = Math.max(1, metrics.heightPixels);

        try {
            manager.suggestDesiredDimensions(width, height);
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to suggest wallpaper dimensions", error);
        }

        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(context.getColor(R.color.cream));

        boolean applied = false;
        try {
            manager.setBitmap(bitmap, null, true,
                    WallpaperManager.FLAG_SYSTEM | WallpaperManager.FLAG_LOCK);
            applied = true;
        } catch (IOException | SecurityException error) {
            Log.w(TAG, "Combined solid wallpaper failed, trying system only", error);
            try {
                manager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM);
                applied = true;
            } catch (IOException | SecurityException fallbackError) {
                Log.e(TAG, "Unable to set solid wallpaper", fallbackError);
            }
        } finally {
            bitmap.recycle();
        }

        Log.i(TAG, "Solid wallpaper applied = " + applied);
        return applied;
    }
}
