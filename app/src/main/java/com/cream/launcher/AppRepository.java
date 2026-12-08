package com.cream.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.icu.text.Transliterator;
import android.util.Log;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Reads every app that has a launcher entry. */
public final class AppRepository {
    private static final String TAG = "CreamApps";

    private static final ThreadLocal<Transliterator> PINYIN = new ThreadLocal<Transliterator>() {
        @Override
        protected Transliterator initialValue() {
            try {
                return Transliterator.getInstance("Han-Latin; Latin-ASCII");
            } catch (RuntimeException e) {
                Log.w(TAG, "Pinyin transliterator unavailable", e);
                return null;
            }
        }
    };

    private AppRepository() {
    }

    public static List<AppEntry> load(Context context) {
        Context app = context.getApplicationContext();
        PackageManager pm = app.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> resolved = pm.queryIntentActivities(launcher, 0);
        Map<String, AppEntry> unique = new LinkedHashMap<>();
        String self = app.getPackageName();

        for (ResolveInfo info : resolved) {
            ActivityInfo activity = info.activityInfo;
            if (activity == null
                    || activity.packageName == null
                    || activity.name == null
                    || self.equals(activity.packageName)) {
                continue;
            }

            ComponentName component = new ComponentName(activity.packageName, activity.name);
            String key = component.flattenToString();
            if (unique.containsKey(key)) continue;

            String label;
            try {
                CharSequence loaded = info.loadLabel(pm);
                label = loaded == null ? activity.packageName : loaded.toString().trim();
            } catch (RuntimeException e) {
                label = activity.packageName;
            }
            if (label.isEmpty()) label = activity.packageName;

            Drawable icon;
            try {
                icon = info.loadIcon(pm);
            } catch (RuntimeException e) {
                icon = null;
            }
            if (icon == null) icon = pm.getDefaultActivityIcon();

            String pinyin;
            String initials;
            if (containsHan(label)) {
                String[] forms = toPinyin(label);
                pinyin = forms[0];
                initials = forms[1];
            } else {
                pinyin = "";
                initials = latinInitials(label);
            }

            unique.put(key, new AppEntry(component, label, icon, pinyin, initials));
        }

        List<AppEntry> apps = new ArrayList<>(unique.values());
        final Collator collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE);
        Collections.sort(apps, (a, b) -> {
            int byLabel = collator.compare(a.label, b.label);
            if (byLabel != 0) return byLabel;
            return a.component.flattenToString().compareTo(b.component.flattenToString());
        });
        return apps;
    }

    private static boolean containsHan(String value) {
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static String[] toPinyin(String label) {
        Transliterator transliterator = PINYIN.get();
        if (transliterator == null) return new String[]{"", ""};

        String value;
        try {
            value = transliterator.transliterate(label).toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return new String[]{"", ""};
        }

        StringBuilder full = new StringBuilder(value.length());
        StringBuilder initials = new StringBuilder(8);
        boolean atSyllableStart = true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                full.append(c);
                if (atSyllableStart) {
                    initials.append(c);
                    atSyllableStart = false;
                }
            } else {
                atSyllableStart = true;
            }
        }
        return new String[]{full.toString(), initials.toString()};
    }

    /** "WeChat" -> "wc", "fire fox" -> "ff". */
    private static String latinInitials(String label) {
        StringBuilder initials = new StringBuilder(8);
        boolean atWordStart = true;
        for (int i = 0; i < label.length(); ) {
            int cp = label.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) {
                boolean upper = Character.isUpperCase(cp);
                if ((atWordStart || upper) && initials.length() < 12) {
                    initials.appendCodePoint(Character.toLowerCase(cp));
                }
                atWordStart = false;
            } else {
                atWordStart = true;
            }
            i += Character.charCount(cp);
        }
        return initials.toString();
    }
}
