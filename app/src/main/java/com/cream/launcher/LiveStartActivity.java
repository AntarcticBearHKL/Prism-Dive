package com.cream.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Invisible launch gateway for a real-time PRISM DIVE session. It asks only
 * for optional microphone permission (if not granted), then starts
 * {@link LiveSessionService} directly through the accessibility screenshot
 * stream. No MediaProjection consent dialog, no single-app chooser and no
 * system chime are shown. It also hosts the small "enter Live Provider key"
 * dialog when no key has been configured yet, so real-time setup never
 * depends on changing the normal LLM or AR provider selection.
 */
public final class LiveStartActivity extends Activity {
    private static final String TAG = "PrismLiveStart";
    private static final int REQ_PERMISSIONS = 4101;
    private static final String EXTRA_CONFIGURE_ONLY = "configure_only";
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

    private TextView statusView;
    private boolean configureOnly;
    private boolean launchedLive;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int finishPollAttempt;
    private final Runnable finishPoll = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            finishPollAttempt++;
            if (LiveAgentSession.isSessionActive() || finishPollAttempt >= 24) {
                mainHandler.postDelayed(LiveStartActivity.this::finish,
                        LiveAgentSession.isSessionActive() ? 70L : 0L);
                return;
            }
            mainHandler.postDelayed(this, 30L);
        }
    };

    static void start(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, LiveStartActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            context.startActivity(intent);
        } catch (Throwable error) {
            Toast.makeText(context, "无法启动实时接管", Toast.LENGTH_SHORT).show();
        }
    }

    static void openConfig(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, LiveStartActivity.class);
            intent.putExtra(EXTRA_CONFIGURE_ONLY, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            context.startActivity(intent);
        } catch (Throwable error) {
            Toast.makeText(context, "无法打开 Key 设置", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureOnly = getIntent() != null && getIntent().getBooleanExtra(EXTRA_CONFIGURE_ONLY, false);
        Window window = getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setDecorFitsSystemWindows(false);
        try {
            window.setNavigationBarContrastEnforced(false);
        } catch (Throwable ignored) {
        }

        if (LiveAgentSession.isSessionActive() && !configureOnly) {
            Toast.makeText(this, "实时接管已经在运行", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (configureOnly || !LiveAgentConfig.hasKey(this)) {
            showConfigPage();
            showKeyDialog(!configureOnly);
            return;
        }
        // Normal start is completely invisible: only transparent window flags,
        // no content view, so tapping the bubble goes straight into live mode.
        proceedToPermissions();
    }

    private void showConfigPage() {
        setContentView(R.layout.live_start_page);
        statusView = findViewById(R.id.live_start_status);
        if (Build.VERSION.SDK_INT >= 30) {
            ViewCompatInsets.apply(findViewById(android.R.id.content));
        }
    }

    private static final class ViewCompatInsets {
        static void apply(android.view.View view) {
            if (view == null) return;
            view.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(0, bars.top, 0, bars.bottom);
                return WindowInsets.CONSUMED;
            });
            view.requestApplyInsets();
        }
    }

    private void showKeyDialog(boolean continueToLive) {
        final EditText input = new EditText(this);
        input.setHint("AQ.… 或 AIza…");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTextSize(14f);
        input.setTextColor(getColor(R.color.ink));
        input.setHintTextColor(getColor(R.color.faint));
        LiveAgentConfig.Config current = LiveAgentConfig.resolve(this);
        if (current.hasKey()) input.setText(current.apiKey);
        FrameLayout box = new FrameLayout(this);
        int pad = dp(20);
        box.setPadding(pad, dp(6), pad, 0);
        box.addView(input, new FrameLayout.LayoutParams(-1, -2));

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(continueToLive ? "连接 Live Provider" : "Live Provider Key")
                .setMessage("悬浮窗 Live 使用 设置 → Live Provider 的模型（默认 Google Gemini / AI Studio）。粘贴 API Key，仅保存在本机。")
                .setView(box)
                .setPositiveButton(continueToLive ? "保存并启动" : "保存", (dialog, which) -> {
                    String key = input.getText() == null ? "" : input.getText().toString().trim();
                    if (key.isEmpty()) {
                        Toast.makeText(this, "Key 不能为空", Toast.LENGTH_SHORT).show();
                        finish();
                        return;
                    }
                    LiveAgentConfig.saveKey(this, key);
                    LiveAgentSession.reloadConfigFromPrefs();
                    if (!continueToLive) {
                        Toast.makeText(this, "已保存到 Live Provider，实时接管将使用其中的模型", Toast.LENGTH_SHORT).show();
                        finish();
                    } else {
                        if (statusView != null) {
                            statusView.setText("Key 已保存。正在直接开启实时接管…\n画面只在内存中实时分析，不会保存。");
                        }
                        proceedToPermissions();
                    }
                })
                .setNegativeButton("取消", (dialog, which) -> finish());
        AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnCancelListener(d -> finish());
        dialog.setOnShowListener(d -> {
            if (input.length() > 0) input.setSelection(input.length());
            input.requestFocus();
        });
        dialog.show();
        try {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getColor(R.color.accent));
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(getColor(R.color.ink_soft));
        } catch (Throwable ignored) {
        }
    }

    private void proceedToPermissions() {
        List<String> missing = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMISSIONS);
        } else {
            startLiveNow();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            // Voice is optional: if mic is denied we continue in text + annotation mode.
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "未授权麦克风，将以文字和触摸模式运行", Toast.LENGTH_SHORT).show();
            }
            startLiveNow();
        }
    }

    private void startLiveNow() {
        if (launchedLive) return;
        launchedLive = true;
        if (CreamAccessibilityService.get() == null) {
            Toast.makeText(this, "请先开启棱跃无障碍服务，再点悬浮球", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable ignored) {
            }
            finish();
            return;
        }
        LiveSessionService.startAccessibility(this);
        // Keep this Activity resumed only until the foreground service has
        // promoted itself and the session is active (while-in-use microphone
        // requirement on Android 14+), then close immediately instead of
        // blocking the screen for a fixed 520ms.
        finishPollAttempt = 0;
        mainHandler.removeCallbacks(finishPoll);
        mainHandler.postDelayed(finishPoll, 30L);
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(finishPoll);
        AgentLauncherOverlay.onOwnUiHidden();
        LiveHudOverlay.onOwnActivityClosed();
        super.onDestroy();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
