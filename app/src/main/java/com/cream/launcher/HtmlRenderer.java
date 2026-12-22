package com.cream.launcher;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders agent-provided HTML in a sandboxed WebView: inline CSS / SVG / JS
 * and data URLs work, while file/content/network access is blocked and
 * navigation away from the generated document is suppressed.
 *
 * Embedded previews (reports or home/inline HTML cards) are non-interactive
 * snapshots with a flat bottom-right "全屏浏览" button; the full-screen view
 * is the interactive WebView.
 */
final class HtmlRenderer {
    private HtmlRenderer() {
    }

    static View create(Activity activity, String rawHtml, int heightPx,
                       boolean fullPage, Runnable onOpen) {
        if (fullPage) {
            FrameLayout frame = new FrameLayout(activity);
            frame.setBackgroundColor(Color.TRANSPARENT);
            WebView web = buildWeb(activity, rawHtml, true);
            frame.addView(web, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (heightPx > 0) frame.setMinimumHeight(heightPx);
            return frame;
        }

        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(Color.TRANSPARENT);

        FrameLayout viewport = new FrameLayout(activity);
        viewport.setBackgroundColor(Color.TRANSPARENT);
        WebView web = buildWeb(activity, rawHtml, false);
        viewport.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Preview is static: touches on the HTML area do not interact with
        // the page; only the full-screen button below switches views.
        View shield = new View(activity);
        shield.setClickable(true);
        shield.setFocusable(false);
        shield.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        shield.setOnTouchListener((v, event) -> true);
        viewport.addView(shield, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        column.addView(viewport, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (onOpen != null) {
            LinearLayout footer = new LinearLayout(activity);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            footer.setPadding(0, dp(activity, 7), 0, 0);

            int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int buttonWidth = Math.min(dp(activity, 210), Math.round(screenWidth * 0.6f));
            int buttonHeight = dp(activity, 38);

            TextView button = new TextView(activity);
            button.setText("全屏浏览");
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            button.setTypeface(Fonts.bold());
            button.setLetterSpacing(0.1f);
            button.setTextColor(activity.getColor(R.color.cream));
            button.setBackgroundResource(R.drawable.agent_control_stop_bg);
            button.setGravity(Gravity.CENTER);
            button.setIncludeFontPadding(false);
            button.setSingleLine(true);
            button.setClickable(true);
            button.setFocusable(true);
            button.setElevation(0f);
            if (Build.VERSION.SDK_INT >= 21) button.setStateListAnimator(null);
            button.setOnClickListener(view -> onOpen.run());
            PressMotion.attach(button);
            footer.addView(button, new LinearLayout.LayoutParams(buttonWidth, buttonHeight));
            column.addView(footer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (heightPx > 0) column.setMinimumHeight(heightPx);
        return column;
    }

    private static WebView buildWeb(Activity activity, String rawHtml, boolean fullPage) {
        WebView web = new WebView(activity);
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setDatabaseEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        if (Build.VERSION.SDK_INT >= 21) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }
        });
        web.loadDataWithBaseURL(null, document(rawHtml, fullPage), "text/html", "utf-8", null);
        return web;
    }

    private static String document(String raw, boolean fullPage) {
        String html = raw == null ? "" : raw.trim();
        String lower = html.toLowerCase(Locale.ROOT);
        if (lower.contains("<html") || lower.contains("<!doctype")) {
            return fullPage ? ensureCoverViewport(html) : html;
        }
        return "<!doctype html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1"
                + (fullPage ? ", viewport-fit=cover" : "")
                + "\">"
                + "<style>html,body{margin:0;padding:0;background:transparent;"
                + "color:#1c1a17;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',"
                + "Roboto,sans-serif;} *{box-sizing:border-box;}</style>"
                + "</head><body>" + html + "</body></html>";
    }

    private static final Pattern META_TAG =
            Pattern.compile("<meta\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern VIEWPORT_NAME =
            Pattern.compile("name\\s*=\\s*([\"']?)viewport\\1", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTENT_ATTR =
            Pattern.compile("content\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern VIEWPORT_FIT =
            Pattern.compile("viewport-fit\\s*=\\s*[^,\\s;]+", Pattern.CASE_INSENSITIVE);
    private static final String COVER_META =
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, "
                    + "viewport-fit=cover\">";

    /**
     * Full-screen HTML must paint into the display-cutout area as well; without
     * viewport-fit=cover Android WebView can inset the page and leave a strip.
     */
    private static String ensureCoverViewport(String html) {
        if (html.toLowerCase(Locale.ROOT).contains("viewport-fit=cover")) return html;
        Matcher meta = META_TAG.matcher(html);
        while (meta.find()) {
            String tag = meta.group();
            if (!VIEWPORT_NAME.matcher(tag).find()) continue;
            Matcher content = CONTENT_ATTR.matcher(tag);
            if (!content.find()) continue;
            String value = content.group(1) != null ? content.group(1)
                    : content.group(2) != null ? content.group(2) : content.group(3);
            if (value == null) value = "";
            String updated = VIEWPORT_FIT.matcher(value).find()
                    ? VIEWPORT_FIT.matcher(value).replaceFirst("viewport-fit=cover")
                    : (value.trim().isEmpty() ? "viewport-fit=cover"
                    : value.trim() + ", viewport-fit=cover");
            String patched = tag.substring(0, content.start())
                    + "content=\"" + updated.replace("\"", "&quot;") + "\""
                    + tag.substring(content.end());
            return html.substring(0, meta.start()) + patched + html.substring(meta.end());
        }
        String low = html.toLowerCase(Locale.ROOT);
        int headEnd = low.indexOf("</head>");
        if (headEnd >= 0) {
            return html.substring(0, headEnd) + COVER_META + html.substring(headEnd);
        }
        int headStart = low.indexOf("<head");
        if (headStart >= 0) {
            int close = html.indexOf('>', headStart);
            if (close >= 0) {
                return html.substring(0, close + 1) + COVER_META + html.substring(close + 1);
            }
        }
        return COVER_META + html;
    }

    private static int dp(Activity activity, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, activity.getResources().getDisplayMetrics()));
    }
}
