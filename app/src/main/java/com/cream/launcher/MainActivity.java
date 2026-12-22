package com.cream.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.text.Collator;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Cream Launcher home: a single calendar-style agenda stream with to-dos,
 * calendar events, notifications, messages and agent reports, a frosted top
 * veil, the original frosted bottom voice dock + mic, and a detail sheet.
 */
public class MainActivity extends Activity implements LifecycleOwner {
    private static final String TAG = "CreamLauncher";
    private static final String PREFS_NAME = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String PREF_APP_FAVORITES = "app_favorites";
    private static final String PREF_WEATHER_TEMP = "weather_temp";
    private static final String PREF_WEATHER_LOCATION = "weather_location";
    private static final String PREF_WEATHER_CONDITION = "weather_condition";
    private static final String PREF_WEATHER_CODE = "weather_code";
    private static final String PREF_WEATHER_TIME = "weather_time";
    private static final String PREF_WEATHER_SOURCE = "weather_source";
    private static final String PREF_WEATHER_DAYS = "weather_days";
    private static final String WEATHER_SOURCE_DEVICE = "device";
    private static final long WEATHER_REFRESH_MS = 30L * 60L * 1000L;
    private static final String KEY_WALLPAPER_VERSION = "wallpaper_version";
    private static final int WALLPAPER_VERSION = 11;
    private static final String KEY_LOCK_WALLPAPER_VERSION = "lock_wallpaper_version";
    private static final int LOCK_WALLPAPER_VERSION = 6;
    private static final int REQUEST_AUDIO_PERMISSION = 6104;
    static final int REQUEST_PERMISSION_AUDIT = 6205;
    private static final int APP_ROW_HEIGHT_DP = 60;
    private static final int APP_HEADER_HEIGHT_DP = 46;
    private static final long IDLE_RETURN_TODAY_MS = 30_000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService appLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService weatherLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService threadWriter = Executors.newSingleThreadExecutor();
    private final ExecutorService agendaWorker = Executors.newSingleThreadExecutor();
    private final AtomicInteger persistGeneration = new AtomicInteger();
    private final AtomicInteger agendaGeneration = new AtomicInteger();
    private final LifecycleRegistry lifecycleRegistry = new LifecycleRegistry(this);
    @Nullable
    private static java.lang.ref.WeakReference<MainActivity> currentActivity;

    private boolean activityResumed;
    private boolean threadsRestored;
    private boolean launcherSessionOpen;

    // Views
    private SearchOverlayLayout root;
    private View scrim;
    private LinearLayout searchLayer;
    private LinearLayout resultsCard;
    private RecyclerView resultsList;
    private TextView noResults;
    private AlphabetRailView alphabetRail;
    private FrameLayout homeLayer;
    private AgendaHomeView agendaHome;
    private HomeDrawer homeDrawer;
    private FrameLayout agentPageHost;
    private FrameLayout surfaceFullHost;
    private FrameLayout internalPageHost;
    private boolean internalPageOpen;
    private LinearLayout toolsLayer;
    private LinearLayout toolsList;
    private TextView toolsCount;
    private ImageButton toolsBackButton;
    private AgendaDetailSheet detailSheet;

    // App index / search
    private AppIndexAdapter appIndexAdapter;
    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> currentResults = new ArrayList<>();
    private final List<String> favoriteApps = new ArrayList<>();
    private final Collator collator = Collator.getInstance(Locale.getDefault());
    @Nullable
    private EditText searchInput;
    private boolean searchMode;
    private boolean scrubTracking;
    private int scrubTrackedOffset;
    private int loadGeneration;
    private boolean seekGestureActive;
    private boolean seekScrubbing;
    private boolean seekOpening;
    private float pendingSeekRawY;
    private int seekScrubAttempts;
    private boolean appIndexLeftHanded = true;

    // Agent / tasks
    private final List<AgentTask> tasks = new ArrayList<>();
    @Nullable
    private AgentTask openTask;
    @Nullable
    private AgentHost agentHost;
    @Nullable
    private AgentThreadStore threadStore;
    private boolean toolsOpen;
    private boolean surfaceFullOpen;
    private boolean fullHtmlOpen;
    @Nullable
    private AgentSurface fullSurface;
    @Nullable
    private AgentSurfaceStore surfaceStore;
    @Nullable
    private ProactiveEngine proactiveEngine;
    private String currentDetailSurfaceId = "";
    private final Runnable persistThreadsDebounced = this::persistThreads;
    private final Runnable agendaRefreshRunnable = this::scheduleAgendaRefresh;
    private final Runnable idleReturnRunnable = this::onIdleTimeout;

    // Notifications
    @Nullable
    private NotificationCenter notificationCenter;
    @Nullable
    private NotificationInsights notificationInsights;
    // Data
    @Nullable
    private MiniAppStore miniAppStore;
    @Nullable
    private GlyphController glyphController;
    private boolean glyphSupported;
    private String homeWeatherTemp = "--°C";
    private String homeWeatherCondition = "";
    private int homeWeatherCode = -1;
    private final Map<String, String> homeWeatherDays = new HashMap<>();
    private boolean weatherLoading;
    private String lastAgendaDay = "";

    // Voice
    @Nullable
    private VoiceInput homeVoiceInput;
    private float micDownRawX;
    private float micDownRawY;
    private boolean micDrawerDrag;
    private boolean touchInProgress;

    // Permissions
    private final Map<String, Long> permissionSkips = new HashMap<>();
    private boolean permissionDialogShowing;
    private final Runnable permissionCheckRunnable = this::checkPermissions;

    // Receivers / insets
    private boolean receiverRegistered;
    @Nullable
    private BroadcastReceiver packageReceiver;
    private final Runnable appReloadRunnable = this::loadApps;
    private int topInsetPx;
    private int bottomInsetPx;
    @Nullable
    private OnBackInvokedCallback backCallback;

    private final Runnable clockRunnable = new Runnable() {
        @Override
        public void run() {
            String today = LocalDate.now().toString();
            if (!today.equals(lastAgendaDay)) {
                lastAgendaDay = today;
                scheduleAgendaRefresh();
            }
            mainHandler.postDelayed(this, 30_000L);
        }
    };

    private final AgentRuntime.Listener runtimeListener =
            () -> mainHandler.post(this::onRuntimeChanged);
    private final AgentSurfaceStore.Listener surfaceListener =
            () -> mainHandler.post(this::onSurfaceStoreChanged);
    private final NotificationCenter.Listener notificationCenterListener =
            () -> mainHandler.post(this::requestAgendaRefresh);
    private final NotificationInsights.Listener notificationInsightsListener =
            () -> mainHandler.post(this::requestAgendaRefresh);
    private final AgentNotificationListener.Listener notificationListener =
            new AgentNotificationListener.Listener() {
                @Override
                public void onNotification(StatusBarNotification notification) {
                    mainHandler.post(MainActivity.this::requestAgendaRefresh);
                }

                @Override
                public void onNotificationRemoved(StatusBarNotification notification, int reason) {
                    mainHandler.post(MainActivity.this::requestAgendaRefresh);
                }

                @Override
                public void onNotificationsChanged() {
                    mainHandler.post(MainActivity.this::requestAgendaRefresh);
                }
            };

    private final AgendaHomeView.Listener agendaListener = new AgendaHomeView.Listener() {
        @Override
        public void onAgendaItemClick(AgendaFeed.Item item, AgendaFeed.Day day) {
            if (item != null && item.todoSummary) {
                openTodoPage();
                return;
            }
            openDetail(item, day == null ? "" : day.weather);
        }

        @Override
        public void onHorizontalSwipe() {
            openAppIndexFromHome();
        }

        @Override
        public void onNotificationDismiss(AgendaFeed.Item item) {
            if (item == null || notificationCenter == null) return;
            notificationCenter.markGroupRead(item.groupKey, item.refId, item.sortTime);
            scheduleAgendaRefresh();
        }

        @Override
        public void onTodoToggle(AgendaFeed.Item item, String todoId) {
            if (miniAppStore == null || todoId == null || todoId.isEmpty()) return;
            miniAppStore.toggleTodo(todoId);
            scheduleAgendaRefresh();
        }

        @Override
        public void onReportArchive(List<AgendaFeed.Item> items) {
            archiveReportItems(items);
        }
    };

    private final HomeDrawer.Listener homeDrawerListener = new HomeDrawer.Listener() {
        @Override
        public void onChatClick(String taskId) {
            AgentTask task = findTaskByTaskId(taskId);
            if (task != null) openTask(task);
        }

        @Override
        public void onOpened() {
            refreshDrawerChats();
            if (agendaHome != null) agendaHome.requestBackdropCapture();
            updateSystemGestureExclusion();
        }

        @Override
        public void onClosed() {
            updateSystemGestureExclusion();
        }

        @Override
        public void onSettled() {
            updateSystemGestureExclusion();
        }

        @Override
        public void onProactiveClick() {
            openProactivePage();
        }

        @Override
        public void onRagMemClick() {
            openRagMemPage();
        }

        @Override
        public void onSettingsClick() {
            openSettingsPage();
        }

        @Override
        public void onArchiveClick() {
            openReportArchivePage();
        }
    };

    private final AgendaDetailSheet.Listener detailListener = new AgendaDetailSheet.Listener() {
        @Override
        public void onSheetClosed() {
            currentDetailSurfaceId = "";
            updateSystemGestureExclusion();
        }

        @Override
        public void onItemAction(AgendaFeed.Item item) {
            if (item == null) return;
            if (item.kind == AgendaFeed.KIND_TODO && miniAppStore != null) {
                miniAppStore.toggleTodo(item.refId);
                scheduleAgendaRefresh();
            } else if (item.kind == AgendaFeed.KIND_NOTIFICATION && notificationCenter != null) {
                notificationCenter.markGroupRead(item.groupKey, item.refId, item.sortTime);
                scheduleAgendaRefresh();
            } else if (item.kind == AgendaFeed.KIND_REPORT || item.kind == AgendaFeed.KIND_REPLY) {
                archiveReportItems(java.util.Collections.singletonList(item));
            }
        }

        @Override
        public void onSurfaceAction(AgentSurface surface, String actionId, String value) {
            handleSurfaceAction(surface, actionId, value, false);
            refreshDetailSurfaceAfterAction(surface);
        }

        @Override
        public void onSurfaceOpen(AgentSurface surface) {
            openSurfaceFullPage(surface);
        }

        @Override
        public void onSurfaceDismiss(AgentSurface surface) {
            dismissAgentSurface(surface);
        }

        @Override
        public void onSurfaceHtml(AgentSurface surface, String html, String title) {
            openHtmlFullPage(title, html);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentActivity = new java.lang.ref.WeakReference<>(this);
        lifecycleRegistry.setCurrentState(Lifecycle.State.CREATED);
        setContentView(R.layout.activity_main);
        bindViews();
        miniAppStore = new MiniAppStore(this);
        MiniAppStore.addListener(miniAppsListener);
        surfaceStore = AgentSurfaceStore.getInstance(this);
        surfaceStore.addListener(surfaceListener);
        proactiveEngine = ProactiveEngine.get(this);
        proactiveEngine.attach(this, this::onProactiveChanged);
        loadFavorites();
        configureWindow();
        applyInsetsAndSystemBars();
        setupSearch();
        setupOverlay();
        setupGlyph();
        setupNotifications();
        setupAgentHost();
        setupVoice();
        setupTools();
        threadStore = new AgentThreadStore(this);
        AgentRuntime.get(this).addListener(runtimeListener);
        registerPackageReceiver();
        loadApps();
        purgeIpWeatherIfNeeded();
        loadCachedWeather();
        refreshWeatherIfStale();
        syncSystemWallpaperOnce();
        syncLockWallpaperOnce();
        mainHandler.post(clockRunnable);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback = this::handleBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
        excludeFromRecents();
        mainHandler.postDelayed(permissionCheckRunnable, 1200L);
        scheduleAgendaRefresh();
    }

    @Override
    public Lifecycle getLifecycle() {
        return lifecycleRegistry;
    }

    @Nullable
    static MainActivity current() {
        return currentActivity == null ? null : currentActivity.get();
    }

    /** True only while the launcher activity is actually resumed in front. */
    static boolean isShowing() {
        MainActivity activity = current();
        return activity != null && activity.activityResumed;
    }

    @Nullable
    AgentHost agentHost() {
        return agentHost;
    }

    boolean isForegroundAndFocused() {
        return activityResumed && hasWindowFocus();
    }

    private final MiniAppStore.Listener miniAppsListener =
            () -> mainHandler.post(this::requestAgendaRefresh);

    // ------------------------------------------------------------------
    // Setup / views
    // ------------------------------------------------------------------

    private void bindViews() {
        root = findViewById(R.id.root);
        scrim = findViewById(R.id.scrim);
        searchLayer = findViewById(R.id.search_layer);
        resultsCard = findViewById(R.id.results_card);
        resultsList = findViewById(R.id.results_list);
        noResults = findViewById(R.id.no_results);
        alphabetRail = findViewById(R.id.alphabet_rail);
        homeLayer = findViewById(R.id.home_layer);
        agendaHome = findViewById(R.id.agenda_home);
        homeDrawer = findViewById(R.id.home_drawer);
        agentPageHost = findViewById(R.id.agent_page_host);
        surfaceFullHost = findViewById(R.id.surface_full_host);
        internalPageHost = findViewById(R.id.internal_page_host);
        toolsLayer = findViewById(R.id.tools_layer);
        toolsList = findViewById(R.id.tools_list);
        toolsCount = findViewById(R.id.tools_count);
        toolsBackButton = findViewById(R.id.tools_back);
        if (surfaceFullHost != null) surfaceFullHost.setVisibility(View.GONE);

        agendaHome.setListener(agendaListener);
        if (homeDrawer != null) {
            homeDrawer.setListener(homeDrawerListener);
            agendaHome.setBackdropListener(homeDrawer::setBackdrop);
        }
        detailSheet = new AgendaDetailSheet(this, homeLayer, detailListener);
    }

    private void configureWindow() {
        Window window = getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.setNavigationBarDividerColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        WindowManager.LayoutParams attributes = window.getAttributes();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        window.setAttributes(attributes);
    }

    /**
     * Keeps the status bar visible on the home screen (it floats over the top
     * frosted veil) and hides it on full-screen pages such as the app index,
     * conversation pages and full-screen surfaces.
     */
    private void applyHomeSystemBars() {
        boolean fullScreen = surfaceFullOpen || openTask != null || internalPageOpen
                || (root != null && root.getProgress() > 0.01f);
        Window window = getWindow();
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setAppearanceLightNavigationBars(true);
        controller.setAppearanceLightStatusBars(true);
        controller.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        if (fullScreen) {
            controller.hide(WindowInsetsCompat.Type.statusBars());
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars());
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    }

    private void applyInsetsAndSystemBars() {
        applyHomeSystemBars();
        if (root == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout());
            Insets status = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars());
            Insets nav = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars());
            topInsetPx = Math.max(Math.max(cutout.top, status.top), dp(20));
            bottomInsetPx = Math.max(nav.bottom, dp(12));
            if (agendaHome != null) agendaHome.applySystemInsets(topInsetPx, bottomInsetPx);
            if (homeDrawer != null) homeDrawer.applySystemInsets(bottomInsetPx);
            if (detailSheet != null) {
                View sheetRoot = detailSheet.getRoot();
                if (sheetRoot != null) {
                    ViewGroup.LayoutParams lp = sheetRoot.getLayoutParams();
                    if (lp instanceof FrameLayout.LayoutParams) {
                        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) lp;
                        if (params.bottomMargin != 0) {
                            params.bottomMargin = 0;
                            sheetRoot.setLayoutParams(params);
                        }
                    }
                }
            }
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void setupGlyph() {
        glyphSupported = GlyphController.isSupported();
        if (!glyphSupported) return;
        glyphController = new GlyphController(this, null);
    }

    private void setupTools() {
        if (toolsBackButton != null) toolsBackButton.setOnClickListener(v -> closeTools());
        if (toolsList != null) ToolsDirectoryView.populate(this, toolsList, toolsCount);
    }

    private void openTools() {
        if (toolsOpen || toolsLayer == null) return;
        if (homeDrawer != null) homeDrawer.closeImmediately();
        if (internalPageOpen) closeInternalPage();
        toolsOpen = true;
        if (openTask != null && openTask.controller != null) {
            View input = openTask.page.findViewById(R.id.agent_input);
            if (input != null) {
                input.clearFocus();
                hideKeyboard(input);
            }
        }
        if (openTask != null) {
            agentPageHost.setVisibility(View.GONE);
        } else if (homeLayer != null) {
            homeLayer.setVisibility(View.GONE);
        }
        toolsLayer.setVisibility(View.VISIBLE);
        toolsLayer.setAlpha(1f);
        updateSystemGestureExclusion();
    }

    private void closeTools() {
        if (!toolsOpen) return;
        toolsOpen = false;
        if (toolsLayer != null) toolsLayer.setVisibility(View.GONE);
        if (openTask != null) {
            agentPageHost.setVisibility(View.VISIBLE);
            if (openTask.controller != null) openTask.controller.setVisible(true);
        } else if (homeLayer != null) {
            homeLayer.setVisibility(View.VISIBLE);
        }
        updateSystemGestureExclusion();
    }

    // ------------------------------------------------------------------
    // Agent host / tasks / surfaces
    // ------------------------------------------------------------------

    private void setupAgentHost() {
        agentHost = new AgentHost() {
            @Override
            public List<AppEntry> searchApps(String query, int limit) {
                return agentSearchApps(query, limit);
            }

            @Override
            public boolean openAppByPackage(String packageName) {
                return agentOpenApp(packageName);
            }

            @Override
            public boolean playGlyphSequence(List<GlyphController.Step> steps) {
                return glyphSupported && glyphController != null
                        && glyphController.playSequence(steps);
            }

            @Override
            public int appCount() {
                return allApps.size();
            }

            @Override
            public void openToolsDirectory() {
                openTools();
            }

            @Override
            public void openSurfaceFull(AgentSurface surface) {
                openSurfaceFullPage(surface);
            }

            @Override
            public void openHtmlFull(String title, String html) {
                openHtmlFullPage(title, html);
            }
        };
    }

    private List<AppEntry> agentSearchApps(String query, int limit) {
        List<AppEntry> snapshot = new ArrayList<>(allApps);
        String text = query == null ? "" : query.trim();
        if (text.isEmpty()) {
            int count = Math.min(limit, snapshot.size());
            return new ArrayList<>(snapshot.subList(0, count));
        }
        Map<AppEntry, Integer> scores = new HashMap<>();
        List<AppEntry> matches = new ArrayList<>();
        for (AppEntry app : snapshot) {
            int score = app.score(text);
            if (score >= 0) {
                scores.put(app, score);
                matches.add(app);
            }
        }
        matches.sort((a, b) -> {
            int scoreA = scores.getOrDefault(a, -1);
            int scoreB = scores.getOrDefault(b, -1);
            if (scoreA != scoreB) return Integer.compare(scoreB, scoreA);
            return collator.compare(a.label, b.label);
        });
        if (matches.size() > limit) return new ArrayList<>(matches.subList(0, limit));
        return matches;
    }

    private boolean agentOpenApp(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return false;
        for (AppEntry app : new ArrayList<>(allApps)) {
            if (packageName.equals(app.component.getPackageName())) {
                openApp(app);
                return true;
            }
        }
        return false;
    }

    private void onRuntimeChanged() {
        if (isFinishing() || isDestroyed()) return;
        syncTasksFromRuntime();
        updateKeepScreenOn();
        requestAgendaRefresh();
        if (homeDrawer != null && homeDrawer.isOpenOrDragging()) refreshDrawerChats();
        mainHandler.removeCallbacks(persistThreadsDebounced);
        mainHandler.postDelayed(persistThreadsDebounced, 250L);
    }

    private void syncTasksFromRuntime() {
        for (AgentTask task : tasks) {
            if (task.controller == null) continue;
            AgentRun run = task.controller.getEngine();
            if (run == null) continue;
            task.excerpt = run.getExcerpt();
            task.markdown = run.getMarkdown();
            task.updatedAt = Math.max(task.updatedAt, run.getUpdatedAt());
            task.createdAt = Math.min(task.createdAt, run.getCreatedAt());
        }
    }

    private void onSurfaceStoreChanged() {
        if (isFinishing() || isDestroyed()) return;
        requestAgendaRefresh();
        if (detailSheet != null && detailSheet.isShowing() && !currentDetailSurfaceId.isEmpty()) {
            AgentSurface latest = surfaceStore == null ? null : surfaceStore.get(currentDetailSurfaceId);
            if (latest != null && (latest.isOpen() || AgentSurface.STATUS_ACTIVE.equals(latest.status))) {
                detailSheet.refreshSurface(latest);
            } else if (latest == null || AgentSurface.STATUS_ARCHIVED.equals(latest.status)
                    || AgentSurface.STATUS_DISMISSED.equals(latest.status)
                    || AgentSurface.STATUS_SUPERSEDED.equals(latest.status)
                    || AgentSurface.STATUS_EXPIRED.equals(latest.status)) {
                detailSheet.hide();
            }
        }
        if (surfaceFullOpen && fullSurface != null && !fullHtmlOpen) {
            AgentSurface latest = surfaceStore == null ? null : surfaceStore.get(fullSurface.id);
            if (latest == null || AgentSurface.STATUS_ARCHIVED.equals(latest.status)
                    || AgentSurface.STATUS_DISMISSED.equals(latest.status)
                    || AgentSurface.STATUS_SUPERSEDED.equals(latest.status)
                    || AgentSurface.STATUS_EXPIRED.equals(latest.status)) {
                closeSurfaceFullPage();
            } else {
                openSurfaceFullPage(latest);
            }
        }
    }

    private void onProactiveChanged() {
        if (isFinishing() || isDestroyed()) return;
        requestAgendaRefresh();
    }

    private void updateKeepScreenOn() {
        if (getWindow() == null) return;
        boolean active = activityResumed && AgentRuntime.get(this).hasActiveWork();
        if (active) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void openDetail(AgendaFeed.Item item, String weather) {
        if (item == null || detailSheet == null) return;
        currentDetailSurfaceId = item.surface != null && item.surface.id != null
                ? item.surface.id : "";
        detailSheet.show(item, weather);
        updateSystemGestureExclusion();
    }

    private void refreshDetailSurfaceAfterAction(AgentSurface surface) {
        if (detailSheet == null || !detailSheet.isShowing() || surface == null) return;
        AgentSurface latest = surfaceStore == null ? null : surfaceStore.get(surface.id);
        if (latest != null && (latest.isOpen() || AgentSurface.STATUS_ACTIVE.equals(latest.status))) {
            detailSheet.refreshSurface(latest);
        } else {
            detailSheet.hide();
        }
    }

    private void handleSurfaceAction(AgentSurface surface, String actionId,
                                     String value, boolean fromFullPage) {
        if (surface == null || surfaceStore == null) return;
        AgentSurface latest = surfaceStore.get(surface.id);
        if (latest == null) return;
        if (latest.isWaiting()) {
            AgentTask task = findTaskByConversation(latest.conversationId);
            if (task != null && task.controller != null) {
                task.controller.resumeSurface(latest, actionId, value);
            } else {
                surfaceStore.dismiss(latest, "conversation unavailable");
            }
            if (fromFullPage) closeSurfaceFullPage();
            return;
        }
        if ("toggle".equals(actionId)) {
            toggleSurfaceChecklist(latest, value);
            if (fromFullPage) openSurfaceFullPage(surfaceStore.get(latest.id));
            return;
        }
        if ("dismiss".equals(actionId)) {
            dismissAgentSurface(latest);
            if (fromFullPage) closeSurfaceFullPage();
            return;
        }
        if ("followup".equals(actionId) && value != null && !value.isEmpty()) {
            AgentTask task = findTaskByConversation(latest.conversationId);
            if (task != null && task.controller != null) task.controller.submitText(value);
            if (fromFullPage) closeSurfaceFullPage();
            return;
        }
        if (!fromFullPage) openSurfaceFullPage(latest);
    }

    private void toggleSurfaceChecklist(AgentSurface surface, String itemId) {
        JSONArray items = surface.payload.optJSONArray("items");
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !itemId.equals(item.optString("id"))) continue;
            try {
                item.put("done", !item.optBoolean("done", false));
            } catch (Exception ignored) {
            }
            break;
        }
        if (surfaceStore != null) surfaceStore.update(surface);
        AgentTask task = findTaskByConversation(surface.conversationId);
        if (task != null && task.controller != null) task.controller.refreshSurface(surface);
    }

    private void dismissAgentSurface(AgentSurface surface) {
        if (surface == null) return;
        AgentTask task = findTaskByConversation(surface.conversationId);
        if (surface.isWaiting() && task != null && task.controller != null) {
            task.controller.dismissSurface(surface);
            return;
        }
        if (surfaceStore != null) surfaceStore.dismiss(surface, "user");
    }

    private static final class ArchivedReportSnapshot {
        final String id;
        final String status;
        final long updatedAt;

        ArchivedReportSnapshot(String id, String status, long updatedAt) {
            this.id = id;
            this.status = status;
            this.updatedAt = updatedAt;
        }
    }

    /** Reports only leave the home timeline by archiving; the archive page keeps them. */
    private void archiveReportItems(List<AgendaFeed.Item> items) {
        if (items == null || items.isEmpty() || surfaceStore == null) return;
        List<AgentSurface> targets = new ArrayList<>();
        final List<ArchivedReportSnapshot> snapshots = new ArrayList<>();
        for (AgendaFeed.Item item : items) {
            if (item == null) continue;
            if (item.kind != AgendaFeed.KIND_REPORT && item.kind != AgendaFeed.KIND_REPLY) continue;
            String id = item.refId != null && !item.refId.isEmpty()
                    ? item.refId : (item.surface != null ? item.surface.id : "");
            if (id == null || id.isEmpty()) continue;
            AgentSurface surface = surfaceStore.get(id);
            if (surface == null || AgentSurface.STATUS_ARCHIVED.equals(surface.status)) continue;
            snapshots.add(new ArchivedReportSnapshot(surface.id, surface.status, surface.updatedAt));
            targets.add(surface);
        }
        if (targets.isEmpty()) return;
        surfaceStore.archiveAll(targets);
        scheduleAgendaRefresh();
        if (agendaHome != null) {
            String message = snapshots.size() == 1
                    ? "报告已归档" : snapshots.size() + " 份报告已归档";
            agendaHome.showUndoMessage(message, () -> {
                if (surfaceStore == null) return;
                for (ArchivedReportSnapshot snapshot : snapshots) {
                    surfaceStore.restoreStatus(snapshot.id, snapshot.status, snapshot.updatedAt);
                }
                scheduleAgendaRefresh();
            });
        }
    }

    private void openSurfaceFullPage(AgentSurface surface) {
        if (surface == null || surfaceFullHost == null) return;
        if (AgentSurface.TYPE_HTML.equals(surface.type)) {
            String html = surface.payload == null ? "" : surface.payload.optString("html", "");
            openHtmlFullPage(surface.title, html);
            return;
        }
        fullHtmlOpen = false;
        fullSurface = surface;
        surfaceFullOpen = true;
        hideKeyboard(agentPageHost);
        surfaceFullHost.removeAllViews();
        surfaceFullHost.setPadding(dp(10), topInsetPx + dp(8), dp(10), dp(12));

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(getColor(R.color.cream));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("BACK");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        back.setTypeface(Fonts.bold());
        back.setLetterSpacing(0.18f);
        back.setTextColor(getColor(R.color.muted));
        back.setPadding(0, dp(8), dp(14), dp(8));
        back.setOnClickListener(v -> closeSurfaceFullPage());
        PressMotion.attach(back);
        header.addView(back);
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView type = new TextView(this);
        type.setText(AgendaFeed.surfaceTypeLabel(surface.type).toUpperCase(Locale.ENGLISH));
        type.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        type.setTypeface(Fonts.bold());
        type.setLetterSpacing(0.22f);
        type.setTextColor(getColor(R.color.accent));
        header.addView(type);
        page.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View line = new View(this);
        line.setBackgroundColor(getColor(R.color.line));
        page.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        AgentSurfaceRenderer.Callbacks fullCallbacks = new AgentSurfaceRenderer.Callbacks() {
            @Override
            public void onAction(AgentSurface s, String actionId, String value) {
                handleSurfaceAction(s, actionId, value, true);
            }

            @Override
            public void onOpen(AgentSurface s) {
                openSurfaceFullPage(s);
            }

            @Override
            public void onDismiss(AgentSurface s) {
                dismissAgentSurface(s);
                closeSurfaceFullPage();
            }

            @Override
            public void onHtml(AgentSurface s, String html, String title) {
                openHtmlFullPage(title, html);
            }
        };

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        View content = AgentSurfaceRenderer.render(this, surface,
                AgentSurfaceRenderer.Mode.FULL, fullCallbacks);
        scroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        surfaceFullHost.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        surfaceFullHost.setVisibility(View.VISIBLE);
        surfaceFullHost.bringToFront();
        applyHomeSystemBars();
        updateSystemGestureExclusion();
    }

    private void openHtmlFullPage(String title, String html) {
        if (surfaceFullHost == null) return;
        fullHtmlOpen = true;
        fullSurface = null;
        surfaceFullOpen = true;
        hideKeyboard(agentPageHost);
        surfaceFullHost.removeAllViews();
        surfaceFullHost.setPadding(0, 0, 0, 0);
        surfaceFullHost.setTop(0);
        surfaceFullHost.setBottom(0);
        View htmlView = HtmlRenderer.create(this, html == null ? "" : html, 0, true, null);
        surfaceFullHost.addView(htmlView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        surfaceFullHost.setVisibility(View.VISIBLE);
        surfaceFullHost.bringToFront();
        applyHomeSystemBars();
        updateSystemGestureExclusion();
    }

    private void closeSurfaceFullPage() {
        if (!surfaceFullOpen) return;
        fullHtmlOpen = false;
        surfaceFullOpen = false;
        fullSurface = null;
        if (surfaceFullHost != null) {
            surfaceFullHost.removeAllViews();
            surfaceFullHost.setVisibility(View.GONE);
        }
        applyHomeSystemBars();
        updateSystemGestureExclusion();
    }

    // ------------------------------------------------------------------
    // Internal pages (report drawer shortcut buttons)
    // ------------------------------------------------------------------

    private void openInternalPage(View page) {
        if (page == null || internalPageHost == null) return;
        if (homeDrawer != null) homeDrawer.closeImmediately();
        if (detailSheet != null && detailSheet.isShowing()) detailSheet.hide();
        if (root != null && root.getProgress() > 0.01f) root.closeImmediately();
        internalPageHost.removeAllViews();
        internalPageHost.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        internalPageHost.setVisibility(View.VISIBLE);
        internalPageHost.bringToFront();
        internalPageOpen = true;
        applyHomeSystemBars();
        updateSystemGestureExclusion();
    }

    private void closeInternalPage() {
        if (!internalPageOpen) return;
        internalPageOpen = false;
        if (internalPageHost != null) {
            internalPageHost.removeAllViews();
            internalPageHost.setVisibility(View.GONE);
        }
        applyHomeSystemBars();
        updateSystemGestureExclusion();
    }

    private void openProactivePage() {
        openInternalPage(MiniApps.createProactive(this, this::closeInternalPage));
    }

    private void openRagMemPage() {
        openInternalPage(MiniApps.createRagMem(this, this::closeInternalPage));
    }

    private void openTodoPage() {
        openInternalPage(buildTodoPage());
    }

    private View buildTodoPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.cream));
        root.setPadding(dp(10), 0, dp(10), 0);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(16), 0, dp(12));
        TextView back = new TextView(this);
        back.setText("BACK");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        back.setTypeface(Fonts.bold());
        back.setLetterSpacing(0.18f);
        back.setTextColor(getColor(R.color.muted));
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(v -> closeInternalPage());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(this);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = new TextView(this);
        title.setText("TODO");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        title.setTypeface(Fonts.bold());
        title.setLetterSpacing(0.16f);
        title.setTextColor(getColor(R.color.ink_soft));
        bar.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View barLine = new View(this);
        barLine.setBackgroundColor(getColor(R.color.line));
        root.addView(barLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(4), 0, dp(24));
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        List<MiniAppStore.Todo> todos = miniAppStore == null
                ? new ArrayList<>() : new ArrayList<>(miniAppStore.todos());
        todos.sort((a, b) -> {
            if (a.done != b.done) return a.done ? 1 : -1;
            return Long.compare(b.created, a.created);
        });
        if (todos.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无待办");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            empty.setTextColor(getColor(R.color.muted));
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(28), 0, dp(28));
            body.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        for (final MiniAppStore.Todo todo : todos) {
            if (todo == null || todo.text == null || todo.text.trim().isEmpty()) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(12), 0, dp(12));
            row.setClickable(true);
            row.setFocusable(true);
            PressMotion.attach(row, 0.99f, 0.7f);

            TextView mark = new TextView(this);
            mark.setText(todo.done ? "✓" : "");
            mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            mark.setTypeface(Fonts.bold());
            mark.setGravity(Gravity.CENTER);
            mark.setTextColor(todo.done ? 0xFFFFFFFF : getColor(R.color.ink));
            android.graphics.drawable.GradientDrawable markBg =
                    new android.graphics.drawable.GradientDrawable();
            markBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            markBg.setColor(todo.done ? 0xFF7C9A6B : 0xFFF3E2CC);
            mark.setBackground(markBg);
            row.addView(mark, new LinearLayout.LayoutParams(dp(30), dp(30)));

            TextView text = new TextView(this);
            text.setText(todo.text.trim());
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            text.setTypeface(Fonts.regular());
            text.setTextColor(todo.done ? getColor(R.color.muted) : getColor(R.color.ink));
            text.setLineSpacing(0f, 1.25f);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            textLp.leftMargin = dp(12);
            row.addView(text, textLp);

            row.setOnClickListener(v -> {
                if (miniAppStore != null) {
                    miniAppStore.toggleTodo(todo.id);
                    openInternalPage(buildTodoPage());
                }
            });
            body.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View divider = new View(this);
            divider.setBackgroundColor(getColor(R.color.line));
            body.addView(divider, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        }
        return root;
    }

    private void openSettingsPage() {
        openInternalPage(MiniApps.createSettings(this, this::closeInternalPage,
                () -> ProviderSettingsActivity.open(this, ProviderStore.MODE_LLM),
                () -> ProviderSettingsActivity.open(this, ProviderStore.MODE_AR),
                () -> ProviderSettingsActivity.open(this, ProviderStore.MODE_LIVE)));
    }

    private void openReportArchivePage() {
        List<MiniApps.ReportEntry> entries = new ArrayList<>();
        final AgentSurfaceStore store = surfaceStore;
        if (store != null) {
            for (AgentSurface surface : store.allSurfaces()) {
                if (surface == null) continue;
                final String surfaceId = surface.id;
                entries.add(new MiniApps.ReportEntry(
                        reportLogType(surface.type),
                        reportLogTitle(surface),
                        reportLogSubtitle(surface),
                        reportLogStatus(surface),
                        surface.updatedAt,
                        () -> {
                            AgentSurface latest = store.get(surfaceId);
                            if (latest != null) {
                                closeInternalPage();
                                openSurfaceFullPage(latest);
                            }
                        }));
            }
        }
        final NotificationCenter center = notificationCenter;
        if (center != null) {
            for (NotificationCenter.Item item : center.history()) {
                if (item == null) continue;
                final NotificationCenter.Item notice = item;
                String title = item.title == null ? "" : item.title.trim();
                String appLabel = item.appLabel == null ? "" : item.appLabel.trim();
                if (title.isEmpty()) title = appLabel;
                String subtitle = item.body == null ? "" : item.body.trim();
                if (!appLabel.isEmpty() && !appLabel.equals(title)) {
                    subtitle = subtitle.isEmpty() ? appLabel : subtitle + " · " + appLabel;
                }
                entries.add(new MiniApps.ReportEntry("NOTICE",
                        title.isEmpty() ? "通知" : title, subtitle, "", item.postTime,
                        () -> showNotificationRecord(notice)));
            }
        }
        entries.sort((a, b) -> Long.compare(b.time, a.time));
        openInternalPage(MiniApps.createReportLog(this, entries, this::closeInternalPage));
    }

    private void showNotificationRecord(NotificationCenter.Item item) {
        if (item == null) return;
        StringBuilder body = new StringBuilder();
        if (item.appLabel != null && !item.appLabel.isEmpty()) {
            body.append(item.appLabel).append('\n');
        }
        if (item.title != null && !item.title.isEmpty()) {
            body.append(item.title).append('\n');
        }
        if (item.body != null && !item.body.isEmpty()) {
            body.append('\n').append(item.body).append('\n');
        }
        String time = reportLogTime(item.postTime);
        if (!time.isEmpty()) body.append('\n').append(time);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("通知记录")
                .setMessage(body.toString().trim())
                .setNegativeButton("关闭", null);
        if (item.packageName != null && !item.packageName.isEmpty()) {
            builder.setPositiveButton("打开应用",
                    (dialog, which) -> openPackageByName(item.packageName));
        }
        builder.show();
    }

    private boolean openPackageByName(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) return false;
        for (AppEntry app : new ArrayList<>(allApps)) {
            if (packageName.equals(app.component.getPackageName())) {
                openApp(app);
                return true;
            }
        }
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(packageName);
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(intent);
                NotificationCenter.getInstance(this).noteForegroundPackage(packageName);
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static String reportLogType(String type) {
        if (AgentSurface.TYPE_REPLY.equals(type)) return "REPLY";
        if (AgentSurface.TYPE_REPORT.equals(type)) return "REPORT";
        if (AgentSurface.TYPE_QUESTION.equals(type)) return "QUESTION";
        if (AgentSurface.TYPE_CONFIRMATION.equals(type)) return "APPROVAL";
        if (AgentSurface.TYPE_FORM.equals(type)) return "FORM";
        if (AgentSurface.TYPE_CHECKLIST.equals(type)) return "CHECKLIST";
        if (AgentSurface.TYPE_PROGRESS.equals(type)) return "PROGRESS";
        if (AgentSurface.TYPE_TIMELINE.equals(type)) return "TIMELINE";
        if (AgentSurface.TYPE_COMPARISON.equals(type)) return "COMPARE";
        if (AgentSurface.TYPE_ALERT.equals(type)) return "ALERT";
        if (AgentSurface.TYPE_ARTIFACT.equals(type)) return "ARTIFACT";
        if (AgentSurface.TYPE_HTML.equals(type)) return "HTML";
        if (AgentSurface.TYPE_NOTIFICATION.equals(type)) return "NOTICE";
        return type == null || type.isEmpty() ? "SURFACE" : type.toUpperCase(Locale.ROOT);
    }

    private static String reportLogTitle(AgentSurface surface) {
        String title = surface.title == null ? "" : surface.title.trim();
        if (!title.isEmpty()) return title;
        if (AgentSurface.TYPE_REPLY.equals(surface.type)) return "回复";
        if (AgentSurface.TYPE_ALERT.equals(surface.type)) return "提醒";
        if (AgentSurface.TYPE_ARTIFACT.equals(surface.type)) return "内容";
        return reportLogType(surface.type);
    }

    private static String reportLogSubtitle(AgentSurface surface) {
        String subtitle = surface.subtitle == null ? "" : surface.subtitle.trim();
        if (!subtitle.isEmpty()) return RichText.excerpt(subtitle, 220);
        return RichText.excerpt(surfaceBody(surface), 220);
    }

    private static String surfaceBody(AgentSurface surface) {
        if (surface.payload == null) return "";
        String[] keys = {"summary", "text", "question", "context", "action",
                "target", "description", "content", "cause", "note", "recommendation"};
        for (String key : keys) {
            String value = surface.payload.optString(key, "").trim();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String reportLogStatus(AgentSurface surface) {
        if (surface.isWaiting()) return "WAITING";
        if (AgentSurface.STATUS_ANSWERED.equals(surface.status)) return "ANSWERED";
        if (AgentSurface.STATUS_ARCHIVED.equals(surface.status)) return "ARCHIVED";
        if (AgentSurface.STATUS_DISMISSED.equals(surface.status)) return "DISMISSED";
        if (AgentSurface.STATUS_SUPERSEDED.equals(surface.status)) return "SUPERSEDED";
        if (AgentSurface.STATUS_EXPIRED.equals(surface.status)) return "EXPIRED";
        return "";
    }

    private static String reportLogTime(long millis) {
        if (millis <= 0L) return "";
        return new java.text.SimpleDateFormat("MMM d, HH:mm", Locale.ENGLISH)
                .format(new java.util.Date(millis)).toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------
    // Tasks / threads (background conversations)
    // ------------------------------------------------------------------

    private AgentTask createTask(String text) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) return null;
        AgentTask task = addTaskShell(taskTitle(clean));
        tasks.add(task);
        if (task.controller != null) task.controller.submitText(clean);
        persistThreads();
        scheduleAgendaRefresh();
        return task;
    }

    private AgentTask addTaskShell(String title) {
        return addTaskShell(title, null);
    }

    private AgentTask addTaskShell(String title, @Nullable String taskId) {
        String labeledTitle = HistoryLabels.self(title == null || title.isEmpty() ? "CHAT" : title);
        View page = getLayoutInflater().inflate(R.layout.agent_page, agentPageHost, false);
        TextView headerTitle = page.findViewById(R.id.agent_header_title);
        headerTitle.setText(labeledTitle);
        final AgentTask[] holder = new AgentTask[1];
        AgentTask task = new AgentTask(labeledTitle, page);
        holder[0] = task;
        task.taskId = taskId == null || taskId.isEmpty()
                ? java.util.UUID.randomUUID().toString() : taskId;
        task.createdAt = System.currentTimeMillis();
        if (surfaceStore != null) {
            // Reports created by this conversation use the question time from the
            // persisted run once it is available; the run's created time is kept
            // in sync through AgentRuntime.
        }
        task.controller = new AgentChatController(this, page, agentHost,
                task.taskId, labeledTitle,
                () -> removeTask(holder[0]), this::closeTask,
                content -> updateTaskExcerpt(holder[0], content), this::persistThreads);
        task.controller.setOnWorkStateChanged(
                () -> mainHandler.post(() -> {
                    updateKeepScreenOn();
                }));
        page.findViewById(R.id.agent_back).setOnClickListener(view -> closeTask());
        page.setVisibility(View.GONE);
        agentPageHost.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return task;
    }

    private AgentTask findTaskByTaskId(String taskId) {
        if (taskId == null) return null;
        for (AgentTask task : tasks) {
            if (taskId.equals(task.taskId)) return task;
        }
        return null;
    }

    private AgentTask findTaskByConversation(String conversationId) {
        if (conversationId == null || conversationId.isEmpty()) return null;
        for (AgentTask task : tasks) {
            if (task == null || task.controller == null) continue;
            if (conversationId.equals(task.controller.getSessionId())) return task;
        }
        return null;
    }

    private void restoreRuntimeOnlyTasks() {
        boolean added = false;
        for (AgentRun run : AgentRuntime.get(this).allRuns()) {
            if (run == null || run.getTaskId() == null || run.getTaskId().isEmpty()) continue;
            if (findTaskByTaskId(run.getTaskId()) != null) continue;
            String title = run.getTitle();
            if (title == null || title.isEmpty()) title = "CHAT";
            AgentTask task = addTaskShell(title, run.getTaskId());
            task.messagesRestored = true;
            task.excerpt = run.getExcerpt();
            task.markdown = run.getMarkdown();
            task.createdAt = run.getCreatedAt();
            task.updatedAt = Math.max(task.updatedAt, run.getUpdatedAt());
            tasks.add(task);
            added = true;
        }
        if (added) {
            updateKeepScreenOn();
            persistThreads();
            scheduleAgendaRefresh();
            refreshDrawerChats();
        }
    }

    private void updateTaskExcerpt(AgentTask task, String content) {
        if (task == null) return;
        task.markdown = content == null ? "" : content;
        task.excerpt = RichText.excerpt(content, 2400);
        task.updatedAt = System.currentTimeMillis();
        if (tasks.contains(task)) persistThreads();
    }

    private void restoreThreads() {
        if (threadStore == null) return;
        try {
            appLoader.execute(() -> {
                JSONArray saved = threadStore.load();
                if (saved == null || saved.length() == 0) {
                    mainHandler.post(this::restoreRuntimeOnlyTasks);
                    return;
                }
                mainHandler.post(() -> restoreThreadBatch(saved, 0));
            });
        } catch (RuntimeException ignored) {
        }
    }

    private void restoreThreadBatch(JSONArray saved, int index) {
        if (isFinishing() || isDestroyed()) return;
        long deadline = SystemClock.uptimeMillis() + 30L;
        int i = index;
        while (i < saved.length() && SystemClock.uptimeMillis() < deadline) {
            JSONObject entry = saved.optJSONObject(i);
            i++;
            if (entry == null) continue;
            String title = entry.optString("title", "").trim();
            if (title.isEmpty()) title = "CHAT";
            String savedId = entry.optString("id", "");
            if (savedId.isEmpty()) {
                String savedSession = entry.optString("session", "");
                savedId = savedSession.isEmpty()
                        ? java.util.UUID.randomUUID().toString() : savedSession;
            }
            AgentTask task = addTaskShell(title, savedId);
            long updated = entry.optLong("updated", System.currentTimeMillis());
            long created = entry.optLong("created", updated);
            task.createdAt = Math.min(created, updated);
            task.updatedAt = updated;
            JSONArray messages = entry.optJSONArray("messages");
            AgentRun existing = AgentRuntime.get(this).getRun(savedId);
            boolean hasRuntimeContent = existing != null
                    && (existing.hasEvents() || existing.hasMessages());
            if (hasRuntimeContent) {
                task.messagesRestored = true;
                task.excerpt = existing.getExcerpt();
                task.markdown = existing.getMarkdown();
                task.createdAt = Math.min(task.createdAt, existing.getCreatedAt());
                task.updatedAt = Math.max(task.updatedAt, existing.getUpdatedAt());
                if ((task.excerpt == null || task.excerpt.isEmpty())
                        && task.markdown != null && !task.markdown.isEmpty()) {
                    task.excerpt = RichText.excerpt(task.markdown, 2400);
                }
            } else {
                task.excerpt = entry.optString("excerpt", "");
                task.markdown = entry.optString("markdown", "");
                if (task.markdown.trim().isEmpty()) task.markdown = lastAssistantContent(messages);
                if (messages != null && messages.length() > 0) {
                    task.pendingMessages = messages;
                    task.pendingSession = entry.optString("session", "");
                }
            }
            tasks.add(task);
        }
        if (i < saved.length()) {
            final int next = i;
            mainHandler.post(() -> restoreThreadBatch(saved, next));
        } else {
            restoreRuntimeOnlyTasks();
            updateKeepScreenOn();
            persistThreads();
            scheduleAgendaRefresh();
            refreshDrawerChats();
        }
    }

    private void persistThreads() {
        if (threadStore == null) return;
        final int generation = persistGeneration.incrementAndGet();
        final List<AgentTask> snapshotTasks = new ArrayList<>(tasks);
        try {
            threadWriter.execute(() -> {
                if (generation != persistGeneration.get()) return;
                JSONArray threads = new JSONArray();
                for (AgentTask task : snapshotTasks) {
                    if (generation != persistGeneration.get()) return;
                    JSONObject entry = new JSONObject();
                    try {
                        entry.put("id", task.taskId);
                        entry.put("title", task.title);
                        entry.put("excerpt", task.excerpt);
                        entry.put("markdown", task.markdown);
                        entry.put("created", task.createdAt);
                        entry.put("updated", task.updatedAt);
                        if (task.controller != null) {
                            entry.put("session", task.controller.getSessionId());
                            entry.put("messages", task.snapshotMessages());
                        }
                        threads.put(entry);
                    } catch (Exception ignored) {
                    }
                }
                threadStore.save(threads);
            });
        } catch (RuntimeException ignored) {
        }
    }

    private static String lastAssistantContent(@Nullable JSONArray messages) {
        if (messages == null) return "";
        for (int i = messages.length() - 1; i >= 0; i--) {
            JSONObject message = messages.optJSONObject(i);
            if (message == null || !"assistant".equals(message.optString("role"))) continue;
            String content = message.optString("content", "").trim();
            if (!content.isEmpty()) return content;
        }
        return "";
    }

    private static String taskTitle(String text) {
        String title = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        if (title.length() > 200) title = title.substring(0, 200) + "…";
        return title.isEmpty() ? "CHAT" : title;
    }

    private void openTask(AgentTask task) {
        if (task == null || task.controller == null || task == openTask) return;
        if (detailSheet != null && detailSheet.isShowing()) detailSheet.hide();
        if (homeDrawer != null) homeDrawer.closeImmediately();
        if (internalPageOpen) closeInternalPage();
        if (!task.messagesRestored && task.pendingMessages != null) {
            task.messagesRestored = true;
            JSONArray messages = task.pendingMessages;
            task.pendingMessages = null;
            task.controller.restore(messages, task.pendingSession);
        }
        if (openTask != null) {
            openTask.controller.setVisible(false);
            openTask.page.setVisibility(View.GONE);
        }
        openTask = task;
        hideKeyboard(searchInput);
        hideImeImmediately();
        agentPageHost.setAlpha(1f);
        agentPageHost.setVisibility(View.VISIBLE);
        task.page.setVisibility(View.VISIBLE);
        task.controller.setVisible(true);
        task.controller.scrollToLatest();
        applyHomeSystemBars();
        updateKeepScreenOn();
        updateSystemGestureExclusion();
    }

    private void closeTask() {
        if (openTask == null) return;
        AgentTask task = openTask;
        openTask = null;
        task.controller.setVisible(false);
        View input = task.page.findViewById(R.id.agent_input);
        hideKeyboard(input);
        hideImeImmediately();
        input.clearFocus();
        agentPageHost.setVisibility(View.GONE);
        task.page.setVisibility(View.GONE);
        updateKeepScreenOn();
        applyHomeSystemBars();
        updateSystemGestureExclusion();
    }

    private void removeTask(AgentTask task) {
        if (task == null) return;
        if (task.controller != null) {
            String session = task.controller.getSessionId();
            if (surfaceStore != null) surfaceStore.removeForConversation(session);
            task.controller.destroy();
            task.controller = null;
        }
        AgentRuntime.get(this).removeRun(task.taskId);
        updateKeepScreenOn();
        if (openTask == task) {
            openTask = null;
            agentPageHost.setVisibility(View.GONE);
            applyHomeSystemBars();
        }
        if (task.page != null && agentPageHost != null) agentPageHost.removeView(task.page);
        tasks.remove(task);
        persistThreads();
        scheduleAgendaRefresh();
        refreshDrawerChats();
        updateSystemGestureExclusion();
    }

    // ------------------------------------------------------------------
    // Voice input (mic in the frosted dock)
    // ------------------------------------------------------------------

    private void setupVoice() {
        homeVoiceInput = new VoiceInput(this, new VoiceInput.Listener() {
            @Override
            public void onState(int state) {
                if (homeDrawer != null) homeDrawer.setMicState(state);
            }

            @Override
            public void onTranscript(String text) {
                if (isFinishing() || isDestroyed()) return;
                if (text == null || text.trim().isEmpty()) return;
                createTask(text);
            }

            @Override
            public void onError(String message) {
                if (message != null && !message.isEmpty()) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
        if (homeDrawer == null) return;
        final int micSwipeSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        homeDrawer.getMicButton().setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (toolsOpen || openTask != null || surfaceFullOpen || root == null
                            || root.getProgress() > 0.01f || homeVoiceInput == null
                            || !homeDrawer.isMicInteractive()) {
                        return false;
                    }
                    if (detailSheet != null && detailSheet.isShowing()) return false;
                    micDrawerDrag = false;
                    micDownRawX = event.getRawX();
                    micDownRawY = event.getRawY();
                    if (homeVoiceInput.getState() != VoiceInput.STATE_IDLE) return true;
                    ProviderStore.Config voiceProvider =
                            ProviderStore.active(this, ProviderStore.MODE_AR);
                    if (voiceProvider == null || !voiceProvider.usable()) {
                        Toast.makeText(this, "未配置 AR Provider，请先在 设置 → AR Provider 中配置",
                                Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},
                                REQUEST_AUDIO_PERMISSION);
                        return true;
                    }
                    if (!homeVoiceInput.start()) {
                        Toast.makeText(this, "麦克风不可用", Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    view.animate().scaleX(1.06f).scaleY(1.06f).setDuration(140L).start();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (micDrawerDrag) {
                        homeDrawer.drag(event);
                        return true;
                    }
                    if (homeDrawer.canStartMicDrag()) {
                        float dx = event.getRawX() - micDownRawX;
                        float dy = event.getRawY() - micDownRawY;
                        if (dy < -micSwipeSlop && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                            micDrawerDrag = true;
                            view.animate().cancel();
                            if (homeVoiceInput != null) homeVoiceInput.cancel();
                            homeDrawer.startDragFrom(micDownRawX, micDownRawY);
                            homeDrawer.drag(event);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (micDrawerDrag) {
                        micDrawerDrag = false;
                        view.animate().cancel();
                        homeDrawer.endDragFromMic(event);
                        return true;
                    }
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
                    if (homeVoiceInput != null) homeVoiceInput.stopAndTranscribe();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (micDrawerDrag) {
                        micDrawerDrag = false;
                        view.animate().cancel();
                        homeDrawer.endDragFromMic(event);
                        return true;
                    }
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
                    if (homeVoiceInput != null) homeVoiceInput.cancel();
                    return true;
                default:
                    return true;
            }
        });
    }

    // ------------------------------------------------------------------
    // Notifications
    // ------------------------------------------------------------------

    private void setupNotifications() {
        notificationCenter = NotificationCenter.getInstance(this);
        notificationCenter.addListener(notificationCenterListener);
        notificationInsights = NotificationInsights.getInstance(this);
        notificationInsights.addListener(notificationInsightsListener);
        absorbExistingNotifications();
        notificationCenter.ensureReadBaseline();
    }

    private void absorbExistingNotifications() {
        if (notificationCenter == null) return;
        for (StatusBarNotification sbn : AgentNotificationListener.displayableActive()) {
            NotificationCenter.Item item = notificationCenter.capture(sbn);
            if (item != null) NotificationAnalyzer.get(this).onCaptured(item);
            AgentNotificationListener.cancel(sbn.getKey());
        }
    }

    // ------------------------------------------------------------------
    // Agenda building
    // ------------------------------------------------------------------

    private void refreshDrawerChats() {
        if (homeDrawer == null) return;
        List<HomeDrawer.ChatItem> items = new ArrayList<>();
        for (int i = tasks.size() - 1; i >= 0; i--) {
            AgentTask task = tasks.get(i);
            if (task == null || task.controller == null) continue;
            String preview = task.excerpt == null ? "" : task.excerpt.trim();
            if (preview.isEmpty() && task.markdown != null) {
                preview = task.markdown.trim();
            }
            if (!preview.isEmpty()) preview = RichText.excerpt(preview, 180);
            items.add(new HomeDrawer.ChatItem(task.taskId, task.title, preview));
        }
        homeDrawer.setChats(items);
    }

    /** Coalesces bursts of events (streaming tool output, notification storms). */
    private void requestAgendaRefresh() {
        mainHandler.removeCallbacks(agendaRefreshRunnable);
        mainHandler.postDelayed(agendaRefreshRunnable, 160L);
    }

    private void scheduleAgendaRefresh() {
        if (isFinishing() || isDestroyed()) return;
        final int generation = agendaGeneration.incrementAndGet();
        final Map<String, Long> questionTimes = new HashMap<>();
        for (AgentRun run : AgentRuntime.get(this).allRuns()) {
            if (run == null) continue;
            questionTimes.put(run.getSessionId(), run.getCreatedAt());
        }
        for (AgentTask task : tasks) {
            if (task == null || task.controller == null) continue;
            questionTimes.put(task.controller.getSessionId(), task.createdAt);
        }
        final String weather = AgendaFeed.weatherLine(this, homeWeatherTemp, homeWeatherCondition);
        final Map<String, String> weatherDays = new HashMap<>(homeWeatherDays);
        final MiniAppStore store = miniAppStore;
        final AgentSurfaceStore surfaces = surfaceStore;
        final NotificationCenter center = notificationCenter;
        try {
            agendaWorker.execute(() -> {
                if (generation != agendaGeneration.get()) return;
                AgendaFeed feed;
                try {
                    feed = AgendaFeed.build(store, surfaces, center, questionTimes, weather, weatherDays);
                } catch (Throwable error) {
                    Log.w(TAG, "Unable to build agenda", error);
                    return;
                }
                if (generation != agendaGeneration.get()) return;
                final AgendaFeed built = feed;
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (generation != agendaGeneration.get()) return;
                    if (agendaHome != null) agendaHome.setFeed(built);
                });
            });
        } catch (RuntimeException ignored) {
        }
    }

    // ------------------------------------------------------------------
    // App list (horizontal swipe) + alphabet rail
    // ------------------------------------------------------------------

    private void setupSearch() {
        appIndexAdapter = new AppIndexAdapter(new AppIndexAdapter.Listener() {
            @Override
            public void onOpen(AppEntry entry) {
                openApp(entry);
            }

            @Override
            public void onToggleFavorite(AppEntry entry) {
                toggleFavorite(entry);
            }
        }, new AppIndexAdapter.SearchListener() {
            @Override
            public void onSearchActivate() {
                activateSearch();
            }

            @Override
            public void onSearchQuery(String query) {
                updateResults(query);
                if (resultsList != null) resultsList.scrollToPosition(0);
            }

            @Override
            public void onSearchClose() {
                closeSearchMode();
            }

            @Override
            public void onSearchSubmit() {
                if (!currentResults.isEmpty()) openApp(currentResults.get(0));
                else hideKeyboard(searchInput);
            }

            @Override
            public void onSearchFocus(EditText input) {
                searchInput = input;
                if (searchMode) showKeyboard(input);
            }

            @Override
            public void onSearchInput(EditText input) {
                searchInput = input;
            }
        });
        resultsList.setLayoutManager(new LinearLayoutManager(this));
        resultsList.setAdapter(appIndexAdapter);
        resultsList.setItemAnimator(null);
        resultsList.setHasFixedSize(true);
        resultsList.setOverScrollMode(View.OVER_SCROLL_NEVER);

        alphabetRail.setListener(new AlphabetRailView.Listener() {
            @Override
            public void onScrub(float position) {
                scrubAppList(position);
            }

            @Override
            public void onLetter(String letter) {
                scrubTracking = false;
                syncAlphabetRail();
            }

            @Override
            public void onSearch() {
                activateSearch();
            }
        });

        resultsList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                syncAlphabetRail();
            }
        });
        resultsList.addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        updateAppListBottomPadding());
        resultsList.post(this::updateAppListBottomPadding);
        resultsList.addOnItemTouchListener(new RecyclerView.OnItemTouchListener() {
            private float downX;
            private float downY;
            private boolean intercepting;

            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = e.getX();
                    downY = e.getY();
                    intercepting = false;
                } else if (action == MotionEvent.ACTION_MOVE && !intercepting) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (Math.abs(dx) > dp(22) && Math.abs(dx) > Math.abs(dy) * 1.35f) {
                        intercepting = true;
                        return true;
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    intercepting = false;
                }
                return false;
            }

            @Override
            public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_UP) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (Math.abs(dx) > dp(48) && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                        closeOverlay();
                    }
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    intercepting = false;
                }
            }

            @Override
            public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {
            }
        });
    }

    private void setupOverlay() {
        if (scrim != null) scrim.setOnClickListener(view -> closeOverlay());
        root.setPullEnabled(false);
        root.setListener(new SearchOverlayLayout.Listener() {
            @Override
            public void onProgress(float progress) {
                if (homeLayer != null) {
                    homeLayer.setImportantForAccessibility(progress > 0.5f
                            ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                }
            }

            @Override
            public boolean onSwipeUp(float startX, float startY) {
                return false;
            }

            @Override
            public boolean onEdgeSeekStart(boolean leftSide, float rawY) {
                return startEdgeSeek(leftSide, rawY);
            }

            @Override
            public void onEdgeSeekMove(boolean leftSide, float rawY) {
                moveEdgeSeek(rawY);
            }

            @Override
            public void onEdgeSeekEnd(boolean leftSide, float rawY) {
                endEdgeSeek(rawY);
            }

            @Override
            public void onOpened() {
                resetSearchMode();
                applyHomeSystemBars();
                updateSystemGestureExclusion();
                if (!seekOpening) animateAppListIn();
            }

            @Override
            public void onClosed() {
                scrubTracking = false;
                seekOpening = false;
                seekGestureActive = false;
                seekScrubbing = false;
                if (root != null) root.setBackgroundColor(getColor(R.color.cream));
                resetSearchMode();
                hideAlphabetRailNow();
                currentResults.clear();
                if (appIndexAdapter != null) appIndexAdapter.clear();
                alphabetRail.setLetters(new ArrayList<>());
                alphabetRail.setVisibility(View.GONE);
                if (resultsCard != null) resultsCard.setVisibility(View.GONE);
                if (resultsList != null) resultsList.setAlpha(1f);
                applyHomeSystemBars();
                updateSystemGestureExclusion();
            }
        });
    }

    private boolean canOpenAppIndexFromHome() {
        return root != null && root.getProgress() <= 0.01f
                && !toolsOpen && !searchMode && !surfaceFullOpen && openTask == null
                && !internalPageOpen
                && (detailSheet == null || !detailSheet.isShowing())
                && (homeDrawer == null || !homeDrawer.isOpenOrDragging())
                && homeLayer != null && homeLayer.getVisibility() == View.VISIBLE;
    }

    private void openAppIndexFromHome() {
        if (!canOpenAppIndexFromHome()) return;
        appIndexLeftHanded = true;
        applyAppIndexRailPosition(true);
        resetSearchMode();
        if (appIndexAdapter != null) {
            appIndexAdapter.setSearchMode(false);
            appIndexAdapter.setSearchQuery("");
        }
        hideKeyboard(searchInput);
        searchInput = null;
        updateResults("");
        root.openOverlay();
    }

    /**
     * Opens the index on a vertical drag from the left or right screen edge and
     * lets the same finger scrub the alphabet rail, which appears on that side.
     */
    private boolean startEdgeSeek(boolean leftSide, float rawY) {
        if (!canOpenAppIndexFromHome()) return false;
        appIndexLeftHanded = leftSide;
        applyAppIndexRailPosition(leftSide);
        resetSearchMode();
        if (appIndexAdapter != null) {
            appIndexAdapter.setSearchMode(false);
            appIndexAdapter.setSearchQuery("");
        }
        hideKeyboard(searchInput);
        searchInput = null;
        updateResults("");
        if (resultsList != null) {
            resultsList.setAlpha(1f);
            resultsList.scrollToPosition(0);
        }
        seekGestureActive = true;
        seekScrubbing = false;
        pendingSeekRawY = rawY;
        seekScrubAttempts = 0;
        seekOpening = true;
        root.openImmediately();
        seekOpening = false;
        if (alphabetRail != null) {
            alphabetRail.setAlpha(1f);
            alphabetRail.post(this::beginSeekScrub);
        }
        updateSystemGestureExclusion();
        return true;
    }

    private void moveEdgeSeek(float rawY) {
        if (!seekGestureActive) return;
        pendingSeekRawY = rawY;
        if (seekScrubbing && alphabetRail != null) {
            alphabetRail.externalScrubTo(rawYToRail(rawY));
        }
    }

    private void endEdgeSeek(float rawY) {
        if (!seekGestureActive) return;
        pendingSeekRawY = rawY;
        seekGestureActive = false;
        if (seekScrubbing && alphabetRail != null) {
            alphabetRail.externalScrubTo(rawYToRail(rawY));
            alphabetRail.endExternalScrub();
            seekScrubbing = false;
        }
    }

    /** Runs on the first frame where the index and its rail have a size. */
    private void beginSeekScrub() {
        if (alphabetRail == null || alphabetRail.getVisibility() != View.VISIBLE
                || !alphabetRail.hasLetters()) {
            return;
        }
        if ((alphabetRail.getWidth() <= 0 || alphabetRail.getHeight() <= 0)
                && seekScrubAttempts < 6) {
            seekScrubAttempts++;
            alphabetRail.post(this::beginSeekScrub);
            return;
        }
        alphabetRail.setAlpha(1f);
        alphabetRail.beginExternalScrub(rawYToRail(pendingSeekRawY));
        seekScrubbing = true;
        // A very fast flick may finish before layout; settle on the letter.
        if (!seekGestureActive) {
            alphabetRail.endExternalScrub();
            seekScrubbing = false;
        }
    }

    private float rawYToRail(float rawY) {
        if (alphabetRail == null) return 0f;
        int[] location = new int[2];
        alphabetRail.getLocationOnScreen(location);
        return rawY - location[1];
    }

    private void closeOverlay() {
        if (root != null) root.closeOverlay();
    }

    private void armIdleReturn() {
        mainHandler.removeCallbacks(idleReturnRunnable);
        if (activityResumed) {
            mainHandler.postDelayed(idleReturnRunnable, IDLE_RETURN_TODAY_MS);
        }
    }

    /** After a quiet period on the home screen, bring the agenda back to today. */
    private void onIdleTimeout() {
        if (isFinishing() || isDestroyed() || !activityResumed) return;
        if (touchInProgress || (homeVoiceInput != null && homeVoiceInput.isRecording())) {
            armIdleReturn();
            return;
        }
        if (agendaHome != null && homeLayer != null
                && homeLayer.getVisibility() == View.VISIBLE
                && !toolsOpen && !surfaceFullOpen && openTask == null) {
            agendaHome.returnToToday();
        }
        armIdleReturn();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touchInProgress = true;
                armIdleReturn();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                touchInProgress = false;
                armIdleReturn();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void updateSystemGestureExclusion() {
        if (root == null) return;
        int width = root.getWidth();
        int height = root.getHeight();
        if (width <= 0 || height <= 0) return;
        int edge = dp(48);
        boolean indexOpen = root.getProgress() > 0.01f;
        if (indexOpen) {
            // Protect only the rail side; the other edge stays available as
            // the system back gesture for closing the index.
            List<Rect> rects = new ArrayList<>(1);
            rects.add(appIndexLeftHanded
                    ? new Rect(0, 0, edge, height)
                    : new Rect(width - edge, 0, width, height));
            root.setSystemGestureExclusionRects(rects);
            return;
        }
        if (internalPageOpen) {
            root.setSystemGestureExclusionRects(new ArrayList<>());
            return;
        }
        boolean homeChrome = homeLayer != null
                && homeLayer.getVisibility() == View.VISIBLE
                && !toolsOpen && !surfaceFullOpen && openTask == null
                && (detailSheet == null || !detailSheet.isShowing())
                && (homeDrawer == null || !homeDrawer.isOpenOrDragging());
        if (!homeChrome) {
            root.setSystemGestureExclusionRects(new ArrayList<>());
            return;
        }
        List<Rect> rects = new ArrayList<>(2);
        rects.add(new Rect(0, 0, edge, height));
        rects.add(new Rect(width - edge, 0, width, height));
        root.setSystemGestureExclusionRects(rects);
    }

    private void updateResults(String rawQuery) {
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (appIndexAdapter == null) return;
        List<AppEntry> shown = new ArrayList<>();
        appIndexAdapter.setSearchMode(searchMode);
        if (query.isEmpty()) {
            List<AppEntry> alphabetical = alphabeticalApps();
            if (searchMode) {
                shown.addAll(alphabetical);
                appIndexAdapter.submitApps(alphabetical, false, null);
            } else {
                List<AppEntry> pinned = favoriteEntries();
                shown.addAll(pinned);
                for (AppEntry app : alphabetical) {
                    if (!isFavorite(app)) shown.add(app);
                }
                appIndexAdapter.submitApps(alphabetical, true, pinned);
            }
        } else {
            Map<AppEntry, Integer> scores = new HashMap<>();
            String[] terms = query.split("[\\s,，]+");
            for (AppEntry app : allApps) {
                int score = app.score(query);
                for (String term : terms) {
                    if (term.length() >= 2 && !term.equals(query)) {
                        score = Math.max(score, app.score(term));
                    }
                }
                if (score >= 0) {
                    scores.put(app, score);
                    shown.add(app);
                }
            }
            shown.sort((a, b) -> {
                int scoreA = scores.getOrDefault(a, -1);
                int scoreB = scores.getOrDefault(b, -1);
                if (scoreA != scoreB) return Integer.compare(scoreB, scoreA);
                return collator.compare(a.label, b.label);
            });
            appIndexAdapter.submitApps(shown, false, null);
        }
        currentResults.clear();
        currentResults.addAll(shown);

        List<String> sections = query.isEmpty() && !searchMode
                ? appIndexAdapter.sectionLetters() : new ArrayList<>();
        alphabetRail.setLetters(sections);
        boolean empty = shown.isEmpty();
        boolean showRail = !empty && sections.size() > 1 && !searchMode;
        alphabetRail.setVisibility(showRail ? View.VISIBLE : View.GONE);
        if (showRail) showAlphabetRail();
        else hideAlphabetRailNow();
        resultsList.setVisibility(empty ? View.GONE : View.VISIBLE);
        noResults.setVisibility(empty ? View.VISIBLE : View.GONE);
        resultsCard.setVisibility(View.VISIBLE);
        updateSystemGestureExclusion();
    }

    private int appRowHeightPx() {
        return dp(APP_ROW_HEIGHT_DP);
    }

    private int appHeaderHeightPx() {
        return dp(APP_HEADER_HEIGHT_DP);
    }

    private void activateSearch() {
        if (searchMode) return;
        searchMode = true;
        hideAlphabetRailNow();
        if (appIndexAdapter != null) {
            appIndexAdapter.setSearchMode(true);
            appIndexAdapter.setSearchQuery("");
        }
        searchInput = null;
        updateResults("");
        resultsList.scrollToPosition(0);
        resultsList.post(() -> {
            if (searchMode && appIndexAdapter != null) appIndexAdapter.requestSearchFocus();
        });
    }

    private void closeSearchMode() {
        if (!searchMode) return;
        searchMode = false;
        hideKeyboard(searchInput);
        if (searchInput != null) searchInput.clearFocus();
        if (appIndexAdapter != null) {
            appIndexAdapter.setSearchMode(false);
            appIndexAdapter.setSearchQuery("");
        }
        searchInput = null;
        updateResults("");
        showAlphabetRail();
    }

    private void resetSearchMode() {
        searchMode = false;
        hideKeyboard(searchInput);
        if (searchInput != null) searchInput.clearFocus();
        if (appIndexAdapter != null) {
            appIndexAdapter.setSearchMode(false);
            appIndexAdapter.setSearchQuery("");
        }
        searchInput = null;
    }

    private void applyAppIndexRailPosition(boolean leftHanded) {
        if (alphabetRail != null) {
            FrameLayout.LayoutParams params =
                    (FrameLayout.LayoutParams) alphabetRail.getLayoutParams();
            params.gravity = (leftHanded ? Gravity.START : Gravity.END) | Gravity.BOTTOM;
            params.leftMargin = leftHanded ? dp(2) : 0;
            params.rightMargin = leftHanded ? 0 : dp(2);
            params.bottomMargin = appIndexRailBottomOffset();
            alphabetRail.setLayoutParams(params);
            alphabetRail.setLeftHanded(leftHanded);
        }
        if (resultsList != null) {
            int gutter = dp(72);
            resultsList.setPadding(leftHanded ? gutter : 0,
                    resultsList.getPaddingTop(),
                    leftHanded ? 0 : gutter,
                    resultsList.getPaddingBottom());
        }
    }

    /** The rail's bottom edge sits 1/8 of the content height above the bottom. */
    private int appIndexRailBottomOffset() {
        int height = 0;
        if (alphabetRail != null && alphabetRail.getParent() instanceof View) {
            height = ((View) alphabetRail.getParent()).getHeight();
        }
        if (height <= 0) height = getResources().getDisplayMetrics().heightPixels;
        return height / 8;
    }

    private void scrubAppList(float position) {
        if (resultsList == null || appIndexAdapter == null) return;
        List<String> letters = appIndexAdapter.sectionLetters();
        if (letters.isEmpty()) return;
        if (!scrubTracking) {
            scrubTracking = true;
            resultsList.stopScroll();
            scrubTrackedOffset = currentAppListOffset();
        }
        int count = letters.size();
        float p = Math.max(0f, Math.min(count - 1, position));
        int index = (int) Math.floor(p);
        int next = Math.min(index + 1, count - 1);
        float fraction = p - index;
        int range = appListScrollRange();
        int[] targets = scrubSectionTargets(letters, range);
        int target = Math.round(targets[index] + (targets[next] - targets[index]) * fraction);
        target = Math.max(0, Math.min(range, target));
        int delta = target - scrubTrackedOffset;
        scrubTrackedOffset = target;
        if (delta != 0) resultsList.scrollBy(0, delta);
        showAlphabetRail();
    }

    private int[] scrubSectionTargets(List<String> letters, int range) {
        int count = letters.size();
        int[] mapped = new int[count];
        if (range <= 0) return mapped;
        int top = resultsList.getPaddingTop();
        int anchor = Math.round(resultsList.getHeight() / 3f);
        float[] desired = new float[count];
        for (int i = 0; i < count; i++) {
            int content = appIndexAdapter.offsetForLetter(letters.get(i),
                    appRowHeightPx(), appHeaderHeightPx(), dp(64));
            desired[i] = content < 0 ? 0f : Math.max(0f, content + top - anchor);
        }
        int tail = count;
        for (int i = 0; i < count; i++) {
            if (desired[i] > range) {
                tail = i;
                break;
            }
            mapped[i] = Math.min(range, Math.round(desired[i]));
        }
        if (tail >= count) return mapped;
        int prev = tail - 1;
        float baseRaw = prev >= 0 ? desired[prev] : desired[0];
        float baseMapped = prev >= 0 ? mapped[prev] : 0f;
        float endRaw = desired[count - 1];
        float span = endRaw - baseRaw;
        if (span <= 0.5f) {
            for (int i = tail; i < count; i++) mapped[i] = range;
        } else {
            for (int i = tail; i < count; i++) {
                float t = Math.max(0f, Math.min(1f, (desired[i] - baseRaw) / span));
                mapped[i] = Math.round(baseMapped + (range - baseMapped) * t);
            }
            mapped[count - 1] = range;
            for (int i = tail + 1; i < count; i++) {
                if (mapped[i] < mapped[i - 1]) mapped[i] = mapped[i - 1];
            }
            mapped[count - 1] = range;
        }
        return mapped;
    }

    private int appListScrollRange() {
        if (resultsList == null || appIndexAdapter == null) return 0;
        int content = appIndexAdapter.totalContentHeightPx(
                appRowHeightPx(), appHeaderHeightPx(), dp(64));
        int viewport = resultsList.getHeight()
                - resultsList.getPaddingTop() - resultsList.getPaddingBottom();
        return Math.max(0, content - viewport);
    }

    private int currentAppListOffset() {
        if (resultsList == null || appIndexAdapter == null) return 0;
        RecyclerView.LayoutManager manager = resultsList.getLayoutManager();
        if (!(manager instanceof LinearLayoutManager)) {
            return resultsList.computeVerticalScrollOffset();
        }
        LinearLayoutManager linear = (LinearLayoutManager) manager;
        int position = linear.findFirstVisibleItemPosition();
        if (position == RecyclerView.NO_POSITION) {
            return resultsList.computeVerticalScrollOffset();
        }
        View first = linear.findViewByPosition(position);
        if (first == null) return resultsList.computeVerticalScrollOffset();
        int content = appIndexAdapter.offsetForPosition(position,
                appRowHeightPx(), appHeaderHeightPx(), dp(64));
        return Math.max(0, content - (first.getTop() - resultsList.getPaddingTop()));
    }

    private void updateAppListBottomPadding() {
        if (resultsList == null) return;
        int padding = dp(16);
        if (resultsList.getPaddingBottom() == padding) return;
        resultsList.setPadding(resultsList.getPaddingLeft(), resultsList.getPaddingTop(),
                resultsList.getPaddingRight(), padding);
    }

    private void syncAlphabetRail() {
        if (resultsList == null || alphabetRail == null || appIndexAdapter == null) return;
        if (alphabetRail.isTouching()) return;
        if (searchMode) {
            hideAlphabetRailNow();
            return;
        }
        int anchor = Math.round(resultsList.getHeight() / 3f);
        int closest = Integer.MAX_VALUE;
        View centerChild = null;
        for (int i = 0; i < resultsList.getChildCount(); i++) {
            View child = resultsList.getChildAt(i);
            if (child == null) continue;
            int childCenter = (child.getTop() + child.getBottom()) / 2;
            int distance = Math.abs(childCenter - anchor);
            if (distance < closest) {
                closest = distance;
                centerChild = child;
            }
        }
        if (centerChild == null) return;
        int position = resultsList.getChildAdapterPosition(centerChild);
        if (position == RecyclerView.NO_POSITION) return;
        String letter = appIndexAdapter.letterForPosition(position);
        if (letter == null) return;
        int index = appIndexAdapter.sectionIndex(letter);
        if (index < 0) return;
        alphabetRail.setActivePosition(index);
        showAlphabetRail();
    }

    private void showAlphabetRail() {
        if (alphabetRail == null || searchMode
                || alphabetRail.getVisibility() != View.VISIBLE) return;
        alphabetRail.animate().cancel();
        if (alphabetRail.getAlpha() < 1f) {
            alphabetRail.animate().alpha(1f).setDuration(140L).start();
        } else {
            alphabetRail.setAlpha(1f);
        }
    }

    private void hideAlphabetRailNow() {
        if (alphabetRail == null) return;
        alphabetRail.cancelTouch();
        alphabetRail.animate().cancel();
        alphabetRail.setAlpha(0f);
    }

    private void animateAppListIn() {
        if (resultsList == null) return;
        resultsList.animate().cancel();
        resultsList.setAlpha(1f);
        resultsList.scrollToPosition(0);
        resultsList.post(() -> {
            RecyclerView.LayoutManager manager = resultsList.getLayoutManager();
            if (manager instanceof LinearLayoutManager) {
                ((LinearLayoutManager) manager).scrollToPositionWithOffset(0, 0);
            }
            syncAlphabetRail();
        });
    }

    private List<AppEntry> alphabeticalApps() {
        List<AppEntry> sorted = new ArrayList<>(allApps);
        sorted.sort((a, b) -> {
            String sectionA = a.sectionLetter();
            String sectionB = b.sectionLetter();
            boolean hashA = "#".equals(sectionA);
            boolean hashB = "#".equals(sectionB);
            if (hashA != hashB) return hashA ? 1 : -1;
            int bySection = sectionA.compareTo(sectionB);
            if (bySection != 0) return bySection;
            return collator.compare(a.label, b.label);
        });
        return sorted;
    }

    private static String favoriteKey(AppEntry app) {
        return app == null ? "" : app.component.flattenToString();
    }

    private boolean isFavorite(AppEntry app) {
        return app != null && favoriteApps.contains(favoriteKey(app));
    }

    private List<AppEntry> favoriteEntries() {
        List<AppEntry> entries = new ArrayList<>();
        for (String key : new ArrayList<>(favoriteApps)) {
            for (AppEntry app : allApps) {
                if (favoriteKey(app).equals(key)) {
                    entries.add(app);
                    break;
                }
            }
        }
        return entries;
    }

    private void loadFavorites() {
        favoriteApps.clear();
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String raw = preferences.getString(PREF_APP_FAVORITES, "[]");
        try {
            JSONArray saved = new JSONArray(raw);
            for (int i = 0; i < saved.length(); i++) {
                String key = saved.optString(i, "");
                if (!key.isEmpty() && !favoriteApps.contains(key)) favoriteApps.add(key);
            }
        } catch (Exception ignored) {
        }
    }

    private void saveFavorites() {
        JSONArray saved = new JSONArray();
        for (String key : favoriteApps) saved.put(key);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit().putString(PREF_APP_FAVORITES, saved.toString()).apply();
    }

    private void toggleFavorite(AppEntry app) {
        if (app == null) return;
        String key = favoriteKey(app);
        boolean pinned;
        if (favoriteApps.remove(key)) {
            pinned = false;
        } else {
            favoriteApps.add(key);
            pinned = true;
        }
        saveFavorites();
        resultsList.post(() -> updateResults(currentSearchQuery()));
        Toast.makeText(this, pinned ? "PINNED TO TOP" : "UNPINNED", Toast.LENGTH_SHORT).show();
    }

    private String currentSearchQuery() {
        return searchInput == null ? "" : searchInput.getText().toString();
    }

    private void loadApps() {
        if (appLoader.isShutdown()) return;
        final int generation = ++loadGeneration;
        final Context appContext = getApplicationContext();
        try {
            appLoader.execute(() -> {
                List<AppEntry> loaded;
                try {
                    loaded = AppRepository.load(appContext);
                } catch (RuntimeException error) {
                    Log.e(TAG, "Unable to load launcher apps", error);
                    loaded = new ArrayList<>();
                }
                final List<AppEntry> result = loaded;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || generation != loadGeneration) return;
                    allApps.clear();
                    allApps.addAll(result);
                    updateResults(currentSearchQuery());
                });
            });
        } catch (RuntimeException error) {
            Log.e(TAG, "Unable to queue app load", error);
        }
    }

    private void openApp(AppEntry entry) {
        if (entry == null) return;
        hideKeyboard(searchInput);
        if (searchInput != null) searchInput.clearFocus();
        if (root != null) root.closeImmediately();
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(entry.component)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(intent);
            NotificationCenter.getInstance(this)
                    .noteForegroundPackage(entry.component.getPackageName());
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to launch " + entry.component.flattenToShortString(), error);
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show();
        }
    }

    private void registerPackageReceiver() {
        if (receiverRegistered) return;
        packageReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                mainHandler.removeCallbacks(appReloadRunnable);
                mainHandler.postDelayed(appReloadRunnable, 450L);
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageReceiver, filter);
        }
        receiverRegistered = true;
    }

    // ------------------------------------------------------------------
    // Weather
    // ------------------------------------------------------------------

    private void purgeIpWeatherIfNeeded() {
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (WEATHER_SOURCE_DEVICE.equals(preferences.getString(PREF_WEATHER_SOURCE, ""))) return;
        preferences.edit()
                .remove(PREF_WEATHER_TEMP)
                .remove(PREF_WEATHER_LOCATION)
                .remove(PREF_WEATHER_CONDITION)
                .remove(PREF_WEATHER_CODE)
                .remove(PREF_WEATHER_TIME)
                .remove(PREF_WEATHER_DAYS)
                .apply();
    }

    private void loadCachedWeather() {
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        homeWeatherTemp = preferences.getString(PREF_WEATHER_TEMP, "--°C");
        homeWeatherCondition = preferences.getString(PREF_WEATHER_CONDITION, "");
        homeWeatherCode = preferences.getInt(PREF_WEATHER_CODE, -1);
        homeWeatherDays.clear();
        String savedDays = preferences.getString(PREF_WEATHER_DAYS, "");
        if (!savedDays.isEmpty()) {
            try {
                JSONObject days = new JSONObject(savedDays);
                Iterator<String> keys = days.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    String line = days.optString(key, "").trim();
                    if (!key.isEmpty() && !line.isEmpty()) homeWeatherDays.put(key, line);
                }
            } catch (Exception ignored) {
            }
        }
        scheduleAgendaRefresh();
    }

    private void applyWeatherDays(@Nullable List<WeatherClient.Day> days) {
        homeWeatherDays.clear();
        if (days == null) return;
        for (WeatherClient.Day day : days) {
            if (day == null || day.date == null || day.date.isEmpty()) continue;
            String line = AgendaFeed.weatherLine(this, day.temperature, day.condition);
            if (!line.isEmpty()) homeWeatherDays.put(day.date, line);
        }
    }

    private static String encodeWeatherDays(Context context, List<WeatherClient.Day> days) {
        if (days == null || days.isEmpty()) return "";
        JSONObject object = new JSONObject();
        for (WeatherClient.Day day : days) {
            if (day == null || day.date == null || day.date.isEmpty()) continue;
            String line = AgendaFeed.weatherLine(context, day.temperature, day.condition);
            if (line.isEmpty()) continue;
            try {
                object.put(day.date, line);
            } catch (Exception ignored) {
            }
        }
        return object.length() == 0 ? "" : object.toString();
    }

    private void showWeather(String temperature, String condition, int code) {
        homeWeatherTemp = temperature == null ? "--°C" : temperature;
        homeWeatherCondition = condition == null ? "" : condition;
        homeWeatherCode = code;
        scheduleAgendaRefresh();
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void refreshWeatherIfStale() {
        if (weatherLoading || !hasLocationPermission()) return;
        final SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        long last = preferences.getLong(PREF_WEATHER_TIME, 0L);
        boolean deviceSourced = WEATHER_SOURCE_DEVICE.equals(
                preferences.getString(PREF_WEATHER_SOURCE, ""));
        if (deviceSourced && last > 0L && System.currentTimeMillis() - last < WEATHER_REFRESH_MS
                && !preferences.getString(PREF_WEATHER_DAYS, "").isEmpty()) {
            return;
        }
        weatherLoading = true;
        final Context appContext = getApplicationContext();
        try {
            weatherLoader.execute(() -> {
                WeatherClient.Weather weather = null;
                try {
                    weather = WeatherClient.fetch(appContext);
                } catch (Throwable error) {
                    Log.w(TAG, "Unable to fetch weather", error);
                }
                if (weather != null) {
                    SharedPreferences.Editor editor = preferences.edit()
                            .putString(PREF_WEATHER_TEMP, weather.temperature)
                            .putString(PREF_WEATHER_CONDITION, weather.condition)
                            .putInt(PREF_WEATHER_CODE, weather.code)
                            .putString(PREF_WEATHER_SOURCE, WEATHER_SOURCE_DEVICE)
                            .putString(PREF_WEATHER_DAYS, encodeWeatherDays(appContext, weather.days))
                            .putLong(PREF_WEATHER_TIME, weather.fetchedAt);
                    if (!weather.location.isEmpty()) {
                        editor.putString(PREF_WEATHER_LOCATION, weather.location);
                    }
                    editor.apply();
                }
                final WeatherClient.Weather fetched = weather;
                runOnUiThread(() -> {
                    weatherLoading = false;
                    if (!isFinishing() && !isDestroyed() && fetched != null) {
                        applyWeatherDays(fetched.days);
                        showWeather(fetched.temperature, fetched.condition, fetched.code);
                    }
                });
            });
        } catch (RuntimeException error) {
            weatherLoading = false;
        }
    }

    // ------------------------------------------------------------------
    // Wallpapers (unchanged versioned one-shot syncs)
    // ------------------------------------------------------------------

    private void syncSystemWallpaperOnce() {
        final SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (preferences.getInt(KEY_WALLPAPER_VERSION, 0) >= WALLPAPER_VERSION) return;
        if (appLoader.isShutdown()) return;
        final Context appContext = getApplicationContext();
        try {
            appLoader.execute(() -> {
                boolean applied = SolidWallpaper.apply(appContext);
                if (applied) {
                    runOnUiThread(() -> preferences.edit()
                            .putInt(KEY_WALLPAPER_VERSION, WALLPAPER_VERSION).apply());
                }
            });
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to queue wallpaper sync", error);
        }
    }

    private void syncLockWallpaperOnce() {
        final SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (preferences.getInt(KEY_LOCK_WALLPAPER_VERSION, 0) >= LOCK_WALLPAPER_VERSION) return;
        if (appLoader.isShutdown()) return;
        final Context appContext = getApplicationContext();
        try {
            appLoader.execute(() -> {
                boolean applied = LockWallpaper.apply(appContext);
                if (applied) {
                    runOnUiThread(() -> preferences.edit()
                            .putInt(KEY_LOCK_WALLPAPER_VERSION, LOCK_WALLPAPER_VERSION).apply());
                }
            });
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to queue lock wallpaper sync", error);
        }
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override
    protected void onStart() {
        super.onStart();
        lifecycleRegistry.setCurrentState(Lifecycle.State.STARTED);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (homeDrawer != null) homeDrawer.post(homeDrawer::refreshScreenMetrics);
        if (agendaHome != null) agendaHome.post(agendaHome::requestBackdropCapture);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        if (homeDrawer != null) homeDrawer.post(homeDrawer::refreshScreenMetrics);
        armIdleReturn();
        lifecycleRegistry.setCurrentState(Lifecycle.State.RESUMED);
        applyHomeSystemBars();
        updateKeepScreenOn();
        AgentRuntime runtime = AgentRuntime.get(this);
        runtime.resumePending();
        runtime.syncService();
        AgentNotificationListener.setListener(notificationListener);
        absorbExistingNotifications();
        refreshWeatherIfStale();
        LocationTracker.get(this).start();
        LocationTracker.get(this).captureNow();
        UsageArchive.get(this).syncAsync();
        PhotoLibrary.get(this).start();
        NotificationAnalyzer.get(this).backfillExisting();
        if (glyphController != null) glyphController.onResume();
        mainHandler.removeCallbacks(clockRunnable);
        mainHandler.post(clockRunnable);
        excludeFromRecents();
        mainHandler.removeCallbacks(permissionCheckRunnable);
        mainHandler.postDelayed(permissionCheckRunnable, 900L);
        mainHandler.postDelayed(this::maybeStartLauncherSession, 400L);
        if (!threadsRestored && hasWindowFocus()) {
            threadsRestored = true;
            mainHandler.postDelayed(this::restoreThreads, 260L);
        }
        scheduleAgendaRefresh();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        updateKeepScreenOn();
        if (root != null && root.getProgress() > 0.01f) {
            root.closeImmediately();
            updateSystemGestureExclusion();
        }
        if (homeDrawer != null) homeDrawer.closeImmediately();
        if (internalPageOpen) closeInternalPage();
        touchInProgress = false;
        mainHandler.removeCallbacks(clockRunnable);
        mainHandler.removeCallbacks(idleReturnRunnable);
        if (homeVoiceInput != null && homeVoiceInput.isRecording()) homeVoiceInput.cancel();
        lifecycleRegistry.setCurrentState(Lifecycle.State.STARTED);
        AgentNotificationListener.setListener(null);
        if (launcherSessionOpen) {
            UsageArchive.get(this).launcherClosed();
            launcherSessionOpen = false;
        }
        persistThreads();
        if (glyphController != null) glyphController.onPause();
        super.onPause();
    }

    @Override
    protected void onStop() {
        lifecycleRegistry.setCurrentState(Lifecycle.State.CREATED);
        super.onStop();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyHomeSystemBars();
            AgentRuntime.get(this).resumePending();
            updateKeepScreenOn();
            if (!threadsRestored) {
                threadsRestored = true;
                mainHandler.postDelayed(this::restoreThreads, 300L);
            }
            mainHandler.postDelayed(this::maybeStartLauncherSession, 400L);
        }
    }

    private void maybeStartLauncherSession() {
        if (launcherSessionOpen || isFinishing() || isDestroyed()) return;
        if (!activityResumed || !hasWindowFocus()) return;
        UsageArchive.get(this).launcherOpened();
        launcherSessionOpen = true;
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (root != null && root.getProgress() > 0.01f) {
            root.closeImmediately();
            updateSystemGestureExclusion();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        excludeFromRecents();
        if (isHomeIntent(intent)) {
            if (internalPageOpen) closeInternalPage();
            if (detailSheet != null && detailSheet.isShowing()) detailSheet.hide();
            if (toolsOpen) closeTools();
            if (surfaceFullOpen) closeSurfaceFullPage();
            if (openTask != null) closeTask();
            if (root != null && root.getProgress() > 0.01f) root.closeImmediately();
        }
    }

    private static boolean isHomeIntent(Intent intent) {
        return intent != null
                && Intent.ACTION_MAIN.equals(intent.getAction())
                && intent.getCategories() != null
                && intent.getCategories().contains(Intent.CATEGORY_HOME);
    }

    private void excludeFromRecents() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setTaskDescription(new android.app.ActivityManager.TaskDescription.Builder()
                        .build());
            }
        } catch (RuntimeException ignored) {
        }
    }

    private boolean isBusyForPermissionPrompt() {
        return toolsOpen || surfaceFullOpen || openTask != null || internalPageOpen
                || (detailSheet != null && detailSheet.isShowing())
                || (root != null && root.getProgress() > 0.01f);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSION_AUDIT) {
            if (hasLocationPermission()) refreshWeatherIfStale();
            mainHandler.removeCallbacks(permissionCheckRunnable);
            mainHandler.postDelayed(permissionCheckRunnable, 700L);
            return;
        }
        if (requestCode == REQUEST_AUDIO_PERMISSION) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "权限已开启，按住麦克风说话", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "没有麦克风权限", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void checkPermissions() {
        if (isFinishing() || isDestroyed() || permissionDialogShowing) return;
        if (isBusyForPermissionPrompt()) return;
        List<PermissionAudit.Need> all = PermissionAudit.missing(this);
        if (all.isEmpty()) return;
        long now = System.currentTimeMillis();
        List<PermissionAudit.Need> pending = new ArrayList<>();
        for (PermissionAudit.Need need : all) {
            Long until = permissionSkips.get(need.key);
            if (until != null && until > now) continue;
            pending.add(need);
        }
        if (pending.isEmpty()) return;
        showPermissionAudit(pending);
    }

    private void showPermissionAudit(List<PermissionAudit.Need> missing) {
        permissionDialogShowing = true;
        StringBuilder message = new StringBuilder();
        message.append("缺少 ").append(missing.size()).append(" 项权限：\n\n");
        for (PermissionAudit.Need need : missing) {
            message.append("• ").append(need.label);
            if (need.reason != null && !need.reason.isEmpty()) {
                message.append(" · ").append(need.reason);
            }
            message.append('\n');
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("需要权限")
                .setMessage(message.toString().trim())
                .setPositiveButton("去授权", (d, which) -> {
                    permissionDialogShowing = false;
                    PermissionAudit.Need first = missing.get(0);
                    permissionSkips.put(first.key,
                            System.currentTimeMillis() + 2L * 60L * 1000L);
                    PermissionAudit.request(MainActivity.this, first);
                })
                .setNegativeButton("稍后", (d, which) -> {
                    permissionDialogShowing = false;
                    skipPermissions(missing, 15L * 60L * 1000L);
                })
                .setOnCancelListener(d -> {
                    permissionDialogShowing = false;
                    skipPermissions(missing, 15L * 60L * 1000L);
                })
                .create();
        dialog.setOnDismissListener(d -> permissionDialogShowing = false);
        dialog.show();
    }

    private void skipPermissions(List<PermissionAudit.Need> missing, long duration) {
        long until = System.currentTimeMillis() + duration;
        for (PermissionAudit.Need need : missing) permissionSkips.put(need.key, until);
    }

    // ------------------------------------------------------------------
    // Back handling / keys
    // ------------------------------------------------------------------

    private void handleBack() {
        // Back always closes the topmost layer first.
        if (internalPageOpen) {
            closeInternalPage();
            return;
        }
        if (surfaceFullOpen) {
            closeSurfaceFullPage();
            return;
        }
        if (root != null && root.getProgress() > 0.01f) {
            root.closeOverlay();
            return;
        }
        if (toolsOpen) {
            closeTools();
            return;
        }
        if (openTask != null) {
            closeTask();
            return;
        }
        if (detailSheet != null && detailSheet.isShowing()) {
            detailSheet.hide();
            return;
        }
        if (homeDrawer != null && homeDrawer.isOpenOrDragging()) {
            homeDrawer.close();
            return;
        }
        if (searchMode) closeSearchMode();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBack();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            armIdleReturn();
        }
        if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_HOME) {
            boolean atHome = homeLayer != null
                    && homeLayer.getVisibility() == View.VISIBLE
                    && !toolsOpen && !surfaceFullOpen && openTask == null
                    && !internalPageOpen
                    && (detailSheet == null || !detailSheet.isShowing())
                    && (homeDrawer == null || !homeDrawer.isOpenOrDragging())
                    && (root == null || root.getProgress() <= 0.01f);
            if (atHome) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void hideKeyboard(View view) {
        if (view == null) return;
        InputMethodManager manager =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    private void hideImeImmediately() {
        if (searchInput != null) hideKeyboard(searchInput);
        View decor = getWindow() == null ? null : getWindow().getDecorView();
        if (decor == null) return;
        InputMethodManager manager =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) manager.hideSoftInputFromWindow(decor.getWindowToken(), 0);
    }

    private void showKeyboard(View view) {
        if (view == null) return;
        InputMethodManager manager =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) manager.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        AgentRuntime.get(this).removeListener(runtimeListener);
        MiniAppStore.removeListener(miniAppsListener);
        mainHandler.removeCallbacks(persistThreadsDebounced);
        mainHandler.removeCallbacks(agendaRefreshRunnable);
        MainActivity current = currentActivity == null ? null : currentActivity.get();
        if (current == this) currentActivity = null;
        mainHandler.removeCallbacks(appReloadRunnable);
        mainHandler.removeCallbacks(clockRunnable);
        mainHandler.removeCallbacks(idleReturnRunnable);
        mainHandler.removeCallbacks(permissionCheckRunnable);
        if (surfaceStore != null) surfaceStore.removeListener(surfaceListener);
        if (proactiveEngine != null) proactiveEngine.detach(this);
        if (notificationCenter != null) notificationCenter.removeListener(notificationCenterListener);
        if (notificationInsights != null) notificationInsights.removeListener(notificationInsightsListener);
        lifecycleRegistry.setCurrentState(Lifecycle.State.DESTROYED);
        AgentNotificationListener.setListener(null);
        for (AgentTask task : tasks) {
            if (task.controller != null) task.controller.destroy();
        }
        tasks.clear();
        openTask = null;
        if (glyphController != null) {
            glyphController.destroy();
            glyphController = null;
        }
        if (receiverRegistered && packageReceiver != null) {
            try {
                unregisterReceiver(packageReceiver);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            } catch (RuntimeException ignored) {
            }
            backCallback = null;
        }
        if (homeDrawer != null) homeDrawer.closeImmediately();
        appLoader.shutdownNow();
        weatherLoader.shutdownNow();
        threadWriter.shutdown();
        agendaWorker.shutdownNow();
        super.onDestroy();
    }

    private static final class AgentTask {
        final String title;
        final View page;
        String taskId = "";
        long createdAt = System.currentTimeMillis();
        long updatedAt = System.currentTimeMillis();
        String excerpt = "";
        String markdown = "";
        JSONArray pendingMessages;
        String pendingSession = "";
        boolean messagesRestored;
        @Nullable
        AgentChatController controller;

        AgentTask(String title, View page) {
            this.title = title;
            this.page = page;
        }

        JSONArray snapshotMessages() {
            if (!messagesRestored && pendingMessages != null) return pendingMessages;
            return controller == null ? new JSONArray() : controller.snapshotMessages();
        }
    }
}
