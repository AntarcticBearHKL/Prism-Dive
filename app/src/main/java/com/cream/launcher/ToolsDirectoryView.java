package com.cream.launcher;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

import java.util.List;

/** Builds the shared, read-only tool directory used from the desktop and chat pages. */
final class ToolsDirectoryView {
    private ToolsDirectoryView() {
    }

    static void populate(Activity activity, LinearLayout list, TextView countView) {
        list.removeAllViews();
        int[] colors = {
                R.color.accent, R.color.agent_ok, R.color.muted,
                R.color.accent, R.color.agent_ok, R.color.muted,
                R.color.accent, R.color.agent_ok
        };
        List<AgentToolCatalog.Group> groups = AgentToolCatalog.groups();
        for (int i = 0; i < groups.size(); i++) {
            addGroup(activity, list, groups.get(i), colors[i % colors.length]);
        }
        countView.setText(activity.getString(
                R.string.agent_tools_count, AgentToolCatalog.totalTools()));
    }

    private static void addGroup(Activity activity, LinearLayout list,
                                 AgentToolCatalog.Group group, int dotColor) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.agent_card_bg);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(activity, 8);
        card.setLayoutParams(cardParams);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(activity, 11), dp(activity, 10), dp(activity, 11), dp(activity, 10));
        header.setClickable(true);
        header.setFocusable(true);

        View dot = new View(activity);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(
                dp(activity, 7), dp(activity, 7));
        dotParams.rightMargin = dp(activity, 8);
        dot.setLayoutParams(dotParams);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(activity.getColor(dotColor));
        dot.setBackground(circle);
        header.addView(dot);

        TextView titleView = new TextView(activity);
        titleView.setText(group.title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        titleView.setTextColor(activity.getColor(R.color.ink));
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(titleView);

        TextView groupCount = new TextView(activity);
        groupCount.setText(activity.getString(R.string.agent_tools_count, group.tools.size()));
        groupCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        groupCount.setTextColor(activity.getColor(R.color.muted));
        LinearLayout.LayoutParams countParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countParams.leftMargin = dp(activity, 7);
        groupCount.setLayoutParams(countParams);
        header.addView(groupCount);

        Space spacer = new Space(activity);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 0, 1f));

        ImageView chevron = new ImageView(activity);
        LinearLayout.LayoutParams chevronParams = new LinearLayout.LayoutParams(
                dp(activity, 15), dp(activity, 15));
        chevron.setLayoutParams(chevronParams);
        chevron.setImageResource(R.drawable.ic_chevron_down);
        chevron.setColorFilter(activity.getColor(R.color.muted));
        chevron.setRotation(-90f);
        header.addView(chevron);
        card.addView(header);

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(activity, 11), 0, dp(activity, 11), dp(activity, 8));
        body.setVisibility(View.GONE);
        for (int i = 0; i < group.tools.size(); i++) {
            if (i > 0) {
                View line = new View(activity);
                line.setBackgroundColor(activity.getColor(R.color.line));
                LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1));
                lineParams.topMargin = dp(activity, 2);
                line.setLayoutParams(lineParams);
                body.addView(line);
            }
            body.addView(createToolRow(activity, group.tools.get(i)));
        }
        card.addView(body);

        header.setOnClickListener(v -> {
            boolean show = body.getVisibility() != View.VISIBLE;
            body.setVisibility(show ? View.VISIBLE : View.GONE);
            chevron.animate().rotation(show ? 0f : -90f).setDuration(140L).start();
        });

        list.addView(card);
    }

    private static View createToolRow(Activity activity, AgentToolCatalog.Tool doc) {
        LinearLayout block = new LinearLayout(activity);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, dp(activity, 8), 0, dp(activity, 8));

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleView = new TextView(activity);
        titleView.setText(doc.title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        titleView.setTextColor(activity.getColor(R.color.ink));
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleRow.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView nameView = new TextView(activity);
        nameView.setText(doc.name);
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        nameView.setTextColor(activity.getColor(R.color.muted));
        nameView.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameParams.leftMargin = dp(activity, 6);
        nameView.setLayoutParams(nameParams);
        titleRow.addView(nameView);
        block.addView(titleRow);

        TextView descView = new TextView(activity);
        descView.setText(doc.description);
        descView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        descView.setTextColor(activity.getColor(R.color.ink_soft));
        descView.setLineSpacing(0f, 1.12f);
        descView.setPadding(0, dp(activity, 4), 0, 0);
        block.addView(descView);

        TextView paramsView = new TextView(activity);
        paramsView.setText(doc.params.isEmpty()
                ? activity.getString(R.string.agent_tools_no_params)
                : activity.getString(R.string.agent_tools_params, doc.params));
        paramsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        paramsView.setTextColor(activity.getColor(R.color.muted));
        paramsView.setPadding(0, dp(activity, 3), 0, 0);
        block.addView(paramsView);

        return block;
    }

    private static int dp(Activity activity, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                activity.getResources().getDisplayMetrics()));
    }
}
