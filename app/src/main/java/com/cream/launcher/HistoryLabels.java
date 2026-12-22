package com.cream.launcher;

/** Uniform source markers prefixed to every conversation title in HISTORY. */
final class HistoryLabels {

    static final String NOTIFICATION = "【通知】";
    static final String HEARTBEAT = "【HEARTBEAT】";
    static final String PROACTIVE = "【主动】";
    static final String SELF = "【自己】";

    private HistoryLabels() {
    }

    static String notification(String title) {
        return prefix(NOTIFICATION, title, "通知对话");
    }

    static String heartbeat(String title) {
        return prefix(HEARTBEAT, title, "心跳检查");
    }

    static String proactive(String category, String title) {
        if (ProactiveEngine.CAT_HEARTBEAT.equals(category)) {
            return heartbeat(title);
        }
        return prefix(PROACTIVE, title, "主动对话");
    }

    static String self(String title) {
        return prefix(SELF, title, "对话");
    }

    static String prefix(String tag, String title, String fallback) {
        String clean = title == null ? "" : title.trim();
        if (clean.startsWith(tag)) return clean;
        return tag + (clean.isEmpty() ? fallback : clean);
    }
}
