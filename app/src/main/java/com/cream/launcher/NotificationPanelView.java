package com.cream.launcher;

import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * One captured notification as its own stage panel. The raw message is always
 * shown; the latest app-level analysis adds a summary and suggested actions.
 * The whole panel scrolls inside the fixed stage.
 */
public final class NotificationPanelView extends FrameLayout {

    public interface Listener {
        void onOpen(NotificationCenter.Item item);

        void onAction(NotificationCenter.Item item, String kind, String value);
    }

    private final LinearLayout content;

    public NotificationPanelView(Context context, NotificationCenter.Item item,
                                 NotificationInsights.Insight insight,
                                 Listener listener) {
        super(context);
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);

        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(2), 0, dp(10));
        content.setClickable(true);
        content.setFocusable(true);
        PressMotion.attach(content);
        content.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (listener != null) listener.onOpen(item);
        });
        scroll.addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(scroll, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout meta = new LinearLayout(context);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);

        TextView app = text(item.appLabel, 9f, accent());
        app.setTypeface(Fonts.bold());
        app.setLetterSpacing(0.18f);
        app.setSingleLine(true);
        app.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(app, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView time = text(formatTime(item.postTime), 9f, muted());
        time.setTypeface(Fonts.bold());
        time.setLetterSpacing(0.14f);
        meta.addView(time);
        content.addView(meta, matchWrap());

        String titleText = item.title == null || item.title.trim().isEmpty()
                ? item.appLabel : item.title.trim();
        TextView title = text(titleText, 27f, ink());
        title.setTypeface(Fonts.regular());
        title.setLetterSpacing(-0.02f);
        title.setPadding(0, dp(8), 0, 0);
        content.addView(title, matchWrap());

        if (item.body != null && !item.body.trim().isEmpty()) {
            TextView body = text(RichText.unescapeLines(item.body.trim()), 13f, inkSoft());
            body.setLineSpacing(0f, 1.45f);
            body.setPadding(0, dp(8), 0, 0);
            content.addView(body, matchWrap());
        }

        boolean showInsight = insight != null && item.id != null
                && item.id.equals(insight.itemId);
        if (showInsight) {
            addInsight(insight, item, listener);
        } else {
            TextView hint = text("TAP TO OPEN "
                    + item.appLabel.toUpperCase(Locale.getDefault()) + "  →", 9f, accent());
            hint.setTypeface(Fonts.bold());
            hint.setLetterSpacing(0.16f);
            hint.setPadding(0, dp(20), 0, dp(4));
            content.addView(hint, matchWrap());
        }
    }

    private void addInsight(NotificationInsights.Insight insight,
                            NotificationCenter.Item item, Listener listener) {
        View line = new View(getContext());
        line.setBackgroundColor(muted());
        line.setAlpha(0.25f);
        LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(1));
        lineParams.topMargin = dp(16);
        content.addView(line, lineParams);

        if (!insight.appType.isEmpty()) {
            TextView type = text(insight.appType.toUpperCase(Locale.getDefault()),
                    9f, muted());
            type.setTypeface(Fonts.bold());
            type.setLetterSpacing(0.16f);
            type.setPadding(0, dp(10), 0, 0);
            content.addView(type, matchWrap());
        }

        if (!insight.summary.isEmpty()) {
            TextView summary = text(insight.summary, 14f, ink());
            summary.setLineSpacing(0f, 1.35f);
            summary.setPadding(0, dp(6), 0, 0);
            content.addView(summary, matchWrap());
        }

        if (!insight.reply.isEmpty()) {
            TextView replyLabel = text("SUGGESTED REPLY", 9f, accent());
            replyLabel.setTypeface(Fonts.bold());
            replyLabel.setLetterSpacing(0.16f);
            replyLabel.setPadding(0, dp(12), 0, 0);
            content.addView(replyLabel, matchWrap());
            TextView reply = text(insight.reply, 13f, inkSoft());
            reply.setLineSpacing(0f, 1.35f);
            reply.setPadding(0, dp(4), 0, 0);
            content.addView(reply, matchWrap());
        }

        List<NotificationInsights.Action> actions = insight.actions;
        for (int i = 0; i < actions.size() && i < 3; i++) {
            NotificationInsights.Action action = actions.get(i);
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(true);
            row.setFocusable(true);
            row.setPadding(0, dp(10), 0, dp(10));
            PressMotion.attach(row, 0.99f, 0.6f);

            TextView label = text(action.label, 11f,
                    i == 0 ? accent() : inkSoft());
            label.setTypeface(Fonts.bold());
            label.setLetterSpacing(0.06f);
            row.addView(label, new LinearLayout.LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f));
            TextView arrow = text("→", 14f, i == 0 ? accent() : muted());
            row.addView(arrow);
            row.setOnClickListener(view -> {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (listener != null) {
                    listener.onAction(item, action.kind, action.value);
                }
            });
            content.addView(row, matchWrap());

            if (i < actions.size() - 1) {
                View hairline = new View(getContext());
                hairline.setBackgroundColor(muted());
                hairline.setAlpha(0.18f);
                content.addView(hairline, new LinearLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, dp(1)));
            }
        }
    }

    private TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(getContext());
        view.setText(value == null ? "" : value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    private static String formatTime(long millis) {
        if (millis <= 0L) return "";
        return new SimpleDateFormat("HH:mm", Locale.ENGLISH).format(new Date(millis));
    }

    private int accent() {
        return getContext().getColor(R.color.accent);
    }

    private int ink() {
        return getContext().getColor(R.color.ink);
    }

    private int inkSoft() {
        return getContext().getColor(R.color.ink_soft);
    }

    private int muted() {
        return getContext().getColor(R.color.muted);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
