package com.cream.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

/**
 * Full-screen container for the reference Provider settings page (models /
 * connection / debug / catalog add flow) served by the local ProviderServer.
 * The page persists its state through /api/state into ProviderStore, which
 * every in-app LLM call reads.
 */
public final class ProviderSettingsActivity extends Activity {
    private static final int PAGE_BG_LIGHT = 0xFFF4F4F3;
    private static final int PAGE_BG_DARK = 0xFF111211;
    static final String EXTRA_MODE = "provider_mode";
    private static volatile boolean showing;

    static boolean isShowing() {
        return showing;
    }

    @Override
    protected void onResume() {
        super.onResume();
        showing = true;
    }

    @Override
    protected void onPause() {
        showing = false;
        super.onPause();
    }

    private WebView webView;

    static void open(Context context) {
        open(context, ProviderStore.MODE_LLM);
    }

    static void open(Context context, String mode) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, ProviderSettingsActivity.class);
            intent.putExtra(EXTRA_MODE, ProviderStore.normalizeMode(mode));
            if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ProviderStore.init(getApplicationContext());
        final String mode = ProviderStore.normalizeMode(
                getIntent() == null ? null : getIntent().getStringExtra(EXTRA_MODE));
        setTitle(ProviderStore.MODE_AR.equals(mode) ? "AR Provider"
                : (ProviderStore.MODE_LIVE.equals(mode) ? "Live Provider" : "LLM Provider"));
        int pageBg = PAGE_BG_LIGHT;
        getWindow().setBackgroundDrawable(new ColorDrawable(pageBg));

        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(pageBg);
        if (Build.VERSION.SDK_INT >= 20) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int top = 0;
                    int bottom = 0;
                    if (Build.VERSION.SDK_INT >= 30) {
                        Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                        top = bars.top;
                        bottom = bars.bottom;
                    } else {
                        top = insets.getSystemWindowInsetTop();
                        bottom = insets.getSystemWindowInsetBottom();
                    }
                    v.setPadding(0, top, 0, bottom);
                    if (Build.VERSION.SDK_INT >= 30) {
                        return WindowInsets.CONSUMED;
                    }
                    return insets.consumeSystemWindowInsets();
                }
            });
        }

        webView = new WebView(this);
        webView.setBackgroundColor(pageBg);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setTextZoom(100);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        try {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        } catch (Throwable ignored) {
        }
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUri(request == null ? null : request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUri(url == null ? null : Uri.parse(url));
            }

            private boolean handleUri(Uri uri) {
                if (uri == null) return false;
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    if ("127.0.0.1".equals(host) || "localhost".equals(host)) return false;
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
                return true;
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        root.addView(webView, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        applySystemBars();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String url = ProviderServer.ensureStarted(getApplicationContext(), mode) + "/index.html";
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing() && !isDestroyed() && webView != null) {
                                webView.loadUrl(url);
                            }
                        }
                    });
                } catch (Throwable error) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing()) {
                                Toast.makeText(ProviderSettingsActivity.this,
                                    "无法启动本地模型设置服务", Toast.LENGTH_LONG).show();
                                finish();
                            }
                        }
                    });
                }
            }
        }, "bibiagent-provider-open").start();
    }

    private void applySystemBars() {
        try {
            Window window = getWindow();
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(light, light);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.removeAllViews();
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        AgentLauncherOverlay.onOwnUiHidden();
        LiveHudOverlay.onOwnActivityClosed();
        super.onDestroy();
    }
}
