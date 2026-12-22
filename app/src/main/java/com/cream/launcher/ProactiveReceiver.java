package com.cream.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Power, boot and alarm broadcasts for the proactive loop. */
public final class ProactiveReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        ProactiveEngine.get(context).onSystemBroadcast(intent);
    }
}
