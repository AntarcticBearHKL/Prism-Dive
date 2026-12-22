package com.cream.launcher;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** Native renderers for every agent surface. One model, three hosts. */
public final class AgentSurfaceRenderer {

    public enum Mode { HOME, INLINE, FULL }

    public interface Callbacks {
        void onAction(AgentSurface surface, String actionId, String value);

        void onOpen(AgentSurface surface);

        void onDismiss(AgentSurface surface);

        /** Open an embedded HTML block in a dedicated full-screen HTML viewer. */
        default void onHtml(AgentSurface surface, String html, String title) {
            onOpen(surface);
        }
    }

    private final Activity activity;
    private final AgentSurface surface;
    private final Mode mode;
    private final Callbacks callbacks;
    private final JSONObject payload;
    private final int ink;
    private final int inkSoft;
    private final int muted;
    private final int faint;
    private final int accent;
    private final int line;
    private final int error;
    private final boolean answered;
    private final boolean waiting;

    private AgentSurfaceRenderer(Activity activity, AgentSurface surface, Mode mode,
                                 Callbacks callbacks) {
        this.activity = activity;
        this.surface = surface;
        this.mode = mode;
        this.callbacks = callbacks;
        this.payload = surface.payload == null ? new JSONObject() : surface.payload;
        ink = activity.getColor(R.color.ink);
        inkSoft = activity.getColor(R.color.ink_soft);
        muted = activity.getColor(R.color.muted);
        faint = activity.getColor(R.color.faint);
        accent = activity.getColor(R.color.accent);
        line = activity.getColor(R.color.line);
        error = activity.getColor(R.color.agent_error_text);
        answered = AgentSurface.STATUS_ANSWERED.equals(surface.status);
        waiting = surface.isWaiting();
    }

    public static View render(Activity activity, AgentSurface surface, Mode mode,
                              Callbacks callbacks) {
        AgentSurfaceRenderer renderer = new AgentSurfaceRenderer(activity, surface, mode, callbacks);
        return renderer.build();
    }

    private View build() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        if (mode == Mode.INLINE) {
            root.setBackgroundResource(R.drawable.agent_card_bg);
            root.setPadding(dp(14), dp(12), dp(14), dp(12));
        } else if (mode == Mode.HOME) {
            // The home deck supplies the card surface, padding and actions.
            root.setPadding(0, 0, 0, 0);
        } else {
            root.setPadding(0, dp(18), 0, dp(14));
        }

        boolean markdownReport = AgentSurface.TYPE_REPORT.equals(surface.type)
                && !payload.optString("markdown", "").trim().isEmpty();
        if (mode != Mode.HOME && !markdownReport) addHeader(root);
        String title = clip(surface.title, 120);
        if (!markdownReport && !title.isEmpty()) {
            TextView titleView = text(title, mode == Mode.FULL ? 32f : 27f, ink);
            titleView.setTypeface(Fonts.regular());
            titleView.setLetterSpacing(-0.02f);
            titleView.setPadding(0, dp(7), 0, 0);
            root.addView(titleView, matchWrap());
        }
        if (mode != Mode.HOME && !markdownReport && !surface.subtitle.isEmpty()) {
            TextView sub = text(clip(surface.subtitle, 500), 11f, muted);
            sub.setLineSpacing(0f, 1.35f);
            sub.setPadding(0, dp(6), 0, 0);
            root.addView(sub, matchWrap());
        }

        switch (surface.type) {
            case AgentSurface.TYPE_QUESTION:
                question(root);
                break;
            case AgentSurface.TYPE_CONFIRMATION:
                confirmation(root);
                break;
            case AgentSurface.TYPE_FORM:
                form(root);
                break;
            case AgentSurface.TYPE_CHECKLIST:
                checklist(root);
                break;
            case AgentSurface.TYPE_PROGRESS:
                progress(root);
                break;
            case AgentSurface.TYPE_TIMELINE:
                timeline(root);
                break;
            case AgentSurface.TYPE_COMPARISON:
                comparison(root);
                break;
            case AgentSurface.TYPE_ALERT:
                alert(root);
                break;
            case AgentSurface.TYPE_ARTIFACT:
                artifact(root);
                break;
            case AgentSurface.TYPE_REPLY:
                reply(root);
                break;
            case AgentSurface.TYPE_HTML:
                htmlSurface(root);
                break;
            case AgentSurface.TYPE_REPORT:
            default:
                report(root);
                break;
        }

        return root;
    }

    private void addHeader(LinearLayout root) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView eyebrow = label(typeLabel(), accent);
        row.addView(eyebrow);

        View spacer = new View(activity);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        if (waiting) {
            row.addView(label(answered ? "ANSWERED" : "WAITING", accent));
        } else if (answered) {
            row.addView(label("ANSWERED", muted));
        } else {
            row.addView(label(scopeLabel(), muted));
        }
        if (mode == Mode.INLINE && !answered && callbacks != null) {
            TextView close = text("×", 20f, muted);
            close.setGravity(Gravity.CENTER);
            close.setPadding(dp(14), 0, 0, 0);
            click(close, () -> callbacks.onDismiss(surface));
            row.addView(close);
        }
        root.addView(row, matchWrap());
    }

    private String typeLabel() {
        switch (surface.type) {
            case AgentSurface.TYPE_QUESTION: return "QUESTION";
            case AgentSurface.TYPE_CONFIRMATION: return "CONFIRM";
            case AgentSurface.TYPE_FORM: return "FORM";
            case AgentSurface.TYPE_CHECKLIST: return "CHECKLIST";
            case AgentSurface.TYPE_PROGRESS: return "PROGRESS";
            case AgentSurface.TYPE_TIMELINE: return "TIMELINE";
            case AgentSurface.TYPE_COMPARISON: return "COMPARE";
            case AgentSurface.TYPE_ALERT: return "ALERT";
            case AgentSurface.TYPE_ARTIFACT: return "ARTIFACT";
            case AgentSurface.TYPE_HTML: return "HTML";
            case AgentSurface.TYPE_REPLY: return "REPLY";
            default: return "REPORT";
        }
    }

    private String scopeLabel() {
        return AgentSurface.SCOPE_THREAD.equals(surface.scope) ? "THREAD" : "HOME";
    }

    private void reply(LinearLayout root) {
        String bodyText = clip(payload.optString("text", ""), 12000);
        if (bodyText.isEmpty()) return;
        TextView body = text("", 17f, ink);
        body.setLineSpacing(0f, 1.35f);
        body.setPadding(0, dp(8), 0, dp(4));
        body.setTextIsSelectable(true);
        MarkdownRenderer.setMarkdown(body, bodyText);
        root.addView(body, matchWrap());
    }

    private void question(LinearLayout root) {
        String prompt = clip(payload.optString("prompt", ""), 600);
        if (!prompt.isEmpty() && !prompt.equals(surface.title)) {
            TextView body = text(prompt, 17f, ink);
            body.setLineSpacing(0f, 1.35f);
            body.setPadding(0, dp(8), 0, dp(4));
            root.addView(body, matchWrap());
        }
        String recommendation = clip(payload.optString("recommendation", ""), 160);
        if (!recommendation.isEmpty()) {
            TextView rec = text(recommendation, 12f, accent);
            rec.setPadding(0, dp(6), 0, dp(6));
            root.addView(rec, matchWrap());
        }

        JSONArray options = payload.optJSONArray("options");
        if (!answered && options != null) {
            for (int i = 0; i < options.length(); i++) {
                JSONObject option = options.optJSONObject(i);
                if (option == null) continue;
                String id = option.optString("id", "opt_" + i);
                String label = clip(option.optString("label", ""), 160);
                String description = clip(option.optString("description", ""), 300);
                if (label.isEmpty()) continue;
                addOption(root, String.valueOf((char) ('A' + i)), label, description,
                        () -> callbacks.onAction(surface, "answer", label));
            }
        } else if (answered && !surface.answerLabel().isEmpty()) {
            addAnsweredLine(root, surface.answerLabel());
        }

        boolean allowText = payload.optBoolean("allow_text", false);
        if (!answered && allowText) {
            if (mode == Mode.FULL) {
                addFreeText(root, true);
            } else if (callbacks != null) {
                addAction(root, "ANSWER", true, () -> callbacks.onOpen(surface));
            }
        }
    }

    private void addAnsweredLine(LinearLayout root, String value) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(4));
        TextView check = text("✓", 14f, accent);
        row.addView(check);
        TextView answer = text(clip(value, 300), 15f, ink);
        answer.setPadding(dp(8), 0, 0, 0);
        row.addView(answer);
        root.addView(row, matchWrap());
    }

    private void confirmation(LinearLayout root) {
        String action = clip(payload.optString("action", ""), 500);
        if (!action.isEmpty()) {
            TextView body = text(action, 18f, ink);
            body.setLineSpacing(0f, 1.35f);
            body.setPadding(0, dp(8), 0, 0);
            root.addView(body, matchWrap());
        }
        String target = clip(payload.optString("target", ""), 300);
        if (!target.isEmpty()) {
            TextView t = text(target, 11f, muted);
            t.setPadding(0, dp(5), 0, 0);
            root.addView(t, matchWrap());
        }
        JSONArray consequences = payload.optJSONArray("consequences");
        if (consequences != null && consequences.length() > 0) {
            for (int i = 0; i < consequences.length(); i++) {
                addBullet(root, clip(consequences.optString(i, ""), 300), false);
            }
        }
        if (!answered) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(12), 0, 0);
            addRowAction(row, clip(payload.optString("confirm_label", "CONFIRM"), 24), true,
                    () -> callbacks.onAction(surface, "confirm", "true"));
            addRowAction(row, clip(payload.optString("cancel_label", "CANCEL"), 24), false,
                    () -> callbacks.onAction(surface, "cancel", "false"));
            root.addView(row, matchWrap());
        } else {
            addAnsweredLine(root, surface.answerLabel());
        }
    }

    private void form(LinearLayout root) {
        JSONArray fields = payload.optJSONArray("fields");
        int count = fields == null ? 0 : fields.length();
        if (answered) {
            addAnsweredLine(root, surface.answerLabel().isEmpty()
                    ? "Submitted" : surface.answerLabel());
            return;
        }
        if (mode != Mode.FULL) {
            TextView summary = text(count + " fields · open the form to fill them in",
                    11f, muted);
            summary.setPadding(0, dp(10), 0, 0);
            root.addView(summary, matchWrap());
            return;
        }
        if (fields == null) return;
        EditText[] inputs = new EditText[count];
        for (int i = 0; i < count; i++) {
            JSONObject field = fields.optJSONObject(i);
            if (field == null) continue;
            String labelText = clip(field.optString("label", ""), 100);
            if (labelText.isEmpty()) continue;
            TextView fieldLabel = label("  " + labelText.toUpperCase(), muted);
            fieldLabel.setPadding(0, dp(12), 0, dp(2));
            root.addView(fieldLabel, matchWrap());

            EditText input = new EditText(activity);
            input.setBackground(null);
            input.setSingleLine(true);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            input.setTextColor(ink);
            input.setHintTextColor(faint);
            input.setHint(clip(field.optString("placeholder", ""), 120));
            input.setTypeface(Fonts.regular());
            String type = field.optString("type", "text");
            if ("number".equals(type)) {
                input.setInputType(InputType.TYPE_CLASS_NUMBER
                        | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            } else if ("date".equals(type)) {
                input.setInputType(InputType.TYPE_CLASS_DATETIME
                        | InputType.TYPE_DATETIME_VARIATION_DATE);
            }
            input.setPadding(0, dp(4), 0, dp(6));
            root.addView(input, matchWrap());
            hairline(root);
            inputs[i] = input;
        }
        addAction(root, clip(payload.optString("submit_label", "SUBMIT"), 24), true, () -> {
            JSONObject values = new JSONObject();
            for (int i = 0; i < count; i++) {
                JSONObject field = fields.optJSONObject(i);
                if (field == null || inputs[i] == null) continue;
                String labelText = clip(field.optString("label", ""), 100);
                String value = inputs[i].getText().toString().trim();
                if (field.optBoolean("required", false) && value.isEmpty()) {
                    Toast.makeText(activity, "Required: " + labelText,
                            Toast.LENGTH_SHORT).show();
                    inputs[i].requestFocus();
                    return;
                }
                try {
                    values.put(field.optString("id", "field_" + i), value);
                } catch (Exception ignored) {
                }
            }
            callbacks.onAction(surface, "submit", values.toString());
        });
        addAction(root, "CANCEL", false, () -> callbacks.onDismiss(surface));
    }

    private void addFreeText(LinearLayout root, boolean showCursor) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, 0);

        EditText input = new EditText(activity);
        input.setBackground(null);
        input.setSingleLine(true);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        input.setTextColor(ink);
        input.setHintTextColor(faint);
        input.setHint("Type your answer");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        PressMotion.attach(input);
        row.addView(input, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView send = label("SEND", accent);
        send.setPadding(dp(12), dp(8), 0, dp(8));
        click(send, () -> {
            String text = input.getText().toString().trim();
            if (!text.isEmpty()) callbacks.onAction(surface, "answer", text);
        });
        row.addView(send);
        root.addView(row, matchWrap());
    }

    private void report(LinearLayout root) {
        String markdown = payload.optString("markdown", "").trim();
        if (!markdown.isEmpty()) {
            root.addView(ReportMarkdown.render(activity, markdown),
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        String summary = clip(payload.optString("summary", ""), 800);
        if (!summary.isEmpty()) {
            TextView body = text(summary, 14f, inkSoft);
            body.setLineSpacing(0f, 1.4f);
            body.setPadding(0, dp(8), 0, 0);
            root.addView(body, matchWrap());
        }

        JSONArray metrics = payload.optJSONArray("metrics");
        if (metrics != null && metrics.length() > 0) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(12), 0, dp(2));
            for (int i = 0; i < metrics.length() && i < 3; i++) {
                JSONObject metric = metrics.optJSONObject(i);
                if (metric == null) continue;
                LinearLayout cell = new LinearLayout(activity);
                cell.setOrientation(LinearLayout.VERTICAL);
                TextView value = text(clip(metric.optString("value", ""), 40), 20f, ink);
                value.setTypeface(Fonts.regular());
                cell.addView(value);
                TextView label = label(clip(metric.optString("label", ""), 40), muted);
                label.setPadding(0, dp(3), 0, 0);
                cell.addView(label);
                String delta = clip(metric.optString("delta", ""), 24);
                if (!delta.isEmpty()) {
                    TextView deltaView = label(delta, accent);
                    deltaView.setPadding(0, dp(2), 0, 0);
                    cell.addView(deltaView);
                }
                LinearLayout.LayoutParams cellParams =
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) cellParams.setMarginStart(dp(14));
                row.addView(cell, cellParams);
            }
            root.addView(row, matchWrap());
        }

        JSONArray bullets = payload.optJSONArray("bullets");
        int limit = mode == Mode.FULL ? 20 : (mode == Mode.INLINE ? 5 : 8);
        if (bullets != null) {
            for (int i = 0; i < bullets.length() && i < limit; i++) {
                addBullet(root, clip(bullets.optString(i, ""), 500), true);
            }
        }

        if (mode != Mode.INLINE) {
            JSONArray sections = payload.optJSONArray("sections");
            if (sections != null) {
                for (int i = 0; i < sections.length(); i++) {
                    JSONObject section = sections.optJSONObject(i);
                    if (section == null) continue;
                    String heading = clip(section.optString("heading", ""), 120);
                    if (!heading.isEmpty()) {
                        TextView headingView = label(heading.toUpperCase(), accent);
                        headingView.setPadding(0, dp(18), 0, dp(4));
                        root.addView(headingView, matchWrap());
                    }
                    String body = clip(section.optString("text", ""), 4000);
                    if (!body.isEmpty()) {
                        TextView bodyView = text(body, 14f, inkSoft);
                        bodyView.setLineSpacing(0f, 1.4f);
                        root.addView(bodyView, matchWrap());
                    }
                }
            }
        }
        String html = payload.optString("html", "").trim();
        if (!html.isEmpty()) {
            int height = payload.optInt("html_height",
                    mode == Mode.FULL ? 420 : (mode == Mode.INLINE ? 180 : 220));
            height = Math.max(100, Math.min(900, height));
            View view = HtmlRenderer.create(activity, html, dp(height), false,
                    callbacks == null ? null
                            : () -> callbacks.onHtml(surface, html, surface.title));
            LinearLayout.LayoutParams params =
                    new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            dp(height));
            params.topMargin = dp(12);
            root.addView(view, params);
        }
    }

    private void htmlSurface(LinearLayout root) {
        String html = payload.optString("html", "").trim();
        if (html.isEmpty()) {
            TextView empty = text("HTML 内容为空", 13f, muted);
            empty.setPadding(0, dp(10), 0, 0);
            root.addView(empty, matchWrap());
            return;
        }
        int height = payload.optInt("height", 320);
        height = Math.max(120, Math.min(720, height));
        boolean full = mode == Mode.FULL;
        View view = HtmlRenderer.create(activity, html, dp(height), full,
                full || callbacks == null ? null : () -> callbacks.onOpen(surface));
        if (full) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            params.topMargin = dp(10);
            root.addView(view, params);
        } else {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(height));
            params.topMargin = dp(10);
            root.addView(view, params);
        }
    }

    private void checklist(LinearLayout root) {
        JSONArray items = payload.optJSONArray("items");
        if (items == null) return;
        int total = items.length();
        int done = 0;
        for (int i = 0; i < total; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null && item.optBoolean("done", false)) done++;
        }
        LinearLayout meta = new LinearLayout(activity);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        meta.setPadding(0, dp(10), 0, dp(4));
        TextView count = label(done + " / " + total + " DONE", muted);
        meta.addView(count);
        View spacer = new View(activity);
        meta.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        root.addView(meta, matchWrap());
        addProgressBar(root, total == 0 ? 0 : Math.round(done * 100f / total));

        int limit = mode == Mode.FULL ? 40 : (mode == Mode.INLINE ? 6 : 3);
        for (int i = 0; i < total && i < limit; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id", "item_" + i);
            boolean itemDone = item.optBoolean("done", false);
            String text = clip(item.optString("text", ""), 300);
            if (text.isEmpty()) continue;

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView box = text(itemDone ? "✓" : "○", 15f, itemDone ? accent : muted);
            row.addView(box);
            TextView labelView = text(text, 14f, itemDone ? muted : ink);
            labelView.setPadding(dp(10), 0, 0, 0);
            if (itemDone) labelView.setPaintFlags(
                    labelView.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            row.addView(labelView);
            click(row, () -> callbacks.onAction(surface, "toggle", id));
            root.addView(row, matchWrap());
            hairline(root);
        }
    }

    private void progress(LinearLayout root) {
        int percent = Math.max(0, Math.min(100, payload.optInt("percent", 0)));
        addProgressBar(root, percent);
        TextView meta = label(percent + "%", accent);
        meta.setPadding(0, dp(6), 0, 0);
        root.addView(meta, matchWrap());

        JSONArray steps = payload.optJSONArray("steps");
        int limit = mode == Mode.FULL ? 20 : 5;
        if (steps != null) {
            for (int i = 0; i < steps.length() && i < limit; i++) {
                JSONObject step = steps.optJSONObject(i);
                if (step == null) continue;
                String status = step.optString("status", "todo");
                int color = "done".equals(status) ? accent
                        : "current".equals(status) ? ink : muted;
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, dp(7), 0, 0);
                TextView dot = text("done".equals(status) ? "✓"
                        : "current".equals(status) ? "●" : "○", 12f, color);
                row.addView(dot);
                TextView labelView = text(clip(step.optString("label", ""), 200),
                        13f, color);
                labelView.setPadding(dp(8), 0, 0, 0);
                row.addView(labelView);
                root.addView(row, matchWrap());
            }
        }
    }

    private void timeline(LinearLayout root) {
        JSONArray items = payload.optJSONArray("items");
        if (items == null) return;
        int limit = mode == Mode.FULL ? 30 : 3;
        for (int i = 0; i < items.length() && i < limit; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(10), 0, 0);
            TextView time = label(clip(item.optString("time", ""), 24), accent);
            time.setMinimumWidth(dp(52));
            row.addView(time);
            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(LinearLayout.VERTICAL);
            TextView title = text(clip(item.optString("title", ""), 200), 14f, ink);
            column.addView(title);
            String detail = clip(item.optString("detail", ""), 400);
            if (!detail.isEmpty()) {
                TextView detailView = text(detail, 11f, muted);
                detailView.setPadding(0, dp(3), 0, 0);
                column.addView(detailView);
            }
            row.addView(column);
            root.addView(row, matchWrap());
        }
    }

    private void comparison(LinearLayout root) {
        JSONArray options = payload.optJSONArray("options");
        if (options == null) return;
        String recommendation = clip(payload.optString("recommendation", ""), 300);
        if (!recommendation.isEmpty()) {
            TextView rec = text(recommendation, 12f, accent);
            rec.setPadding(0, dp(10), 0, dp(4));
            root.addView(rec, matchWrap());
        }
        int limit = mode == Mode.FULL ? 4 : 2;
        for (int i = 0; i < options.length() && i < limit; i++) {
            JSONObject option = options.optJSONObject(i);
            if (option == null) continue;
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(0, dp(10), 0, dp(8));
            TextView title = text(clip(option.optString("title", ""), 160), 16f, ink);
            card.addView(title);
            JSONArray details = option.optJSONArray("details");
            if (details != null) {
                for (int j = 0; j < details.length(); j++) {
                    addBullet(card, clip(details.optString(j, ""), 300), false);
                }
            }
            root.addView(card, matchWrap());
            hairline(root);
        }
    }

    private void alert(LinearLayout root) {
        String severity = payload.optString("severity", "info");
        int color = "error".equals(severity) ? error
                : "warning".equals(severity) ? accent : muted;
        TextView badge = label("● " + severity.toUpperCase(), color);
        badge.setPadding(0, dp(8), 0, 0);
        root.addView(badge, matchWrap());
        String cause = clip(payload.optString("cause", ""), 600);
        if (!cause.isEmpty()) {
            TextView body = text(cause, 14f, inkSoft);
            body.setLineSpacing(0f, 1.4f);
            body.setPadding(0, dp(6), 0, 0);
            root.addView(body, matchWrap());
        }
    }

    private void artifact(LinearLayout root) {
        String summary = clip(payload.optString("summary", ""), 500);
        if (!summary.isEmpty()) {
            TextView body = text(summary, 14f, inkSoft);
            body.setLineSpacing(0f, 1.4f);
            body.setPadding(0, dp(8), 0, 0);
            root.addView(body, matchWrap());
        }
        String content = clip(payload.optString("content", ""), 12000);
        String preview = mode == Mode.FULL ? content : clip(content, 260);
        if (!preview.isEmpty()) {
            TextView block = text(preview, 13f, inkSoft);
            block.setLineSpacing(0f, 1.4f);
            block.setPadding(dp(10), dp(10), dp(10), dp(10));
            block.setBackgroundColor(activity.getColor(R.color.agent_chip_bg));
            if ("code".equals(payload.optString("kind"))) {
                block.setTypeface(Fonts.regular());
            }
            block.setPadding(dp(10), dp(10), dp(10), dp(10));
            LinearLayout.LayoutParams params = matchWrap();
            params.topMargin = dp(10);
            root.addView(block, params);
        }
        if (mode == Mode.FULL) {
            addAction(root, "COPY", true, () -> {
                ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(
                        Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("Agent artifact", content));
                    Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show();
                }
            });
            addAction(root, "SHARE", false, () -> {
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("text/plain");
                intent.putExtra(Intent.EXTRA_TEXT, content);
                activity.startActivity(Intent.createChooser(intent, "Share artifact"));
            });
        }
    }

    private void addOption(LinearLayout root, String index, String label, String description,
                           Runnable action) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        TextView key = label(index, accent);
        key.setMinimumWidth(dp(22));
        row.addView(key);

        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView labelView = text(label, 15f, ink);
        column.addView(labelView);
        if (!description.isEmpty()) {
            TextView desc = text(description, 10f, muted);
            desc.setLineSpacing(0f, 1.25f);
            desc.setPadding(0, dp(3), 0, 0);
            column.addView(desc);
        }
        row.addView(column);
        click(row, action);
        root.addView(row, matchWrap());
        hairline(root);
    }

    private void addBullet(LinearLayout root, String value, boolean dot) {
        if (value == null || value.isEmpty()) return;
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, 0);
        TextView bullet = text(dot ? "·" : "—", 14f, accent);
        bullet.setPadding(0, 0, dp(8), 0);
        row.addView(bullet);
        TextView body = text(value, 13f, inkSoft);
        body.setLineSpacing(0f, 1.35f);
        row.addView(body);
        root.addView(row, matchWrap());
    }

    private void addAction(LinearLayout root, String labelText, boolean primary,
                           Runnable action) {
        TextView actionView = label(labelText, primary ? accent : muted);
        actionView.setPadding(0, dp(14), dp(16), dp(2));
        click(actionView, action);
        root.addView(actionView, wrap());
    }

    private void addRowAction(LinearLayout row, String labelText, boolean primary,
                              Runnable action) {
        TextView actionView = label(labelText, primary ? accent : muted);
        actionView.setPadding(0, dp(4), dp(18), dp(4));
        click(actionView, action);
        row.addView(actionView, wrap());
    }

    /** Ripple, press motion and a light haptic for every surface control. */
    private void click(View view, Runnable action) {
        view.setBackgroundResource(R.drawable.surface_press_ripple);
        view.setClickable(true);
        view.setOnClickListener(target -> {
            target.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        });
        PressMotion.attach(view);
    }

    private void addProgressBar(LinearLayout root, int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(8), 0, dp(2));
        View fill = new View(activity);
        fill.setBackgroundColor(accent);
        View rest = new View(activity);
        rest.setBackgroundColor(line);
        bar.addView(fill, new LinearLayout.LayoutParams(0, dp(2),
                Math.max(0.001f, clamped)));
        bar.addView(rest, new LinearLayout.LayoutParams(0, dp(2),
                Math.max(0.001f, 100 - clamped)));
        root.addView(bar, matchWrap());
    }

    private void hairline(LinearLayout parent) {
        View lineView = new View(activity);
        lineView.setBackgroundColor(line);
        parent.addView(lineView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private TextView text(String value, float sizeSp, int color) {
        TextView view = new TextView(activity);
        view.setText(RichText.unescapeLines(value));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(0f, 1.25f);
        return view;
    }

    private TextView label(String value, int color) {
        TextView view = text(value, 9f, color);
        view.setTypeface(Fonts.bold());
        view.setLetterSpacing(0.18f);
        return view;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "…";
    }
}
