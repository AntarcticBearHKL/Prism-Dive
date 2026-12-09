package com.cream.launcher;

import android.app.Application;

public final class CreamApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Fonts.init(this);
        SystemScreenshotWatcher.start(this);
    }
}
