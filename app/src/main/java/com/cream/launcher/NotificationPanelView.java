package com.cream.launcher;

import android.content.Context;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** One captured notification as its own stage panel. Tapping opens the app. */
public final class NotificationPanelView extends LinearLayout {

    public interface Listener {
        void onOpen(NotificationCenter.Item item);
    }

    public NotificationPanelView(Context context, NotificationCenter.Item item,
                                 Listener listener) {
        super(context);
        setOrientation(VERTICAL);
        setPadding(0, dp(2), 0, 0);
        setClickable(true);
        setFocusable(true);
        PressMotion.attach(this);

        LinearLayout meta = new LinearLayout(context);
        meta.setOrientation(HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);

        TextView app = text(item.appLabel, 9f, accent());
        app.setTypeface(Fonts.bold());
        app.setLetterSpacing(0.18f);
        app.setSingleLine(true);
        app.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(app, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView time = text(formatTime(item.postTime), 9f, muted());
        time.setTypeface(Fonts.bold());
        time.setLetterSpacing(0.14f);
        meta.addView(time);
        addView(meta, matchWrap());

        String titleText = item.title == null || item.title.trim().isEmpty()
                ? item.appLabel : item.title.trim();
        TextView title = text(titleText, 27f, ink());
        title.setTypeface(Fonts.regular());
        title.setLetterSpacing(-0.02f);
        title.setPadding(0, dp(8), 0, 0);
        title.setMaxLines(4);
        title.setEllipsize(TextUtils.TruncateAt.END);
        addView(title, matchWrap());

        if (item.body != null && !item.body.trim().isEmpty()) {
            TextView body = text(RichText.unescapeLines(item.body.trim()), 13f, inkSoft());
            body.setLineSpacing(0f, 1.45f);
            body.setPadding(0, dp(8), 0, 0);
            addView(body, matchWrap());
        }

        TextView hint = text("TAP TO OPEN "
                + item.appLabel.toUpperCase(Locale.getDefault()) + "  →", 9f, accent());
        hint.setTypeface(Fonts.bold());
        hint.setLetterSpacing(0.16f);
        hint.setPadding(0, dp(20), 0, dp(4));
        addView(hint, matchWrap());

        setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (listener != null) listener.onOpen(item);
        });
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

    private LayoutParams matchWrap() {
        return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
