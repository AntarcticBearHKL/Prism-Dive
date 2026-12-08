package com.cream.launcher;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The flat notification report page. One title, one subtitle, and a scrolling
 * body of notification rows; no card frame, no decorative labels.
 */
public final class NotificationReportView extends LinearLayout {

    public interface Listener {
        void onOpen(NotificationCenter.Item item);

        void onClear();
    }

    private static final int COLLAPSED_ROWS = 6;

    private final Context context;
    private final Listener listener;
    private final List<NotificationCenter.Item> items;
    private final LinearLayout body;
    private final TextView more;
    private boolean expanded;

    public NotificationReportView(Context context, List<NotificationCenter.Item> items,
                                  Listener listener) {
        super(context);
        this.context = context;
        this.items = new ArrayList<>(items);
        this.listener = listener;
        setOrientation(VERTICAL);
        setPadding(0, dp(2), 0, 0);

        TextView title = text("通知汇总", 27f, ink());
        title.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        title.setLetterSpacing(-0.02f);
        addView(title, matchWrap());

        TextView summary = text(summary(), 13f, inkSoft());
        summary.setLineSpacing(0f, 1.35f);
        summary.setPadding(0, dp(6), 0, 0);
        addView(summary, matchWrap());

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(context);
        body.setOrientation(VERTICAL);
        body.setPadding(0, dp(10), 0, 0);
        scroll.addView(body, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f));

        View line = new View(context);
        line.setBackgroundColor(line());
        LayoutParams lineParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(1));
        lineParams.topMargin = dp(12);
        addView(line, lineParams);

        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(4), 0, dp(4));

        more = label("", accent(), 0.18f);
        more.setPadding(0, dp(10), dp(14), dp(10));
        click(more, () -> {
            expanded = !expanded;
            renderRows();
        });
        actions.addView(more);

        View spacer = new View(context);
        actions.addView(spacer, new LayoutParams(0, 1, 1f));

        TextView clear = label("CLEAR", muted(), 0.18f);
        clear.setPadding(dp(14), dp(10), 0, dp(10));
        click(clear, () -> listener.onClear());
        actions.addView(clear);
        addView(actions, matchWrap());

        renderRows();
    }

    private void renderRows() {
        body.removeAllViews();
        int shown = expanded ? items.size() : Math.min(items.size(), COLLAPSED_ROWS);
        for (int i = 0; i < shown; i++) {
            addRow(items.get(i));
            if (i < shown - 1) hairline(dp(10));
        }
        boolean canExpand = items.size() > COLLAPSED_ROWS;
        more.setVisibility(canExpand ? VISIBLE : GONE);
        if (canExpand) {
            int hidden = items.size() - shown;
            more.setText(expanded ? "SHOW LESS" : "+" + hidden + " MORE");
        }
    }

    private void addRow(NotificationCenter.Item item) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView app = label(item.appLabel, accent(), 0.16f);
        app.setMaxLines(1);
        app.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(app, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        if (item.number > 1) {
            TextView number = label("· " + item.number, muted(), 0.12f);
            number.setPadding(dp(6), 0, 0, 0);
            top.addView(number);
        }

        TextView time = label(formatTime(item.postTime), muted(), 0.12f);
        time.setPadding(dp(12), 0, 0, 0);
        top.addView(time);
        row.addView(top, matchWrap());

        if (!item.title.isEmpty()) {
            TextView title = text(item.title, 16f, ink());
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(0, dp(4), 0, 0);
            row.addView(title, matchWrap());
        }
        if (!item.body.isEmpty()) {
            TextView bodyView = text(item.body, 12f, inkSoft());
            bodyView.setLineSpacing(0f, 1.4f);
            bodyView.setMaxLines(3);
            bodyView.setEllipsize(TextUtils.TruncateAt.END);
            bodyView.setPadding(0, dp(3), 0, 0);
            row.addView(bodyView, matchWrap());
        }

        click(row, () -> listener.onOpen(item));
        body.addView(row, matchWrap());
    }

    private String summary() {
        if (items.isEmpty()) return "没有新的通知。";
        int total = items.size();
        Set<String> apps = new HashSet<>();
        for (NotificationCenter.Item item : items) apps.add(item.packageName);
        if (apps.size() == 1) {
            return "来自 " + items.get(0).appLabel + " 的 " + total + " 条通知";
        }
        return "来自 " + apps.size() + " 个应用的 " + total + " 条通知";
    }

    private String formatTime(long time) {
        if (time <= 0L) return "";
        Date date = new Date(time);
        String day = new SimpleDateFormat("yyyyMMdd", Locale.ENGLISH).format(date);
        String today = new SimpleDateFormat("yyyyMMdd", Locale.ENGLISH)
                .format(new Date());
        if (day.equals(today)) {
            return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(date);
        }
        return new SimpleDateFormat("MMM d", Locale.ENGLISH)
                .format(date).toUpperCase(Locale.ROOT);
    }

    private void hairline(int topMargin) {
        View line = new View(context);
        line.setBackgroundColor(line());
        LayoutParams params = new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(1));
        params.topMargin = topMargin;
        body.addView(line, params);
    }

    private void click(View view, Runnable action) {
        view.setBackgroundResource(R.drawable.surface_press_ripple);
        view.setClickable(true);
        view.setOnClickListener(target -> {
            target.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        });
        PressMotion.attach(view);
    }

    private TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(context);
        view.setText(value == null ? "" : value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(0f, 1.3f);
        return view;
    }

    private TextView label(String value, int color, float spacing) {
        TextView view = text(value, 9f, color);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setLetterSpacing(spacing);
        return view;
    }

    private LayoutParams matchWrap() {
        return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    }

    private int ink() {
        return context.getColor(R.color.ink);
    }

    private int inkSoft() {
        return context.getColor(R.color.ink_soft);
    }

    private int muted() {
        return context.getColor(R.color.muted);
    }

    private int accent() {
        return context.getColor(R.color.accent);
    }

    private int line() {
        return context.getColor(R.color.line);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                value, context.getResources().getDisplayMetrics()));
    }
}
