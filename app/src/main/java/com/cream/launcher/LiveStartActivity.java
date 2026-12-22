package com.cream.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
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
 * User-visible gateway for starting a real-time PRISM DIVE session. It asks
 * for microphone permission, then Android's MediaProjection consent dialog,
 * and hands the one-shot projection token to {@link LiveSessionService}.
 * It also hosts the small "enter OpenCode Go key" dialog when no key has been
 * configured yet, so real-time setup never depends on changing the normal LLM
 * provider selection.
 */
public final class LiveStartActivity extends Activity {
    private static final String TAG = "PrismLiveStart";
    private static final int REQ_PERMISSIONS = 4101;
    private static final int REQ_PROJECTION = 4102;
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
    private boolean movedPastKeyDialog;
    private boolean launchedProjection;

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
        setContentView(R.layout.live_start_page);
        statusView = findViewById(R.id.live_start_status);
        if (Build.VERSION.SDK_INT >= 30) {
            ViewCompatInsets.apply(findViewById(android.R.id.content));
        }

        if (LiveAgentSession.isSessionActive() && !configureOnly) {
            Toast.makeText(this, "实时接管已经在运行", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (configureOnly || !LiveAgentConfig.hasKey(this)) {
            showKeyDialog(!configureOnly);
            return;
        }
        movedPastKeyDialog = true;
        proceedToPermissions();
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
        input.setHint("oc_sk_…");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTextSize(14f);
        input.setTextColor(getColor(R.color.ink));
        input.setHintTextColor(getColor(R.color.faint));
        LiveAgentConfig.Config current = LiveAgentConfig.resolve(this);
        if (current.available()) input.setText(current.apiKey);
        FrameLayout box = new FrameLayout(this);
        int pad = dp(20);
        box.setPadding(pad, dp(6), pad, 0);
        box.addView(input, new FrameLayout.LayoutParams(-1, -2));

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(continueToLive ? "连接 OpenCode Go" : "OpenCode Go Key")
                .setMessage("实时接管使用 Qwen4 Max（OpenCode Go）。粘贴 OpenCode Go API Key，仅保存在本机。")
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
                        Toast.makeText(this, "已保存，实时接管将使用 Qwen4 Max", Toast.LENGTH_SHORT).show();
                        finish();
                    } else {
                        if (statusView != null) {
                            statusView.setText("Key 已保存。接下来请在系统弹窗中确认共享整个屏幕。\n画面只在内存中实时分析，不会保存。");
                        }
                        movedPastKeyDialog = true;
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
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMISSIONS);
        } else {
            requestProjection();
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
            requestProjection();
        }
    }

    private void requestProjection() {
        if (launchedProjection) return;
        launchedProjection = true;
        if (statusView != null) {
            statusView.setText("请在系统弹窗中确认共享整个屏幕。\n画面只在内存中实时分析，不会保存。");
        }
        try {
            MediaProjectionManager manager =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (manager == null) {
                Toast.makeText(this, "此设备不支持录屏", Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            // Android 14+ defaults the system consent dialog to "Share one app" with
            // a chooser. Passing a default-display config opts out of app screen
            // sharing so the dialog is only the required full-screen confirmation.
            android.content.Intent captureIntent;
            if (Build.VERSION.SDK_INT >= 34) {
                captureIntent = manager.createScreenCaptureIntent(
                        MediaProjectionConfig.createConfigForDefaultDisplay());
            } else {
                captureIntent = manager.createScreenCaptureIntent();
            }
            startActivityForResult(captureIntent, REQ_PROJECTION);
        } catch (Throwable error) {
            Toast.makeText(this, "无法请求录屏权限", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PROJECTION) return;
        if (resultCode == RESULT_OK && data != null) {
            if (statusView != null) statusView.setText("正在启动实时接管…");
            LiveSessionService.start(this, resultCode, data);
            // Keep this Activity resumed briefly so the foreground service can
            // promote itself with the while-in-use microphone type while the app
            // is still visibly in front (Android 14+ requirement).
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::finish, 520L);
            return;
        }
        Toast.makeText(this, "已取消实时接管", Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    protected void onDestroy() {
        AgentLauncherOverlay.onOwnUiHidden();
        LiveHudOverlay.onOwnActivityClosed();
        super.onDestroy();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
