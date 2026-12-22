package com.cream.launcher;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Standardized Markdown report renderer for Cream's full-screen report page.
 * All typography uses Alibaba PuHuiTi; macaron colors are reserved for small
 * accents (section dots, inline code chips, quote rules).
 */
final class ReportMarkdown {

    private static final Pattern ACTION_LINK = Pattern.compile(
            "\\[([^\\]\\n]+)\\]\\(cream://action/([^)\\s]+)\\)");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern HR = Pattern.compile(
            "^\\s*((\\*\\s*){3,}|(-\\s*){3,}|(_\\s*){3,})$");
    private static final Pattern TASK = Pattern.compile(
            "^\\s*[-*+]\\s+\\[([ xX])\\]\\s+(.*)$");
    private static final Pattern BULLET = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern ORDERED = Pattern.compile("^\\s*(\\d+)[.)]\\s+(.*)$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile(
            "^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$");

    private ReportMarkdown() {
    }

    /** Markdown body for a report; legacy structured reports are converted. */
    static String markdownFor(AgentSurface surface) {
        if (surface == null) return "";
        JSONObject payload = surface.payload == null ? new JSONObject() : surface.payload;
        String markdown = payload.optString("markdown", "").trim();
        if (!markdown.isEmpty()) return RichText.unescapeLines(markdown);
        String title = surface.title == null ? "" : surface.title.trim();
        String replyText = payload.optString("text", "").trim();
        if (AgentSurface.TYPE_REPLY.equals(surface.type) && !replyText.isEmpty()) {
            StringBuilder out = new StringBuilder();
            if (!title.isEmpty()) out.append("# ").append(title).append("\n\n");
            out.append(replyText);
            return out.toString().trim();
        }
        StringBuilder out = new StringBuilder();
        String summary = payload.optString("summary", "").trim();
        if (!summary.isEmpty()) out.append(summary).append("\n\n");
        JSONArray metrics = payload.optJSONArray("metrics");
        if (metrics != null && metrics.length() > 0) {
            out.append("| 指标 | 数值 |\n| --- | --- |\n");
            for (int i = 0; i < metrics.length(); i++) {
                JSONObject metric = metrics.optJSONObject(i);
                if (metric == null) continue;
                String label = metric.optString("label", "").trim();
                String value = metric.optString("value", "").trim();
                String delta = metric.optString("delta", "").trim();
                if (!delta.isEmpty()) value = value + "（" + delta + "）";
                if (!label.isEmpty() || !value.isEmpty()) {
                    out.append("| ").append(label.replace("|", "/"))
                            .append(" | ").append(value.replace("|", "/")).append(" |\n");
                }
            }
            out.append('\n');
        }
        JSONArray bullets = payload.optJSONArray("bullets");
        if (bullets != null && bullets.length() > 0) {
            for (int i = 0; i < bullets.length(); i++) {
                String bullet = bullets.optString(i, "").trim();
                if (!bullet.isEmpty()) out.append("- ").append(bullet).append('\n');
            }
            out.append('\n');
        }
        JSONArray sections = payload.optJSONArray("sections");
        if (sections != null && sections.length() > 0) {
            for (int i = 0; i < sections.length(); i++) {
                JSONObject section = sections.optJSONObject(i);
                if (section == null) continue;
                String heading = section.optString("heading", "").trim();
                String body = section.optString("text", "").trim();
                if (!heading.isEmpty()) out.append("## ").append(heading).append("\n\n");
                if (!body.isEmpty()) out.append(body).append("\n\n");
            }
        }
        return out.toString().trim();
    }

    /** Agent action links embedded in Markdown, excluding fixed report actions. */
    static JSONArray extractButtons(String markdown) {
        JSONArray buttons = new JSONArray();
        if (markdown == null || markdown.isEmpty()) return buttons;
        Set<String> seen = new HashSet<>();
        Matcher matcher = ACTION_LINK.matcher(markdown);
        while (matcher.find() && buttons.length() < ReportActions.REPORT_MAX) {
            String label = matcher.group(1).trim();
            String target = matcher.group(2).trim();
            if (label.isEmpty() || target.isEmpty()) continue;
            String function = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                function = target.substring(0, q);
                query = target.substring(q + 1);
            }
            function = function.trim().toLowerCase(java.util.Locale.ROOT);
            if (!ReportActions.isAgentReportFunction(function)) continue;
            if (label.length() > 16) label = label.substring(0, 16);
            String key = function + "|" + label;
            if (!seen.add(key)) continue;
            try {
                JSONObject action = new JSONObject();
                action.put("label", label);
                action.put("function", function);
                JSONObject args = parseQuery(query);
                if (args.length() > 0) action.put("args", args);
                buttons.put(action);
            } catch (Exception ignored) {
            }
        }
        return buttons;
    }

    /** Markdown action links first; legacy payload actions are used as fallback. */
    static JSONArray buttonsFor(AgentSurface surface, String markdown) {
        JSONArray result = new JSONArray();
        Set<String> seen = new HashSet<>();
        appendButtons(result, seen, extractButtons(markdown));
        if (surface != null && surface.payload != null) {
            appendButtons(result, seen,
                    ReportActions.reportButtons(surface.payload.optJSONArray("actions")));
        }
        return result;
    }

    private static void appendButtons(JSONArray out, Set<String> seen, JSONArray source) {
        if (source == null) return;
        for (int i = 0; i < source.length() && out.length() < ReportActions.REPORT_MAX; i++) {
            JSONObject action = source.optJSONObject(i);
            if (action == null) continue;
            String function = action.optString("function", "").trim();
            String label = action.optString("label", "").trim();
            if (!ReportActions.isAgentReportFunction(function) || label.isEmpty()) continue;
            String key = function + "|" + label;
            if (!seen.add(key)) continue;
            try {
                out.put(action);
            } catch (Exception ignored) {
            }
        }
    }

    private static JSONObject parseQuery(String query) {
        JSONObject args = new JSONObject();
        if (query == null || query.isEmpty()) return args;
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                key = URLDecoder.decode(key, StandardCharsets.UTF_8.name());
                value = URLDecoder.decode(value, StandardCharsets.UTF_8.name());
                if (!key.isEmpty()) args.put(key, value);
            } catch (Exception ignored) {
            }
        }
        return args;
    }

    static String stripActionLinks(String markdown) {
        if (markdown == null || markdown.isEmpty()) return "";
        String[] lines = markdown.split("\n", -1);
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            Matcher matcher = ACTION_LINK.matcher(line);
            boolean hadAction = matcher.find();
            String cleaned = hadAction
                    ? matcher.replaceAll("").trim() : line;
            if (hadAction && cleaned.isEmpty()) continue;
            out.append(cleaned).append('\n');
        }
        return out.toString();
    }

    static String plainText(String markdown) {
        String text = stripActionLinks(markdown == null ? "" : markdown);
        text = text.replaceAll("(?s)```.*?```", " ");
        text = text.replaceAll("!\\[([^\\]]*)\\]\\([^)]*\\)", "$1");
        text = text.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
        text = text.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        text = text.replaceAll("(?m)^\\s*[-*+]\\s+\\[[ xX]\\]\\s*", "");
        text = text.replaceAll("(?m)^\\s*[-*+]\\s+", "");
        text = text.replaceAll("(?m)^\\s*\\d+[.)]\\s+", "");
        text = text.replaceAll("(?m)^\\s*>\\s?", "");
        text = text.replaceAll("(?m)^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$", "");
        text = text.replace('|', ' ');
        text = text.replaceAll("[*_`~#]+", "");
        text = text.replaceAll("[ \\t]+", " ");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    static View render(Context context, String markdown) {
        Builder builder = new Builder(context);
        builder.build(RichText.unescapeLines(markdown == null ? "" : markdown));
        return builder.root;
    }

    private static final class Builder {
        final Context context;
        final LinearLayout root;
        int h2Index;

        Builder(Context context) {
            this.context = context;
            root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(Color.TRANSPARENT);
        }

        void build(String markdown) {
            String clean = stripActionLinks(markdown);
            String[] lines = clean.replace("\r\n", "\n").replace('\r', '\n')
                    .split("\n", -1);
            int i = 0;
            while (i < lines.length) {
                String raw = lines[i];
                String line = raw.trim();
                if (line.isEmpty()) {
                    i++;
                    continue;
                }
                if (line.startsWith("```") || line.startsWith("~~~")) {
                    String fence = line.substring(0, 3);
                    StringBuilder code = new StringBuilder();
                    i++;
                    while (i < lines.length && !lines[i].trim().startsWith(fence)) {
                        if (code.length() > 0) code.append('\n');
                        code.append(lines[i]);
                        i++;
                    }
                    if (i < lines.length) i++;
                    addCodeBlock(code.toString());
                    continue;
                }
                Matcher heading = HEADING.matcher(line);
                if (heading.matches()) {
                    int level = heading.group(1).length();
                    addHeading(level, heading.group(2).trim());
                    i++;
                    continue;
                }
                if (HR.matcher(line).matches()) {
                    addHairline(dp(16), dp(16));
                    i++;
                    continue;
                }
                if (isTableLine(line)) {
                    List<String> tableLines = new ArrayList<>();
                    while (i < lines.length && isTableLine(lines[i].trim())) {
                        tableLines.add(lines[i].trim());
                        i++;
                    }
                    addTable(tableLines);
                    continue;
                }
                if (line.startsWith(">")) {
                    StringBuilder quote = new StringBuilder();
                    while (i < lines.length && lines[i].trim().startsWith(">")) {
                        String part = lines[i].trim().substring(1).trim();
                        if (quote.length() > 0 && !part.isEmpty()) quote.append(' ');
                        quote.append(part);
                        i++;
                    }
                    addQuote(quote.toString());
                    continue;
                }
                Matcher task = TASK.matcher(raw);
                if (task.matches()) {
                    addTask(task.group(1).trim().equalsIgnoreCase("x"),
                            task.group(2).trim());
                    i++;
                    continue;
                }
                Matcher ordered = ORDERED.matcher(raw);
                if (ordered.matches()) {
                    addOrdered(ordered.group(1), ordered.group(2).trim());
                    i++;
                    continue;
                }
                Matcher bullet = BULLET.matcher(raw);
                if (bullet.matches()) {
                    addBullet(bullet.group(1).trim());
                    i++;
                    continue;
                }
                StringBuilder paragraph = new StringBuilder();
                while (i < lines.length) {
                    String candidate = lines[i].trim();
                    if (candidate.isEmpty() || isBlockStart(lines[i])) break;
                    if (paragraph.length() > 0) paragraph.append(' ');
                    paragraph.append(candidate);
                    i++;
                }
                if (paragraph.length() > 0) addParagraph(paragraph.toString());
            }
        }

        private boolean isBlockStart(String raw) {
            String line = raw.trim();
            if (line.isEmpty()) return true;
            if (line.startsWith("```") || line.startsWith("~~~")) return true;
            if (line.startsWith(">") || isTableLine(line)) return true;
            if (HR.matcher(line).matches()) return true;
            if (HEADING.matcher(line).matches()) return true;
            if (TASK.matcher(raw).matches() || BULLET.matcher(raw).matches()
                    || ORDERED.matcher(raw).matches()) return true;
            return false;
        }

        private boolean isTableLine(String line) {
            if (line == null) return false;
            String t = line.trim();
            return t.startsWith("|") && t.length() > 1;
        }

        private void addHeading(int level, String text) {
            if (level == 1) {
                TextView view = textView(text, 37f, color(R.color.report_ink), true);
                view.setLetterSpacing(-0.03f);
                view.setLineSpacing(0f, 1.08f);
                LinearLayout.LayoutParams lp = wrap();
                lp.bottomMargin = dp(7);
                root.addView(view, lp);
            } else if (level == 2) {
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                View dot = new View(context);
                dot.setBackground(oval(h2Color()));
                LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(8), dp(8));
                dotParams.setMarginEnd(dp(8));
                row.addView(dot, dotParams);
                TextView view = textView(text, 18.5f, color(R.color.report_ink), true);
                view.setLetterSpacing(-0.01f);
                row.addView(view, new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout.LayoutParams lp = wrap();
                lp.topMargin = dp(24);
                lp.bottomMargin = dp(10);
                root.addView(row, lp);
                h2Index++;
            } else {
                TextView view = textView(text, 16f, color(R.color.report_ink), true);
                LinearLayout.LayoutParams lp = wrap();
                lp.topMargin = dp(17);
                lp.bottomMargin = dp(7);
                root.addView(view, lp);
            }
        }

        private int h2Color() {
            int[] colors = {R.color.macaron_peach, R.color.macaron_pistachio,
                    R.color.macaron_lavender};
            return color(colors[h2Index % colors.length]);
        }

        private void addParagraph(String text) {
            TextView view = textView(text, 18f, color(R.color.report_ink_soft), false);
            view.setLineSpacing(0f, 1.48f);
            LinearLayout.LayoutParams lp = wrap();
            lp.bottomMargin = dp(14);
            root.addView(view, lp);
        }

        private void addBullet(String text) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            View dot = new View(context);
            dot.setBackground(oval(color(R.color.macaron_lavender)));
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(6), dp(6));
            dotParams.topMargin = dp(9);
            dotParams.setMarginEnd(dp(9));
            row.addView(dot, dotParams);
            TextView view = textView(text, 17f, color(R.color.report_ink_soft), false);
            view.setLineSpacing(0f, 1.42f);
            row.addView(view, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams lp = wrap();
            lp.topMargin = dp(7);
            lp.bottomMargin = dp(7);
            root.addView(row, lp);
        }

        private void addOrdered(String number, String text) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            TextView num = textView(number + ".", 15f, color(R.color.report_muted), true);
            num.setWidth(dp(28));
            row.addView(num);
            TextView view = textView(text, 17f, color(R.color.report_ink_soft), false);
            view.setLineSpacing(0f, 1.42f);
            row.addView(view, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams lp = wrap();
            lp.topMargin = dp(7);
            lp.bottomMargin = dp(7);
            root.addView(row, lp);
        }

        private void addTask(boolean checked, String text) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            TextView box = new TextView(context);
            box.setText(checked ? "✓" : "");
            box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            box.setTypeface(Fonts.bold());
            box.setTextColor(color(R.color.cream));
            box.setGravity(Gravity.CENTER);
            box.setIncludeFontPadding(false);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(2.5f));
            if (checked) {
                bg.setColor(color(R.color.report_ink));
                bg.setStroke(dp(1), color(R.color.report_ink));
            } else {
                bg.setColor(Color.TRANSPARENT);
                bg.setStroke(dp(1), 0xFFB9A796);
            }
            box.setBackground(bg);
            LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(dp(19), dp(19));
            boxParams.topMargin = dp(3);
            boxParams.setMarginEnd(dp(9));
            row.addView(box, boxParams);
            TextView view = textView(text, 17f, color(R.color.report_ink_soft), false);
            view.setLineSpacing(0f, 1.42f);
            row.addView(view, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams lp = wrap();
            lp.topMargin = dp(7);
            lp.bottomMargin = dp(7);
            root.addView(row, lp);
        }

        private void addQuote(String text) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            View bar = new View(context);
            bar.setBackgroundColor(color(R.color.macaron_peach));
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(dp(3),
                    LinearLayout.LayoutParams.MATCH_PARENT);
            row.addView(bar, barParams);
            TextView view = textView(text, 16f, color(R.color.ink_soft), false);
            view.setLineSpacing(0f, 1.45f);
            LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            textParams.setMarginStart(dp(13));
            row.addView(view, textParams);
            LinearLayout.LayoutParams lp = wrap();
            lp.topMargin = dp(16);
            lp.bottomMargin = dp(14);
            root.addView(row, lp);
        }

        private void addCodeBlock(String code) {
            HorizontalScrollView scroll = new HorizontalScrollView(context);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            TextView view = new TextView(context);
            view.setText(code == null ? "" : code);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            view.setTypeface(Fonts.regular());
            view.setTextColor(color(R.color.report_ink_soft));
            view.setIncludeFontPadding(false);
            view.setLineSpacing(0f, 1.4f);
            view.setPadding(dp(12), dp(12), dp(12), dp(12));
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(2.5f));
            bg.setColor(color(R.color.report_paper));
            bg.setStroke(dp(1), color(R.color.report_line));
            view.setBackground(bg);
            scroll.addView(view, new HorizontalScrollView.LayoutParams(
                    HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                    HorizontalScrollView.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams lp = wrap();
            lp.topMargin = dp(10);
            lp.bottomMargin = dp(12);
            root.addView(scroll, lp);
        }

        private void addTable(List<String> tableLines) {
            if (tableLines.isEmpty()) return;
            List<String[]> rows = new ArrayList<>();
            int headerIndex = -1;
            for (String line : tableLines) {
                if (TABLE_SEPARATOR.matcher(line).matches()) {
                    if (rows.size() == 1) headerIndex = 0;
                    continue;
                }
                rows.add(splitCells(line));
            }
            if (rows.isEmpty()) return;
            int cols = 0;
            for (String[] row : rows) cols = Math.max(cols, row.length);
            if (cols == 0) return;
            for (int r = 0; r < rows.size(); r++) {
                if (r > 0) addHairline(0, 0);
                String[] cells = rows.get(r);
                boolean isHeader = headerIndex == 0 && r == 0;
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, dp(10), 0, dp(10));
                if (cols == 2 && headerIndex < 0) {
                    TextView label = textView(cell(cells, 0), 14.5f,
                            color(R.color.report_muted), true);
                    label.setLayoutParams(new LinearLayout.LayoutParams(dp(90),
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                    row.addView(label);
                    TextView value = textView(cell(cells, 1), 16f,
                            color(R.color.report_ink), true);
                    value.setLineSpacing(0f, 1.4f);
                    row.addView(value, new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                } else {
                    for (int c = 0; c < cols; c++) {
                        TextView cell = textView(cell(cells, c), 16f,
                                color(isHeader ? R.color.report_muted : R.color.report_ink),
                                isHeader || c == 0);
                        cell.setLineSpacing(0f, 1.4f);
                        LinearLayout.LayoutParams cellParams = new LinearLayout.LayoutParams(
                                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                        if (c > 0) cellParams.setMarginStart(dp(12));
                        row.addView(cell, cellParams);
                    }
                }
                root.addView(row, wrap());
            }
            View gap = new View(context);
            root.addView(gap, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(5)));
        }

        private String cell(String[] cells, int index) {
            return index < cells.length ? cells[index] : "";
        }

        private String[] splitCells(String line) {
            String t = line.trim();
            if (t.startsWith("|")) t = t.substring(1);
            if (t.endsWith("|")) t = t.substring(0, t.length() - 1);
            String[] parts = t.split("\\|", -1);
            for (int i = 0; i < parts.length; i++) parts[i] = parts[i].trim();
            return parts;
        }

        private void addHairline(int top, int bottom) {
            View line = new View(context);
            line.setBackgroundColor(color(R.color.report_line));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
            lp.topMargin = top;
            lp.bottomMargin = bottom;
            root.addView(line, lp);
        }

        private TextView textView(String markdown, float sizeSp, int color, boolean bold) {
            TextView view = new TextView(context);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
            view.setTypeface(bold ? Fonts.bold() : Fonts.regular());
            view.setTextColor(color);
            view.setIncludeFontPadding(false);
            boolean[] hasLink = new boolean[]{false};
            SpannableStringBuilder spans = inline(markdown == null ? "" : markdown,
                    color, hasLink);
            view.setText(spans);
            if (hasLink[0]) {
                view.setMovementMethod(LinkMovementMethod.getInstance());
                view.setHighlightColor(Color.TRANSPARENT);
            }
            return view;
        }

        private SpannableStringBuilder inline(String text, int baseColor,
                                              boolean[] hasLink) {
            SpannableStringBuilder out = new SpannableStringBuilder();
            int i = 0;
            int len = text.length();
            while (i < len) {
                char c = text.charAt(i);
                if (c == '\\' && i + 1 < len) {
                    out.append(text.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (c == '`') {
                    int end = text.indexOf('`', i + 1);
                    if (end > i) {
                        int start = out.length();
                        out.append(text.substring(i + 1, end));
                        out.setSpan(new BackgroundColorSpan(color(R.color.macaron_mint_soft)),
                                start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new ForegroundColorSpan(0xFF446B48),
                                start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new TypefaceSpan(Fonts.regular()),
                                start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = end + 1;
                        continue;
                    }
                }
                if (text.startsWith("**", i)) {
                    int end = text.indexOf("**", i + 2);
                    if (end > i + 2) {
                        SpannableStringBuilder inner = inline(
                                text.substring(i + 2, end), baseColor, hasLink);
                        int start = out.length();
                        out.append(inner);
                        out.setSpan(new TypefaceSpan(Fonts.bold()), start, out.length(),
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = end + 2;
                        continue;
                    }
                }
                if (text.startsWith("~~", i)) {
                    int end = text.indexOf("~~", i + 2);
                    if (end > i + 2) {
                        int start = out.length();
                        out.append(text.substring(i + 2, end));
                        out.setSpan(new StrikethroughSpan(), start, out.length(),
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = end + 2;
                        continue;
                    }
                }
                if (c == '[') {
                    int close = text.indexOf(']', i + 1);
                    if (close > i && close + 1 < len && text.charAt(close + 1) == '(') {
                        int endParen = text.indexOf(')', close + 2);
                        if (endParen > close) {
                            String label = text.substring(i + 1, close);
                            String url = text.substring(close + 2, endParen).trim();
                            int start = out.length();
                            out.append(label);
                            if (url.startsWith("http://") || url.startsWith("https://")) {
                                out.setSpan(new LinkSpan(url, baseColor),
                                        start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                                hasLink[0] = true;
                            }
                            i = endParen + 1;
                            continue;
                        }
                    }
                }
                if (c == '*' || c == '_') {
                    int end = text.indexOf(c, i + 1);
                    if (end > i + 1 && end + 1 < len
                            && !Character.isWhitespace(text.charAt(i + 1))) {
                        int start = out.length();
                        out.append(text.substring(i + 1, end));
                        out.setSpan(new StyleSpan(Typeface.ITALIC), start, out.length(),
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = end + 1;
                        continue;
                    }
                }
                out.append(c);
                i++;
            }
            return out;
        }

        private LinearLayout.LayoutParams wrap() {
            return new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
        }

        private GradientDrawable oval(int fill) {
            GradientDrawable drawable = new GradientDrawable();
            drawable.setShape(GradientDrawable.OVAL);
            drawable.setColor(fill);
            return drawable;
        }

        private int color(int res) {
            return context.getColor(res);
        }

        private int dp(float value) {
            return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                    value, context.getResources().getDisplayMetrics()));
        }
    }

    private static final class LinkSpan extends ClickableSpan {
        private final String url;
        private final int color;

        LinkSpan(String url, int color) {
            this.url = url;
            this.color = color;
        }

        @Override
        public void onClick(@NonNull View widget) {
            try {
                widget.getContext().startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        }

        @Override
        public void updateDrawState(@NonNull TextPaint ds) {
            ds.setColor(color);
            ds.setUnderlineText(true);
        }
    }
}
