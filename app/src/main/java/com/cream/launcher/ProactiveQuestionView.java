package com.cream.launcher;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A full-card curiosity question: remember this preference or drop it. */
public final class ProactiveQuestionView extends FrameLayout {

    public interface Listener {
        void onAnswer(MemoryStore.Preference preference, String action);
    }

    public ProactiveQuestionView(Context context, MemoryStore.Preference preference,
                                 Listener listener) {
        super(context);
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(4), 0, dp(10));
        scroll.addView(content, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        TextView eyebrow = text("A SMALL QUESTION", 9f, accent());
        eyebrow.setTypeface(Fonts.bold());
        eyebrow.setLetterSpacing(0.24f);
        content.addView(eyebrow, matchWrap());

        TextView source = text("FROM " + safe(preference.source).toUpperCase()
                + "  ·  " + Math.round(preference.confidence * 100) + "% SURE",
                9f, muted());
        source.setTypeface(Fonts.bold());
        source.setLetterSpacing(0.12f);
        source.setPadding(0, dp(8), 0, 0);
        content.addView(source, matchWrap());

        TextView question = text(safe(preference.question), 23f, ink());
        question.setLineSpacing(0f, 1.3f);
        question.setPadding(0, dp(12), 0, 0);
        content.addView(question, matchWrap());

        if (!safe(preference.evidence).isEmpty()) {
            TextView evidence = text("Why I ask: " + safe(preference.evidence), 11f, muted());
            evidence.setLineSpacing(0f, 1.35f);
            evidence.setPadding(0, dp(10), 0, 0);
            content.addView(evidence, matchWrap());
        }

        TextView label = text("WHAT SHOULD I DO?", 9f, accent());
        label.setTypeface(Fonts.bold());
        label.setLetterSpacing(0.18f);
        label.setPadding(0, dp(22), 0, dp(4));
        content.addView(label, matchWrap());

        addOption(content, "REMEMBER IT", true,
                () -> listener.onAnswer(preference, "remember"));
        addOption(content, "NOT QUITE", false,
                () -> listener.onAnswer(preference, "reject"));
        addOption(content, "DON'T ASK ABOUT THIS AGAIN", false,
                () -> listener.onAnswer(preference, "mute"));

        TextView later = text("NOT NOW", 9f, muted());
        later.setTypeface(Fonts.bold());
        later.setLetterSpacing(0.16f);
        later.setPadding(0, dp(18), 0, dp(4));
        later.setClickable(true);
        PressMotion.attach(later);
        later.setOnClickListener(view -> listener.onAnswer(preference, "later"));
        content.addView(later, matchWrap());
    }

    private void addOption(LinearLayout parent, String labelText, boolean primary,
                           Runnable action) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setPadding(0, dp(12), 0, dp(12));
        PressMotion.attach(row, 0.99f, 0.6f);

        TextView label = text(labelText, 12f, primary ? accent() : inkSoft());
        label.setTypeface(Fonts.bold());
        label.setLetterSpacing(0.08f);
        row.addView(label, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = text("→", 15f, primary ? accent() : muted());
        row.addView(arrow);
        Runnable press = () -> {
            row.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        };
        row.setOnClickListener(view -> press.run());
        // The text and the arrow are the parts people actually touch; make
        // both of them press the row instead of relying on event bubbling.
        label.setOnClickListener(view -> row.performClick());
        arrow.setOnClickListener(view -> row.performClick());
        parent.addView(row, matchWrap());

        View hairline = new View(getContext());
        hairline.setBackgroundColor(muted());
        hairline.setAlpha(0.18f);
        parent.addView(hairline, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(1)));
    }

    private TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(getContext());
        view.setText(value == null ? "" : value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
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
