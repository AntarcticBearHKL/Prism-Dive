package com.cream.launcher;

import android.content.ComponentName;
import android.graphics.drawable.Drawable;

import java.util.Locale;

/** One launchable activity, with ranked name / pinyin matching. */
public final class AppEntry {
    public final ComponentName component;
    public final String label;
    public final Drawable icon;

    private final String labelLower;
    private final String labelCompact;
    private final String pinyin;
    private final String initials;

    public AppEntry(ComponentName component, String label, Drawable icon, String pinyin, String initials) {
        this.component = component;
        this.label = label;
        this.icon = icon;
        this.labelLower = label.toLowerCase(Locale.ROOT);
        this.labelCompact = compact(label);
        this.pinyin = pinyin == null ? "" : pinyin;
        this.initials = initials == null ? "" : initials;
    }

    /** A-Z for Latin labels or pinyin initials; "#" for anything else. */
    public String sectionLetter() {
        if (label != null && !label.isEmpty()) {
            char first = Character.toUpperCase(label.charAt(0));
            if (first >= 'A' && first <= 'Z') return String.valueOf(first);
        }
        for (int i = 0; i < initials.length(); i++) {
            char initial = Character.toUpperCase(initials.charAt(i));
            if (initial >= 'A' && initial <= 'Z') return String.valueOf(initial);
        }
        return "#";
    }

    /**
     * Returns a larger number for a closer match, or -1.
     * Direct-label matches beat pinyin matches, which beat fuzzy matches.
     */
    public int score(String query) {
        if (query == null) return -1;
        String lower = query.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) return -1;
        String q = compact(lower);
        if (q.isEmpty()) return -1;

        int best = -1;

        if (labelLower.equals(lower) || labelCompact.equals(q)) {
            best = 12000;
        }
        // A longer query may contain several app names at once; if this app's
        // whole name appears inside it, keep the app.
        if (labelCompact.length() >= 2 && q.length() > labelCompact.length()
                && q.contains(labelCompact)) {
            best = Math.max(best, 10400 - (q.length() - labelCompact.length()) * 8);
        } else if (labelLower.length() >= 2 && lower.length() > labelLower.length()
                && lower.contains(labelLower)) {
            best = Math.max(best, 10400 - (lower.length() - labelLower.length()) * 8);
        }
        if (labelLower.startsWith(lower) || labelCompact.startsWith(q)) {
            best = Math.max(best, 11000 - label.length());
        }
        if ((" " + labelLower).contains(" " + lower)) {
            best = Math.max(best, 10600 - label.length());
        }

        int labelIndex = labelLower.indexOf(lower);
        if (labelIndex >= 0) {
            best = Math.max(best, 10000 - labelIndex * 30 - label.length());
        }
        int compactIndex = labelCompact.indexOf(q);
        if (compactIndex >= 0) {
            best = Math.max(best, 9800 - compactIndex * 30 - label.length());
        }

        if (!pinyin.isEmpty()) {
            if (pinyin.equals(q)) {
                best = Math.max(best, 11800);
            }
            if (pinyin.startsWith(q)) {
                best = Math.max(best, 11200 - label.length());
            }
            int pinyinIndex = pinyin.indexOf(q);
            if (pinyinIndex >= 0) {
                best = Math.max(best, 9000 - pinyinIndex * 20 - label.length());
            }
        }

        if (!initials.isEmpty()) {
            if (initials.equals(q)) {
                best = Math.max(best, 11700);
            }
            if (initials.startsWith(q)) {
                best = Math.max(best, 11100 - label.length());
            }
            int initialsIndex = initials.indexOf(q);
            if (initialsIndex >= 0) {
                best = Math.max(best, 8600 - initialsIndex * 20);
            }
        }

        if (q.length() >= 2) {
            int fuzzyLabel = subsequenceScore(labelCompact, q);
            if (fuzzyLabel > 0) {
                best = Math.max(best, 5600 + fuzzyLabel);
            }
            if (!pinyin.isEmpty()) {
                int fuzzyPinyin = subsequenceScore(pinyin, q);
                if (fuzzyPinyin > 0) {
                    best = Math.max(best, 5200 + fuzzyPinyin);
                }
            }
        }

        return best;
    }

    /** Reward characters that appear in order, with fewer gaps and an early first hit. */
    private static int subsequenceScore(String haystack, String needle) {
        if (haystack.isEmpty() || needle.isEmpty()) return -1;
        int haystackIndex = 0;
        int first = -1;
        int last = -1;

        for (int i = 0; i < needle.length(); i++) {
            char wanted = needle.charAt(i);
            int found = -1;
            for (int j = haystackIndex; j < haystack.length(); j++) {
                if (haystack.charAt(j) == wanted) {
                    found = j;
                    break;
                }
            }
            if (found < 0) return -1;
            if (first < 0) first = found;
            last = found;
            haystackIndex = found + 1;
        }

        int span = last - first + 1;
        int gaps = span - needle.length();
        return Math.max(1, 500 - gaps * 20 - first * 4);
    }

    /** Lowercase letters and digits only; Chinese characters are kept as letters. */
    public static String compact(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) {
                out.appendCodePoint(Character.toLowerCase(cp));
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }
}
