package com.cream.launcher;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.SubscriptSpan;
import android.text.style.SuperscriptSpan;
import android.util.TypedValue;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.Markwon;
import io.noties.markwon.MarkwonConfiguration;
import io.noties.markwon.core.MarkwonTheme;
import io.noties.markwon.ext.latex.JLatexMathPlugin;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.ext.tables.TableAwareMovementMethod;
import io.noties.markwon.ext.tables.TablePlugin;
import io.noties.markwon.ext.tasklist.TaskListPlugin;
import io.noties.markwon.html.HtmlPlugin;
import io.noties.markwon.image.AsyncDrawable;
import io.noties.markwon.image.AsyncDrawableScheduler;
import io.noties.markwon.image.ImageSizeResolverDef;
import io.noties.markwon.image.ImagesPlugin;
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin;
import io.noties.markwon.linkify.LinkifyPlugin;
import io.noties.markwon.movement.MovementMethodPlugin;
import io.noties.markwon.simple.ext.SimpleExtPlugin;

/** Shared Markwon renderer for every piece of assistant output. */
final class MarkdownRenderer {

    private static Markwon markwon;

    private MarkdownRenderer() {
    }

    static void setMarkdown(TextView view, String markdown) {
        if (view == null) return;
        instance(view.getContext()).setMarkdown(view, normalize(markdown));
    }

    /** Rendered spans, for combining with a non-Markdown title. */
    static Spanned render(Context context, String markdown) {
        return instance(context).toMarkdown(normalize(markdown));
    }

    /** Applies a pre-built span tree through Markwon's plugin hooks. */
    static void setParsed(TextView view, Spanned text) {
        if (view == null) return;
        instance(view.getContext()).setParsedMarkdown(view, text);
    }

    private static String normalize(String markdown) {
        if (markdown == null || markdown.isEmpty()) return "";
        return normalizeCjkBold(normalizeInlineMath(unescapeLines(markdown)));
    }

    /**
     * Tool arguments sometimes carry double-escaped newlines, which would
     * otherwise be printed as a literal "\n". Restore them outside fenced
     * code so code samples keep their backslashes.
     */
    private static String unescapeLines(String markdown) {
        if (markdown.indexOf("\\n") < 0 && markdown.indexOf("\\r") < 0) {
            return markdown;
        }
        String[] lines = markdown.split("\n", -1);
        StringBuilder out = new StringBuilder(markdown.length() + 32);
        boolean fenced = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                fenced = !fenced;
                out.append(line);
            } else if (fenced) {
                out.append(line);
            } else {
                out.append(RichText.unescapeLines(line));
            }
            if (i < lines.length - 1) out.append('\n');
        }
        return out.toString();
    }

    /** Converts MathJax-style single-dollar inline math to Markwon's $$ form. */
    private static String normalizeInlineMath(String markdown) {
        String[] lines = markdown.split("\n", -1);
        StringBuilder out = new StringBuilder(markdown.length());
        boolean fenced = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.trim().startsWith("```")) {
                fenced = !fenced;
                out.append(line);
            } else if (fenced) {
                out.append(line);
            } else {
                String[] parts = line.split("`", -1);
                for (int p = 0; p < parts.length; p++) {
                    if ((p & 1) == 1) {
                        out.append('`').append(parts[p]).append('`');
                    } else {
                        out.append(rewriteInlineMath(parts[p]));
                    }
                }
            }
            if (i < lines.length - 1) out.append('\n');
        }
        return out.toString();
    }

    private static final Pattern INLINE_MATH =
            Pattern.compile("(?<![\\\\$])\\$(?!\\$)([^$\\n]+?)\\$(?!\\$)");

    private static String rewriteInlineMath(String text) {
        Matcher matcher = INLINE_MATH.matcher(text);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String body = matcher.group(1);
            if (looksLikeMath(body)) {
                matcher.appendReplacement(out,
                        Matcher.quoteReplacement("$$" + body + "$$"));
            } else {
                matcher.appendReplacement(out,
                        Matcher.quoteReplacement(matcher.group()));
            }
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static boolean looksLikeMath(String body) {
        return body.indexOf('^') >= 0 || body.indexOf('_') >= 0
                || body.indexOf('\\') >= 0 || body.indexOf('=') >= 0
                || body.indexOf('{') >= 0 || body.indexOf('}') >= 0;
    }

    /**
     * CommonMark will not close ** when the bold text ends with CJK
     * punctuation and the next character is CJK. A space after the closing
     * marker is enough to make it parse without changing the reading order.
     */
    private static String normalizeCjkBold(String markdown) {
        if (markdown == null || markdown.isEmpty()) return "";
        return markdown
                .replaceAll("(\\*\\*)([^*\\n]*?[）】」』，。！？；：、,.!?;:])"
                                + "(\\*\\*)(?=[\\u4e00-\\u9fff])", "$1$2$3 ")
                .replaceAll("(__)([^_\\n]*?[）】」』，。！？；：、,.!?;:])"
                                + "(__)(?=[\\u4e00-\\u9fff])", "$1$2$3 ");
    }

    private static synchronized Markwon instance(Context context) {
        if (markwon != null) return markwon;
        Context app = context.getApplicationContext();
        int accent = app.getColor(R.color.accent);
        int ink = app.getColor(R.color.ink);
        int inkSoft = app.getColor(R.color.ink_soft);
        int line = app.getColor(R.color.line);
        int chip = app.getColor(R.color.agent_chip_bg);
        int odd = app.getColor(R.color.cream_sheet);
        int even = app.getColor(R.color.cream);

        markwon = Markwon.builder(app)
                .usePlugin(MarkwonInlineParserPlugin.create())
                .usePlugin(StrikethroughPlugin.create())
                .usePlugin(SimpleExtPlugin.create(plugin -> {
                    plugin.addExtension(1, '~',
                            (configuration, props) -> new SubscriptSpan());
                    plugin.addExtension(1, '^',
                            (configuration, props) -> new SuperscriptSpan());
                    plugin.addExtension(2, '=',
                            (configuration, props) ->
                                    new BackgroundColorSpan(0x33D95F3D));
                }))
                .usePlugin(JLatexMathPlugin.create(sp(app, 17f), builder -> {
                    builder.inlinesEnabled(true);
                    builder.theme().textColor(ink);
                }))
                .usePlugin(TablePlugin.create(builder -> {
                    builder.tableBorderColor(line);
                    builder.tableBorderWidth(dp(app, 1));
                    builder.tableCellPadding(dp(app, 6));
                    builder.tableHeaderRowBackgroundColor(chip);
                    builder.tableOddRowBackgroundColor(odd);
                    builder.tableEvenRowBackgroundColor(even);
                }))
                .usePlugin(TaskListPlugin.create(app))
                .usePlugin(HtmlPlugin.create())
                .usePlugin(LinkifyPlugin.create())
                .usePlugin(ImagesPlugin.create())
                .usePlugin(MovementMethodPlugin.create(TableAwareMovementMethod.create()))
                .usePlugin(new AbstractMarkwonPlugin() {
                    @Override
                    public void configureTheme(@NonNull MarkwonTheme.Builder builder) {
                        builder
                                .linkColor(accent)
                                .isLinkUnderlined(false)
                                .blockMargin(dp(app, 14))
                                .blockQuoteWidth(dp(app, 3))
                                .blockQuoteColor(accent)
                                .listItemColor(accent)
                                .bulletWidth(dp(app, 10))
                                .codeTextColor(accent)
                                .codeBackgroundColor(chip)
                                .codeBlockTextColor(inkSoft)
                                .codeBlockBackgroundColor(chip)
                                .codeBlockMargin(dp(app, 10))
                                .codeTypeface(Fonts.regular())
                                .codeBlockTypeface(Fonts.regular())
                                .codeTextSize(sp(app, 14))
                                .codeBlockTextSize(sp(app, 14))
                                .headingBreakHeight(dp(app, 1))
                                .headingBreakColor(line)
                                .headingTypeface(Fonts.bold())
                                .headingTextSizeMultipliers(new float[]{
                                        1.45f, 1.3f, 1.16f, 1.06f, 1f, 0.92f})
                                .thematicBreakColor(line)
                                .thematicBreakHeight(dp(app, 1));
                    }

                    @Override
                    public void configureConfiguration(
                            @NonNull MarkwonConfiguration.Builder builder) {
                        builder.imageSizeResolver(new FitWidthImageSizeResolver());
                    }

                    @Override
                    public void beforeSetText(@NonNull TextView textView,
                                              @NonNull Spanned markdown) {
                        AsyncDrawableScheduler.unschedule(textView);
                    }

                    @Override
                    public void afterSetText(@NonNull TextView textView) {
                        AsyncDrawableScheduler.schedule(textView);
                    }
                })
                .build();
        return markwon;
    }

    /** Keeps a remote image inside the body column instead of overflowing it. */
    private static final class FitWidthImageSizeResolver extends ImageSizeResolverDef {
        @NonNull
        @Override
        public Rect resolveImageSize(@NonNull AsyncDrawable drawable) {
            Rect rect = super.resolveImageSize(drawable);
            int maxWidth = drawable.getLastKnownCanvasWidth();
            int width = rect.width();
            if (maxWidth > 0 && width > maxWidth) {
                float scale = maxWidth / (float) width;
                rect.right = rect.left + maxWidth;
                rect.bottom = rect.top + Math.max(1, Math.round(rect.height() * scale));
            }
            return rect;
        }
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    private static int sp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                context.getResources().getDisplayMetrics()));
    }
}
