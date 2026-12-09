package com.cream.launcher;

import android.content.Context;
import android.graphics.Typeface;

import androidx.core.content.res.ResourcesCompat;

/** The single typeface family used by the whole launcher. */
public final class Fonts {
    private static Typeface regular;
    private static Typeface bold;

    private Fonts() {
    }

    public static void init(Context context) {
        if (regular != null && bold != null) return;
        Context app = context.getApplicationContext();
        regular = ResourcesCompat.getFont(app, R.font.alibaba_puhuiti_regular);
        bold = ResourcesCompat.getFont(app, R.font.alibaba_puhuiti_bold);
        if (regular == null) regular = Typeface.DEFAULT;
        if (bold == null) bold = Typeface.DEFAULT_BOLD;
    }

    public static Typeface regular() {
        return regular == null ? Typeface.DEFAULT : regular;
    }

    public static Typeface bold() {
        return bold == null ? Typeface.DEFAULT_BOLD : bold;
    }
}
