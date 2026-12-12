package com.cream.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.service.notification.StatusBarNotification;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.method.PasswordTransformationMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.TypefaceSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.FileProvider;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A warm, type-only desktop: a floating magazine composition of
 * OH CAPTAIN MY CAPTAIN, a centred I WISH, notifications, Agent tasks,
 * and two independent rows of oversized app names.
 */
public class MainActivity extends Activity implements LifecycleOwner {
    private static final String TAG = "CreamLauncher";
    private static final String PREFS_NAME = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String PREF_APP_OPEN_COUNTS = "app_open_counts";
    private static final String PREF_APP_LAST_USED = "app_last_used";
    private static final String PREF_APP_USAGE_EVENTS = "app_usage_events";
    private static final String PREF_APP_FAVORITES = "app_favorites";
    private static final String PREF_WEATHER_TEMP = "weather_temp";
    private static final String PREF_WEATHER_LOCATION = "weather_location";
    private static final String PREF_WEATHER_CONDITION = "weather_condition";
    private static final String PREF_WEATHER_CODE = "weather_code";
    private static final String PREF_WEATHER_TIME = "weather_time";
    private static final String PREF_WEATHER_HOURS = "weather_hours";
    private static final String PREF_WEATHER_SOURCE = "weather_source";
    private static final String WEATHER_SOURCE_DEVICE = "device";
    private static final String PREF_LOCATION_ASKED = "location_asked";
    private static final String PREF_NOTIFICATION_ASKED = "notification_asked";
    private static final long WEATHER_REFRESH_MS = 30L * 60L * 1000L;
    private static final String KEY_WALLPAPER_VERSION = "wallpaper_version";
    private static final int WALLPAPER_VERSION = 11;
    private static final String KEY_LOCK_WALLPAPER_VERSION = "lock_wallpaper_version";
    private static final int LOCK_WALLPAPER_VERSION = 4;
    private static final int EXIT_UP = 0;
    private static final int EXIT_DOWN = 1;
    private static final int EXIT_LEFT = 2;
    private static final int EXIT_RIGHT = 3;
    private static final int USAGE_EVENT_LIMIT = 900;
    private static final long USAGE_RETENTION_MS = 14L * 24L * 60L * 60L * 1000L;
    private static final int REQUEST_CAMERA_PERMISSION = 6101;
    private static final int REQUEST_LOCATION_PERMISSION = 6102;
    private static final int REQUEST_NOTIFICATION_PERMISSION = 6103;
    private static final int REQUEST_AUDIO_PERMISSION = 6104;
    private static final int REQUEST_CAPTURE_PHOTO = 6102;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService appLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService weatherLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService threadWriter = Executors.newSingleThreadExecutor();
    private final AtomicInteger persistGeneration = new AtomicInteger();
    @Nullable
    private AgentThreadStore threadStore;
    private static java.lang.ref.WeakReference<MainActivity> currentActivity;
    private boolean threadsRestored;
    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> currentResults = new ArrayList<>();
    private final List<String> favoriteApps = new ArrayList<>();
    @Nullable
    private MiniAppStore miniAppStore;
    @Nullable
    private AgentSurfaceStore surfaceStore;
    @Nullable
    private FrameLayout surfaceFullHost;
    @Nullable
    private AgentSurface fullSurface;
    private boolean surfaceFullOpen;
    private final AgentSurfaceStore.Listener surfaceListener =
            () -> onSurfaceStoreChanged();
    private final Map<String, Integer> appOpenCounts = new HashMap<>();
    private final Map<String, Long> appLastUsed = new HashMap<>();
    private final List<UsageEvent> usageEvents = new ArrayList<>();
    private final Collator collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE);

    private SearchOverlayLayout root;
    private View scrim;
    private LinearLayout searchLayer;
    private EditText searchInput;
    private LinearLayout resultsCard;
    private RecyclerView resultsList;
    private TextView noResults;
    private AlphabetRailView alphabetRail;
    private boolean searchMode;
    private boolean appIndexLeftHanded;
    private boolean seekOpening;
    private boolean seekGestureActive;
    private boolean seekScrubbing;
    private float pendingSeekRawY;
    private FrameLayout miniAppHost;
    private boolean miniAppOpen;
    @Nullable
    private Runnable miniAppBack;
    private FrameLayout homeLayer;
    private View homeContent;
    private View homePosterTitle;
    private LinearLayout homeTaskList;
    private String homeSurfaceId;
    private String lastReplySurfaceId;
    private int lastNotificationCount = -1;
    private View composeLayer;
    private LinearLayout composePanel;
    private VerticalMastheadView composePerceive;
    private TextView composeHero;
    private EditText composeInput;
    private FrameLayout transitionLayer;
    private float wishReturnX;
    private float wishReturnY;
    private float wishReturnScale = 1f;
    private Typeface wishReturnTypeface;
    private float wishReturnLetterSpacing;
    private boolean wishReturnStored;
    private boolean wishRowInHeader;
    private float wishRowOpenScale = 1f;
    private ViewGroup wishRowParent;
    private int wishRowIndex;
    private ViewGroup.LayoutParams wishRowParams;
    private View wishRowPlaceholder;
    private boolean wishClosing;
    private View perceiveLayer;
    private VerticalMastheadView perceiveMasthead;
    private LinearLayout perceiveCameraColumn;
    private FrameLayout perceiveCameraFrame;
    private PreviewView perceivePreview;
    private ImageView perceiveThumb;
    private TextView perceiveCaptureHint;
    private View perceiveFlash;
    private View perceiveInputBar;
    private EditText perceiveInput;
    private TextView perceiveSend;
    private TextView composeTypeWatermark;
    private TextView composeSend;
    private ImageView composeMic;
    private View composeVoice;
    private LoadingDotsView composeMicDots;
    private View homeVoice;
    private ImageView homeVoiceIcon;
    private LoadingDotsView homeVoiceDots;
    private SurfaceDotsView homePagerDots;
    private TextView homePagerCount;
    private View homeWorkGroup;
    private TextView homeWorkDot;
    private TextView homeWorkText;
    private android.animation.ValueAnimator workPulse;
    private SurfaceDeckView homeDeck;
    private String activePreferenceId;
    private boolean preferenceJustStarted;
    private View homeReferenceAction;
    private TextView homeReferenceLabel;
    private View homeOpenAction;
    private View homeArchiveAction;
    private View homeSurfaceActions;
    private ImageView homeReferenceIcon;
    private ImageView composeReferenceIcon;
    private AgentSurface currentHomeSurface;
    private AgentTask referencedTask;
    private String referenceContext = "";
    private String referencedSurfaceId = "";
    private final Map<String, NotificationCenter.Item> notificationSurfaces = new HashMap<>();
    private VoiceInput voiceInput;
    private VoiceInput homeVoiceInput;
    private TextView perceiveTypeWatermark;
    private HorizontalScrollView perceivePhotoScroll;
    private LinearLayout perceivePhotoStrip;
    @Nullable
    private ProcessCameraProvider cameraProvider;
    @Nullable
    private ImageCapture imageCapture;
    @Nullable
    private byte[] perceiveImage;
    private boolean perceiveCapturing;
    private float perceiveReturnX;
    private float perceiveReturnY;
    private float perceiveReturnScale = 1f;
    private Typeface perceiveReturnTypeface;
    private float perceiveReturnLetterSpacing;
    private boolean perceiveReturnStored;
    private boolean perceiveRowInMasthead;
    private float perceiveRowOpenScale = 1f;
    private ViewGroup perceiveRowParent;
    private int perceiveRowIndex;
    private ViewGroup.LayoutParams perceiveRowParams;
    private View perceiveRowPlaceholder;
    private boolean perceiveClosing;
    @Nullable
    private View pendingPerceiveSource;
    private final LifecycleRegistry lifecycleRegistry = new LifecycleRegistry(this);
    private WeatherBlocksView weatherBlocks;
    private View weatherRow;
    private VerticalWeatherView weatherVertical;
    private TextView weatherLocation;
    private TextView weatherCondition;
    private TextView weatherTemp;
    private View homePosterBody;
    private View weatherScrub;
    private View weatherScrubMarker;
    private TextView weatherScrubTime;
    private TextView weatherScrubTemp;
    private TextView weatherScrubCondition;
    private final List<WeatherClient.Hour> weatherHours = new ArrayList<>();
    private final SimpleDateFormat weatherTimeFormat =
            new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat nowTimeFormat =
            new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final Runnable hideWeatherScrubRunnable = this::hideWeatherScrub;
    private RecyclerView homeWishRow;
    private RecyclerView homePerceiveRow;
    private View homeAppRows;
    private View homeHistoryAction;
    private View homeRecordsAction;
    private View homeIntentWant;
    private LinearLayout homeCards;
    private ScrollView homeCardsScroll;
    private TextView nowDateView;
    private TextView nowTimeView;
    private final Runnable clockRunnable = new Runnable() {
        @Override
        public void run() {
            updateNowClock();
            mainHandler.postDelayed(this, 30_000L);
        }
    };
    private View posterNotifications;
    private RecyclerView notificationList;
    private TextView notificationCount;
    private NotificationAdapter notificationAdapter;
    private NotificationCenter notificationCenter;
    private NotificationInsights notificationInsights;
    private String pendingComposeText;
    private FrameLayout agentPageHost;
    private LinearLayout toolsLayer;
    private LinearLayout toolsList;
    private TextView toolsCount;
    private ImageButton toolsBackButton;
    private AppIndexAdapter appIndexAdapter;

    private final List<AgentTask> tasks = new ArrayList<>();
    @Nullable
    private AgentTask openTask;
    @Nullable
    private AgentHost agentHost;
    private boolean toolsOpen;
    private boolean composing;
    private boolean perceiving;
    private boolean weatherLoading;
    @Nullable
    private OnBackInvokedCallback taskBackCallback;

    private int loadGeneration;
    private boolean receiverRegistered;
    @Nullable
    private BroadcastReceiver packageReceiver;
    private BroadcastReceiver userPresentReceiver;
    private boolean pendingHomeEntrance;

    @Nullable
    private GlyphController glyphController;
    private boolean glyphSupported;
    @Nullable
    private File pendingCaptureFile;

    private boolean wishDragging;
    private boolean wishDragReady;
    private float wishDragDy;
    private float wishDragProgress;
    private float wishDragHomeX;
    private float wishDragHomeY;
    private float wishDragTargetX;
    private float wishDragTargetY;
    private float wishDragTargetScale = 1f;
    private Boolean wishDragEndOpen;
    private ValueAnimator wishDragAnimator;
    private View wishDragView;
    private View wishDragGhost;
    private android.graphics.Bitmap wishDragBitmap;
    private boolean perceiveDragging;
    private boolean perceiveFromCompose;
    private boolean perceiveDragReady;
    private float perceiveDragDy;
    private float perceiveDragProgress;
    private float perceiveDragHomeX;
    private float perceiveDragHomeY;
    private float perceiveDragTargetX;
    private float perceiveDragTargetY;
    private float perceiveDragTargetScale = 1f;
    private float perceiveDragTargetWidth = 1f;
    private int perceiveReturnScrollShift;
    private Boolean perceiveDragEndOpen;
    private ValueAnimator perceiveDragAnimator;
    private View perceiveDragView;
    private View perceiveDragGhost;
    private android.graphics.Bitmap perceiveDragBitmap;

    private final Runnable appReloadRunnable = this::loadApps;
    private final Runnable homeEntranceRunnable = this::playHomeEntrance;
    private final Runnable wishTickerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!composing || !wishRowInHeader || homeWishRow == null) return;
            homeWishRow.scrollBy(2, 0);
            mainHandler.postDelayed(this, 16L);
        }
    };
    private final Runnable perceiveTickerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!perceiving || !perceiveRowInMasthead || homePerceiveRow == null) return;
            homePerceiveRow.scrollBy(2, 0);
            mainHandler.postDelayed(this, 16L);
        }
    };
    private final Runnable notificationRefreshRunnable = this::refreshNotifications;
    private final AgentNotificationListener.Listener notificationListener =
            new AgentNotificationListener.Listener() {
                @Override
                public void onNotification(StatusBarNotification notification) {
                    scheduleNotificationRefresh();
                }

                @Override
                public void onNotificationRemoved(StatusBarNotification notification, int reason) {
                    scheduleNotificationRefresh();
                }

                @Override
                public void onNotificationsChanged() {
                    scheduleNotificationRefresh();
                }
            };
    private final NotificationCenter.Listener notificationCenterListener = () -> {
        if (isFinishing() || isDestroyed()) return;
        refreshHomeFeed();
    };
    private final NotificationInsights.Listener notificationInsightsListener = () -> {
        if (isFinishing() || isDestroyed()) return;
        refreshHomeCards();
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentActivity = new java.lang.ref.WeakReference<>(this);
        lifecycleRegistry.setCurrentState(Lifecycle.State.CREATED);
        setContentView(R.layout.activity_main);
        bindViews();
        miniAppStore = new MiniAppStore(this);
        surfaceStore = AgentSurfaceStore.getInstance(this);
        surfaceStore.addListener(surfaceListener);
        loadFavorites();
        configureWindow();
        applyInsets();
        setupSearch();
        setupGlyph();
        setupPoster();
        setupPerceive();
        setupNotifications();
        setupAgent();
        threadStore = new AgentThreadStore(this);
        setupTools();
        setupOverlay();
        registerPackageReceiver();
        registerUserPresentReceiver();
        loadUsageStats();
        loadApps();
        mainHandler.post(clockRunnable);
        purgeIpWeatherIfNeeded();
        loadCachedWeather();
        refreshWeatherIfStale();
        syncSystemWallpaperOnce();
        syncLockWallpaperOnce();
        showSystemBars();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        requestNotificationPermissionOnce();
        handleScreenshotIntent(getIntent());
    }

    @Override
    public Lifecycle getLifecycle() {
        return lifecycleRegistry;
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        scrim = findViewById(R.id.scrim);
        searchLayer = findViewById(R.id.search_layer);
        resultsCard = findViewById(R.id.results_card);
        resultsList = findViewById(R.id.results_list);
        noResults = findViewById(R.id.no_results);
        alphabetRail = findViewById(R.id.alphabet_rail);
        miniAppHost = findViewById(R.id.mini_app_host);
        homeLayer = findViewById(R.id.home_layer);
        homeContent = findViewById(R.id.home_content);
        homePosterTitle = findViewById(R.id.poster_title);
        homeTaskList = findViewById(R.id.home_task_list);
        composeLayer = findViewById(R.id.compose_layer);
        composePanel = findViewById(R.id.compose_panel);
        composePerceive = findViewById(R.id.compose_perceive);
        composePerceive.setMuted(true);
        composeHero = findViewById(R.id.compose_hero);
        composeInput = findViewById(R.id.compose_input);
        perceiveLayer = findViewById(R.id.perceive_layer);
        perceiveMasthead = findViewById(R.id.perceive_masthead);
        perceiveCameraColumn = findViewById(R.id.perceive_camera_column);
        perceiveCameraFrame = findViewById(R.id.perceive_camera_frame);
        perceivePreview = findViewById(R.id.perceive_preview);
        perceiveThumb = findViewById(R.id.perceive_thumb);
        perceiveCaptureHint = findViewById(R.id.perceive_capture_hint);
        perceiveFlash = findViewById(R.id.perceive_flash);
        perceiveInputBar = findViewById(R.id.perceive_input_bar);
        perceiveInput = findViewById(R.id.perceive_input);
        perceiveSend = findViewById(R.id.perceive_send);
        composeTypeWatermark = findViewById(R.id.compose_type_watermark);
        composeSend = findViewById(R.id.compose_send);
        composeMic = findViewById(R.id.compose_mic);
        composeVoice = findViewById(R.id.compose_voice);
        composeMicDots = findViewById(R.id.compose_mic_dots);
        homeVoice = findViewById(R.id.home_voice);
        homeVoiceIcon = findViewById(R.id.home_voice_icon);
        homeVoiceDots = findViewById(R.id.home_voice_dots);
        homePagerDots = findViewById(R.id.home_pager_dots);
        homePagerCount = findViewById(R.id.home_pager_count);
        homeWorkGroup = findViewById(R.id.home_work_group);
        homeWorkDot = findViewById(R.id.home_work_dot);
        homeWorkText = findViewById(R.id.home_work_text);
        activePreferenceId = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString("pref_active", null);
        homeReferenceAction = findViewById(R.id.home_reference_action);
        homeReferenceLabel = findViewById(R.id.home_reference_label);
        homeOpenAction = findViewById(R.id.home_open_action);
        homeArchiveAction = findViewById(R.id.home_archive_action);
        homeSurfaceActions = findViewById(R.id.home_surface_actions);
        homeReferenceIcon = findViewById(R.id.home_reference_icon);
        composeReferenceIcon = findViewById(R.id.compose_reference_icon);
        voiceInput = new VoiceInput(this, new VoiceInput.Listener() {
            @Override
            public void onState(int state) {
                updateComposeMic(state);
            }

            @Override
            public void onTranscript(String text) {
                insertVoiceText(text);
            }

            @Override
            public void onError(String message) {
                if (message != null && !message.isEmpty()) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
        homeVoiceInput = new VoiceInput(this, new VoiceInput.Listener() {
            @Override
            public void onState(int state) {
                updateHomeVoice(state);
            }

            @Override
            public void onTranscript(String text) {
                if (isFinishing() || isDestroyed()) return;
                if (text == null || text.isEmpty()) return;
                if (!sendToReferencedTask(text, null)) createTask(text);
            }

            @Override
            public void onError(String message) {
                if (message != null && !message.isEmpty()) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            }
        });
        perceiveTypeWatermark = findViewById(R.id.perceive_type_watermark);
        perceivePhotoScroll = findViewById(R.id.perceive_photo_scroll);
        perceivePhotoStrip = findViewById(R.id.perceive_photo_strip);
        transitionLayer = findViewById(R.id.transition_layer);
        weatherRow = findViewById(R.id.weather_header);
        weatherLocation = findViewById(R.id.weather_location);
        weatherCondition = findViewById(R.id.weather_condition);
        weatherTemp = findViewById(R.id.weather_temp);
        homePosterBody = findViewById(R.id.home_poster_body);
        homeWishRow = new RecyclerView(this);
        homeWishRow.setLayoutManager(new LinearLayoutManager(this));
        homePerceiveRow = new RecyclerView(this);
        homePerceiveRow.setLayoutManager(new LinearLayoutManager(this));
        homeAppRows = findViewById(R.id.home_bottom_bar);
        homeHistoryAction = findViewById(R.id.home_history_action);
        homeRecordsAction = findViewById(R.id.home_records_action);
        homeIntentWant = findViewById(R.id.home_intent_want);
        nowDateView = findViewById(R.id.home_now_date);
        nowTimeView = findViewById(R.id.home_now_time);
        posterNotifications = findViewById(R.id.poster_notifications);
        notificationList = findViewById(R.id.notification_list);
        notificationCount = findViewById(R.id.notification_count);
        notificationList.setClickable(true);
        notificationList.setFocusable(true);
        agentPageHost = findViewById(R.id.agent_page_host);
        toolsLayer = findViewById(R.id.tools_layer);
        toolsList = findViewById(R.id.tools_list);
        toolsCount = findViewById(R.id.tools_count);
        toolsBackButton = findViewById(R.id.tools_back);
        surfaceFullHost = findViewById(R.id.surface_full_host);
        if (surfaceFullHost != null) surfaceFullHost.setVisibility(View.GONE);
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attributes);
        }

        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setAppearanceLightStatusBars(true);
        controller.setAppearanceLightNavigationBars(true);
        controller.show(WindowInsetsCompat.Type.statusBars());
    }

    private void showSystemBars() {
        if (root == null) return;
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.show(WindowInsetsCompat.Type.statusBars());
        controller.setAppearanceLightStatusBars(true);
        controller.setAppearanceLightNavigationBars(true);
    }

    private void applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout());
            Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());

            int safeTop = Math.max(Math.max(cutout.top, bars.top), dp(26));
            int navBottom = Math.max(bars.bottom + dp(14), dp(30));
            // The app index is a full-height sheet; the search box gets the
            // status-bar inset as internal padding.
            setTopMargin(searchLayer, 0);
            if (searchLayer != null) {
                searchLayer.setPadding(0, safeTop + dp(4), 0, 0);
            }
            setTopMargin(homeContent, safeTop);
            setTopMargin(agentPageHost, safeTop + dp(10));
            setTopMargin(toolsLayer, safeTop + dp(10));
            setTopMargin(composeLayer, safeTop + dp(4));
            setTopMargin(perceiveLayer, safeTop);
            setTopMargin(miniAppHost, safeTop);
            setTopMargin(surfaceFullHost, safeTop);
            int agentBottom = ime.bottom > 0 ? ime.bottom + dp(12) : navBottom;
            // The keyboard floats over the index; the sheet itself is full height.
            setBottomMargin(searchLayer, 0);
            if (alphabetRail != null) {
                alphabetRail.setPadding(0, 0, 0,
                        (ime.bottom > 0 ? ime.bottom : navBottom) + dp(6));
            }
            setBottomMargin(surfaceFullHost, navBottom + dp(4));
            // The launcher page never resizes for the keyboard; the IME
            // simply floats over it.
            setBottomMargin(homeContent, navBottom + dp(4));
            setBottomMargin(miniAppHost, agentBottom);
            setBottomMargin(agentPageHost, agentBottom);
            setBottomMargin(toolsLayer, navBottom);
            setBottomMargin(composeLayer, navBottom);
            // The keyboard floats over the page, so lift the mic above it
            // instead of resizing the page.
            int micBottom = ime.bottom > 0
                    ? Math.max(0, ime.bottom - navBottom) + dp(20) : dp(20);
            if (composeVoice != null) setBottomMargin(composeVoice, micBottom);
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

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
                if (!currentResults.isEmpty()) {
                    openApp(currentResults.get(0));
                } else {
                    hideKeyboard(searchInput);
                }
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
                // Leave the list exactly where the scrub stopped; only move
                // the rail highlight to the section in the middle.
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
            public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                syncAlphabetRail();
            }
        });
        resultsList.addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        updateAppListBottomPadding());
        resultsList.post(this::updateAppListBottomPadding);
    }

    private void setupOverlay() {
        scrim.setOnClickListener(view -> closeOverlay());
        // The index is opened by a vertical drag from either screen edge.
        root.setPullEnabled(false);

        root.setListener(new SearchOverlayLayout.Listener() {
            @Override
            public void onProgress(float progress) {
                if (homeLayer != null) {
                    homeLayer.setImportantForAccessibility(progress > 0.5f
                            ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                }
                if (toolsOpen && toolsLayer != null) {
                    toolsLayer.setAlpha(1f);
                }
            }

            @Override
            public boolean onSwipeUp(float startX, float startY) {
                // The index is opened from the left or right edge only.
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
                showSystemBars();
                resetSearchMode();
                updateSystemGestureExclusion();
                if (!seekOpening) animateAppListIn();
            }

            @Override
            public void onClosed() {
                unregisterTaskBackCallback();
                scrubTracking = false;
                seekOpening = false;
                seekGestureActive = false;
                seekScrubbing = false;
                appIndexLeftHanded = false;
                if (root != null) root.setBackgroundColor(getColor(R.color.cream));
                resetSearchMode();
                hideAlphabetRailNow();
                currentResults.clear();
                appIndexAdapter.clear();
                alphabetRail.setLetters(new ArrayList<>());
                alphabetRail.setVisibility(View.GONE);
                hideResultsCard();
                resultsList.setAlpha(1f);
                if (toolsLayer != null) toolsLayer.setAlpha(1f);
                showSystemBars();
                updateSystemGestureExclusion();
            }
        });
    }

    /**
     * Opens the index on a vertical drag from an edge and starts scrubbing the
     * alphabet with the same finger. The list never appears without the rail
     * following the drag.
     */
    private boolean startEdgeSeek(boolean leftSide, float rawY) {
        if (root == null || root.getProgress() > 0.01f
                || composing || perceiving || toolsOpen || searchMode
                || surfaceFullOpen || miniAppOpen || openTask != null
                || homeContent == null || homeContent.getVisibility() != View.VISIBLE) {
            return false;
        }
        appIndexLeftHanded = leftSide;
        applyAppIndexHandedness(leftSide);
        seekGestureActive = true;
        seekScrubbing = false;
        pendingSeekRawY = rawY;
        seekOpening = true;
        prepareAppIndex();
        root.openImmediately();
        seekOpening = false;
        if (alphabetRail != null) alphabetRail.setAlpha(1f);
        updateSystemGestureExclusion();
        if (alphabetRail != null) alphabetRail.post(this::beginSeekScrub);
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
        if (alphabetRail == null || alphabetRail.getVisibility() != View.VISIBLE) {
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

    /**
     * Right-handed: list on the left, rail on the right.
     * Left-handed: list on the right, rail on the left.
     */
    private void applyAppIndexHandedness(boolean leftHanded) {
        if (alphabetRail != null) {
            FrameLayout.LayoutParams params =
                    (FrameLayout.LayoutParams) alphabetRail.getLayoutParams();
            params.gravity = leftHanded
                    ? (Gravity.TOP | Gravity.START)
                    : (Gravity.TOP | Gravity.END);
            params.leftMargin = leftHanded ? dp(2) : 0;
            params.rightMargin = leftHanded ? 0 : dp(2);
            alphabetRail.setLayoutParams(params);
            alphabetRail.setLeftHanded(leftHanded);
        }
        if (resultsList != null) {
            int gutter = dp(72);
            resultsList.setPadding(
                    leftHanded ? gutter : 0,
                    resultsList.getPaddingTop(),
                    leftHanded ? 0 : gutter,
                    resultsList.getPaddingBottom());
        }
    }

    /** Shared preparation for every way of opening the index. */
    private void prepareAppIndex() {
        registerTaskBackCallback();
        haltHomeRows();
        hideKeyboard(searchInput);
        if (searchInput != null) searchInput.clearFocus();
        if (appIndexAdapter != null) {
            appIndexAdapter.setSearchMode(false);
            appIndexAdapter.setSearchQuery("");
        }
        searchInput = null;
        updateResults("");
        resultsList.setAlpha(1f);
        resultsList.scrollToPosition(0);
        showResultsCard();
    }

    /**
     * The home owns its left and right edge strips. Excluding them from the
     * system back gesture keeps an edge drag from turning into a system back
     * before the index can take over. Every non-home surface clears this.
     */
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
            if (appIndexLeftHanded) {
                rects.add(new Rect(0, 0, edge, height));
            } else {
                rects.add(new Rect(width - edge, 0, width, height));
            }
            root.setSystemGestureExclusionRects(rects);
            return;
        }
        boolean atHome = homeContent != null
                && homeContent.getVisibility() == View.VISIBLE
                && !composing && !perceiving && !toolsOpen
                && !miniAppOpen && !surfaceFullOpen && openTask == null;
        if (!atHome) {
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
        List<AppEntry> shown = new ArrayList<>();
        if (appIndexAdapter == null) return;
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
            String[] terms = query.split("[\\s,，�?]+");
            for (AppEntry app : allApps) {
                int score = app.score(query);
                // Multi-term queries match any word, not only the whole line.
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
                ? appIndexAdapter.sectionLetters()
                : new ArrayList<>();
        alphabetRail.setLetters(sections);
        boolean empty = shown.isEmpty();
        boolean showRail = !empty && sections.size() > 1 && !searchMode;
        alphabetRail.setVisibility(showRail ? View.VISIBLE : View.GONE);
        if (showRail) {
            showAlphabetRail();
        } else {
            hideAlphabetRailNow();
        }
        resultsList.setVisibility(empty ? View.GONE : View.VISIBLE);
        noResults.setVisibility(empty ? View.VISIBLE : View.GONE);
        showResultsCard();
    }

    private static final int APP_ROW_HEIGHT_DP = 60;
    private static final int APP_HEADER_HEIGHT_DP = 46;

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

    private boolean scrubTracking;
    private int scrubTrackedOffset;

    private void scrubAppList(float position) {
        if (resultsList == null || appIndexAdapter == null) return;
        List<String> letters = appIndexAdapter.sectionLetters();
        if (letters.isEmpty()) return;
        if (!scrubTracking) {
            scrubTracking = true;
            resultsList.stopScroll();
            scrubTrackedOffset = resultsList.computeVerticalScrollOffset();
        }
        float p = Math.max(0f, Math.min(letters.size() - 1, position));
        int index = (int) Math.floor(p);
        int next = Math.min(index + 1, letters.size() - 1);
        float fraction = p - index;
        int from = centerOffsetForSection(letters.get(index));
        int to = centerOffsetForSection(letters.get(next));
        int target = Math.round(from + (to - from) * fraction);
        int range = resultsList.computeVerticalScrollRange()
                - resultsList.computeVerticalScrollExtent();
        if (range > 0) {
            target = Math.max(0, Math.min(range, target));
        }
        // Track the intended offset ourselves. Reading computeVerticalScrollOffset
        // back every frame can be a frame behind, which made the list overshoot
        // and snap back under a fast scrub.
        int delta = target - scrubTrackedOffset;
        scrubTrackedOffset = target;
        if (delta != 0) resultsList.scrollBy(0, delta);
        showAlphabetRail();
    }

    private int centerOffsetForSection(String letter) {
        int content = appIndexAdapter.offsetForLetter(letter,
                appRowHeightPx(), appHeaderHeightPx(), dp(64));
        if (content < 0) return 0;
        int top = resultsList.getPaddingTop();
        // The selected section title appears at one third of the viewport,
        // not in the middle.
        int anchor = Math.round(resultsList.getHeight() / 3f);
        return Math.max(0, content + top - anchor);
    }

    private void updateAppListBottomPadding() {
        if (resultsList == null) return;
        // Keep only a small breathing room under the last app. The old
        // two-thirds reserve left a large blank page at the bottom.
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
                || alphabetRail.getVisibility() != View.VISIBLE) {
            return;
        }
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

    private List<AppEntry> internalAppEntries() {
        List<AppEntry> entries = new ArrayList<>();
        entries.add(internalApp("TODO", "internal.todo", "todo", "t"));
        entries.add(internalApp("CALENDAR", "internal.calendar", "calendar", "c"));
        entries.add(internalApp("DIARY", "internal.diary", "diary", "d"));
        entries.add(internalApp("MONEY", "internal.money", "money", "m"));
        entries.add(internalApp("RAGMEM", "internal.ragmem", "ragmem", "r"));
        entries.add(internalApp("PROACTIVE", "internal.proactive", "proactive", "p"));
        return entries;
    }

    private AppEntry internalApp(String label, String className, String pinyin, String initials) {
        return new AppEntry(new ComponentName(getPackageName(), className),
                label, null, pinyin, initials);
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
            // A broken list just starts empty.
        }
    }

    private void saveFavorites() {
        JSONArray saved = new JSONArray();
        for (String key : favoriteApps) saved.put(key);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit().putString(PREF_APP_FAVORITES, saved.toString()).apply();
    }

    /** Long-press pins an app into the star section at the very top. */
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
        Toast.makeText(this, pinned ? "PINNED TO TOP" : "UNPINNED",
                Toast.LENGTH_SHORT).show();
    }

    private String currentSearchQuery() {
        return searchInput == null ? "" : searchInput.getText().toString();
    }

    private void showResultsCard() {
        resultsCard.setVisibility(View.VISIBLE);
    }

    private void hideResultsCard() {
        resultsCard.setVisibility(View.GONE);
    }

    private void setupGlyph() {
        glyphSupported = GlyphController.isSupported();
        if (!glyphSupported) return;

        glyphController = new GlyphController(this, null);
    }

    private void setupAgent() {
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
        };

        composeInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submitCompose();
                return true;
            }
            return false;
        });
        composeInput.setOnKeyListener((view, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) submitCompose();
                return true;
            }
            return false;
        });
        composeInput.addTextChangedListener(new TextWatcher() {
            private boolean stripping;

            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (stripping || !composing) return;
                if (s.toString().indexOf('\n') < 0) return;
                stripping = true;
                s.replace(0, s.length(), s.toString().replace("\n", ""));
                stripping = false;
                composeInput.post(MainActivity.this::submitCompose);
            }
        });
        bindTypeWatermark(composeInput, composeTypeWatermark);
        if (composeSend != null) {
            PressMotion.attach(composeSend);
            composeSend.setOnClickListener(view -> submitCompose());
        }
        if (composeMic != null) {
            composeMic.setOnTouchListener((view, event) -> {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        if (!composing || perceiving || perceiveClosing || wishClosing
                                || voiceInput == null) {
                            return false;
                        }
                        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                                != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(
                                    new String[]{android.Manifest.permission.RECORD_AUDIO},
                                    REQUEST_AUDIO_PERMISSION);
                            return true;
                        }
                        if (!voiceInput.start()) {
                            Toast.makeText(this, "麦克风不可用", Toast.LENGTH_SHORT).show();
                            return true;
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        if (voiceInput != null) voiceInput.stopAndTranscribe();
                        return true;
                    default:
                        return true;
                }
            });
        }
    }

    private void updateComposeMic(int state) {
        if (composeMic == null) return;
        if (state == VoiceInput.STATE_TRANSCRIBING) {
            composeMic.setVisibility(View.GONE);
            if (composeMicDots != null) {
                composeMicDots.setVisibility(View.VISIBLE);
                composeMicDots.start();
            }
            return;
        }
        if (composeMicDots != null) {
            composeMicDots.stop();
            composeMicDots.setVisibility(View.GONE);
        }
        composeMic.setVisibility(View.VISIBLE);
        float scale = state == VoiceInput.STATE_RECORDING ? 1.12f : 1f;
        composeMic.setAlpha(1f);
        composeMic.setScaleX(scale);
        composeMic.setScaleY(scale);
        composeMic.setImageTintList(
                android.content.res.ColorStateList.valueOf(getColor(R.color.accent)));
    }

    private void updateHomeVoice(int state) {
        if (homeVoiceIcon == null || homeVoiceDots == null) return;
        if (state == VoiceInput.STATE_TRANSCRIBING) {
            homeVoiceIcon.setVisibility(View.GONE);
            homeVoiceDots.setVisibility(View.VISIBLE);
            homeVoiceDots.start();
            return;
        }
        homeVoiceDots.stop();
        homeVoiceDots.setVisibility(View.GONE);
        homeVoiceIcon.setVisibility(View.VISIBLE);
        float scale = state == VoiceInput.STATE_RECORDING ? 1.12f : 1f;
        homeVoiceIcon.setScaleX(scale);
        homeVoiceIcon.setScaleY(scale);
    }

    /** Puts a transcript at the cursor; the agent still runs on its own model. */
    private void insertVoiceText(String text) {
        if (!composing || composeInput == null || text == null) return;
        String spoken = text.replace("\n", " ").trim();
        if (spoken.isEmpty()) return;
        Editable editable = composeInput.getText();
        int start = Math.max(0, composeInput.getSelectionStart());
        int end = Math.max(0, composeInput.getSelectionEnd());
        if (start > end) {
            int swap = start;
            start = end;
            end = swap;
        }
        start = Math.min(start, editable.length());
        end = Math.min(Math.max(end, start), editable.length());
        String insert = spoken;
        if (start > 0 && !Character.isWhitespace(editable.charAt(start - 1))
                && !insert.startsWith(" ")) {
            insert = " " + insert;
        }
        editable.replace(start, end, insert);
        composeInput.setSelection(Math.min(editable.length(), start + insert.length()));
        composeInput.requestFocus();
        composeInput.post(() -> {
            if (composing && !perceiving) showKeyboard(composeInput);
        });
    }

    private void bindTypeWatermark(EditText input, View watermark) {
        if (input == null || watermark == null) return;
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                watermark.setVisibility(s.length() == 0 ? View.VISIBLE : View.GONE);
            }
        });
        watermark.setVisibility(input.getText().length() == 0 ? View.VISIBLE : View.GONE);
    }

    private void setupTools() {
        toolsBackButton.setOnClickListener(view -> closeTools());
        ToolsDirectoryView.populate(this, toolsList, toolsCount);
    }

    private void setupPoster() {
        SpannableStringBuilder hero = new SpannableStringBuilder("I WANT");
        hero.setSpan(new ForegroundColorSpan(getColor(R.color.accent)), 0, 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int heroDot = hero.length();
        hero.append(".");
        hero.setSpan(new ForegroundColorSpan(getColor(R.color.accent)),
                heroDot, hero.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        composeHero.setText(hero);

        if (weatherBlocks != null) {
            weatherBlocks.setListener(new WeatherBlocksView.Listener() {
                @Override
                public void onScrub(int index, int count) {
                    showWeatherScrub(index, count);
                }

                @Override
                public void onRelease(boolean moved) {
                    if (moved) {
                        hideWeatherScrub();
                    } else {
                        mainHandler.removeCallbacks(hideWeatherScrubRunnable);
                        mainHandler.postDelayed(hideWeatherScrubRunnable, 2200L);
                    }
                }
            });
        }
        if (weatherRow != null) {
            weatherRow.addOnLayoutChangeListener(
                    (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                        if (bottom - top != oldBottom - oldTop) {
                            weatherRow.post(this::positionHomeBody);
                        }
                    });
        }

        setupActionRow(homeWishRow, "I WANT", view -> {}, null, false, true);
        setupSwipeUp(homeWishRow, true);
        setupActionRow(homePerceiveRow, "I PERCEIVE", view -> {}, null, false, true);
        setupSwipeUp(homePerceiveRow, false);
        setupHomeAppRows();
        refreshWorkIndicator();

        homeContent.addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    positionHomeBody();
                    updateSystemGestureExclusion();
                });
        homeContent.post(this::positionHomeBody);
    }

    /** Keeps the Markdown body aligned under the weather line, full width. */
    private void positionHomeBody() {
        if (homeContent == null || weatherRow == null) return;
        setEndMargin(posterNotifications, 0);
        setEndMargin(homeTaskList, 0);
    }

    @Nullable
    private static TextView firstTextChild(RecyclerView row) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (child instanceof TextView) return (TextView) child;
        }
        return null;
    }

    private static int firstTextTopOnScreen(@Nullable View root, float minTextSize) {
        if (root == null || root.getVisibility() != View.VISIBLE) {
            return Integer.MAX_VALUE;
        }
        if (root instanceof TextView) {
            TextView text = (TextView) root;
            if (text.getTextSize() < minTextSize || text.getText().length() == 0) {
                return Integer.MAX_VALUE;
            }
            Rect bounds = new Rect();
            text.getPaint().getTextBounds(text.getText().toString(), 0,
                    text.getText().length(), bounds);
            int[] location = new int[2];
            text.getLocationOnScreen(location);
            return location[1] + text.getBaseline() + bounds.top;
        }
        if (!(root instanceof ViewGroup)) return Integer.MAX_VALUE;
        ViewGroup group = (ViewGroup) root;
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < group.getChildCount(); i++) {
            best = Math.min(best, firstTextTopOnScreen(group.getChildAt(i), minTextSize));
        }
        return best;
    }

    private int glyphTopOnScreen(@Nullable TextView view) {
        if (view == null || view.getLayout() == null) return -1;
        String text = view.getText().toString();
        if (text.isEmpty()) return -1;
        Rect bounds = new Rect();
        view.getPaint().getTextBounds(text, 0, text.length(), bounds);
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return location[1] + view.getBaseline() + bounds.top;
    }

    private int glyphBottomOnScreen(@Nullable TextView view) {
        if (view == null || view.getLayout() == null) return -1;
        String text = view.getText().toString();
        if (text.isEmpty()) return -1;
        Rect bounds = new Rect();
        view.getPaint().getTextBounds(text, 0, text.length(), bounds);
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return location[1] + view.getBaseline() + bounds.bottom;
    }

    private static int endMarginOf(View view) {        if (view == null) return -1;
        ViewGroup.LayoutParams params = view.getLayoutParams();
        return params instanceof ViewGroup.MarginLayoutParams
                ? ((ViewGroup.MarginLayoutParams) params).getMarginEnd() : -1;
    }

    private static void setEndMargin(View view, int margin) {
        if (view == null) return;
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
        if (margins.getMarginEnd() == margin) return;
        margins.setMarginEnd(margin);
        view.setLayoutParams(margins);
    }

    private void setupActionRow(RecyclerView row, String label,
                                ActionRowAdapter.Listener listener,
                                @Nullable Runnable longAction, boolean invertAccent,
                                boolean plain) {
        row.setLayoutManager(new LinearLayoutManager(this, RecyclerView.HORIZONTAL, false));
        row.setAdapter(new ActionRowAdapter(label, listener, longAction, invertAccent, plain));
        row.setItemAnimator(null);
        row.setHasFixedSize(true);
    }

    private void setupSwipeUp(RecyclerView row, boolean wishRow) {
        if (row == null) return;
        final float[] down = new float[2];
        final boolean[] tracking = new boolean[1];
        final boolean[] started = new boolean[1];
        final android.view.VelocityTracker[] tracker =
                new android.view.VelocityTracker[1];
        row.addOnItemTouchListener(new RecyclerView.OnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(RecyclerView sourceRow,
                                                 android.view.MotionEvent event) {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        down[0] = event.getX();
                        down[1] = event.getY();
                        tracking[0] = true;
                        started[0] = false;
                        if (tracker[0] == null) {
                            tracker[0] = android.view.VelocityTracker.obtain();
                        } else {
                            tracker[0].clear();
                        }
                        tracker[0].addMovement(event);
                        return false;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (tracker[0] != null) tracker[0].addMovement(event);
                        float dx = event.getX() - down[0];
                        float dy = event.getY() - down[1];
                        if (!started[0] && tracking[0]
                                && dy < -dp(10)
                                && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                            started[0] = true;
                            tracking[0] = false;
                            if (wishRow) {
                                beginWishDrag();
                                dragWish(dy);
                            } else {
                                beginPerceiveDrag();
                                dragPerceive(dy);
                            }
                            return true;
                        }
                        if (started[0]) {
                            if (wishRow) dragWish(dy); else dragPerceive(dy);
                            return true;
                        }
                        return false;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        tracking[0] = false;
                        if (started[0]) {
                            started[0] = false;
                            finishRowDrag(wishRow, event, tracker[0]);
                            recycleTracker(tracker);
                            return true;
                        }
                        recycleTracker(tracker);
                        return false;
                    default:
                        return false;
                }
            }

            @Override
            public void onTouchEvent(RecyclerView sourceRow,
                                     android.view.MotionEvent event) {
                if (!started[0]) return;
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (tracker[0] != null) tracker[0].addMovement(event);
                        float dy = event.getY() - down[1];
                        if (wishRow) dragWish(dy); else dragPerceive(dy);
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        started[0] = false;
                        finishRowDrag(wishRow, event, tracker[0]);
                        recycleTracker(tracker);
                        break;
                    default:
                        break;
                }
            }

            @Override
            public void onRequestDisallowInterceptTouchEvent(boolean disallow) {
            }
        });
    }

    private void finishRowDrag(boolean wishRow, android.view.MotionEvent event,
                               @Nullable android.view.VelocityTracker tracker) {
        float velocityY = 0f;
        if (tracker != null && event.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
            tracker.computeCurrentVelocity(1000, 12000f);
            velocityY = tracker.getYVelocity();
        }
        boolean flingUp = velocityY < -650f;
        if (wishRow) endWishDrag(flingUp); else endPerceiveDrag(flingUp);
    }

    private static void recycleTracker(
            android.view.VelocityTracker[] holder) {
        if (holder[0] != null) {
            holder[0].recycle();
            holder[0] = null;
        }
    }

    private void randomizeTickerOffsets() {
        randomizeActionRow(homeWishRow);
        randomizeActionRow(homePerceiveRow);
    }

    private void randomizeActionRow(@Nullable RecyclerView row) {
        if (row == null) return;
        if (row.getAdapter() instanceof ActionRowAdapter
                && ((ActionRowAdapter) row.getAdapter()).isPlain()) {
            return;
        }
        row.post(() -> {
            if (!(row.getLayoutManager() instanceof LinearLayoutManager)) return;
            int width = row.getWidth();
            int cut = width > 0
                    ? Math.round(width * (0.03f + (float) Math.random() * 0.35f))
                    : randomRowCutPx();
            ((LinearLayoutManager) row.getLayoutManager()).scrollToPositionWithOffset(
                    ActionRowAdapter.LOOP_ITEM_COUNT / 2, -cut);
        });
    }

    /** The three bottom rows each start on a different, random horizontal phase. */
    private int randomRowCutPx() {
        return dp(8 + (int) (Math.random() * 26));
    }

    private void setupPerceive() {
        if (perceiveLayer == null) return;
        if (composePerceive != null) {
            PressMotion.attach(composePerceive);
            composePerceive.setOnClickListener(view -> beginPerceiveFromCompose());
        }
        PressMotion.attach(perceiveCameraFrame);
        PressMotion.attach(perceiveSend);
        perceiveCameraFrame.setOnClickListener(view -> capturePerceivePhoto());
        perceivePreview.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            private boolean dragging;

            @Override
            public boolean onTouch(View view, android.view.MotionEvent event) {
                if (!perceiving || perceiveClosing) return false;
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downY = event.getRawY();
                        dragging = false;
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        float dy = event.getRawY() - downY;
                        if (dy < -dp(8)) dragging = true;
                        if (dragging) {
                            perceiveLayer.animate().cancel();
                            float offset = Math.min(0f, dy);
                            perceiveLayer.setTranslationY(offset);
                            float height = Math.max(1f, perceiveLayer.getHeight());
                            perceiveLayer.setAlpha(Math.max(0.12f, 1f + offset / height));
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        float travel = event.getRawY() - downY;
                        if (dragging && travel < -dp(90)) {
                            perceiveLayer.animate().cancel();
                            perceiveLayer.animate()
                                    .translationY(-Math.max(1, perceiveLayer.getHeight()))
                                    .alpha(0f)
                                    .setDuration(200L)
                                    .withEndAction(() -> {
                                        perceiveLayer.setTranslationY(0f);
                                        perceiveLayer.setAlpha(1f);
                                        closePerceive();
                                    })
                                    .start();
                        } else {
                            perceiveLayer.animate().cancel();
                            perceiveLayer.animate()
                                    .translationY(0f)
                                    .alpha(1f)
                                    .setDuration(150L)
                                    .start();
                            if (!dragging) capturePerceivePhoto();
                        }
                        dragging = false;
                        return true;
                    default:
                        return true;
                }
            }
        });
        perceiveSend.setOnClickListener(view -> submitPerceive());
        perceiveInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submitPerceive();
                return true;
            }
            return false;
        });
        perceiveInput.setOnKeyListener((view, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) submitPerceive();
                return true;
            }
            return false;
        });
        bindTypeWatermark(perceiveInput, perceiveTypeWatermark);
        perceivePhotoScroll.addOnLayoutChangeListener(
                (view, left, top, right, bottom,
                 oldLeft, oldTop, oldRight, oldBottom) -> {
                    if (right - left != oldRight - oldLeft
                            || bottom - top != oldBottom - oldTop) {
                        positionPerceivePhotos();
                    }
                });
        perceiveLayer.addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        positionPerceiveCamera());
        positionPerceiveCamera();
    }

    private void positionPerceiveCamera() {
        if (perceiveLayer == null || perceiveCameraFrame == null
                || perceiveCameraColumn == null) {
            return;
        }
        int width = perceiveLayer.getWidth();
        int height = perceiveLayer.getHeight();
        if (width <= 0 || height <= 0) return;

        int columnWidth = Math.max(dp(190), width - dp(98));
        int frameHeight = Math.min(Math.round(columnWidth * 1.18f), height - dp(180));
        ViewGroup.LayoutParams columnParams = perceiveCameraColumn.getLayoutParams();
        if (columnParams.width != columnWidth) {
            columnParams.width = columnWidth;
            perceiveCameraColumn.setLayoutParams(columnParams);
        }
        ViewGroup.LayoutParams frameParams = perceiveCameraFrame.getLayoutParams();
        if (frameParams.height != frameHeight) {
            frameParams.height = frameHeight;
            perceiveCameraFrame.setLayoutParams(frameParams);
        }
        if (perceivePhotoScroll != null) {
            ViewGroup.LayoutParams photoParams = perceivePhotoScroll.getLayoutParams();
            if (photoParams.width != columnWidth) {
                photoParams.width = columnWidth;
                perceivePhotoScroll.setLayoutParams(photoParams);
            }
            perceiveCameraFrame.post(this::positionPerceivePhotos);
        }
    }

    /** Pins the floating print strip to the lens bottom without any layout space. */
    private void positionPerceivePhotos() {
        if (perceivePhotoScroll == null || perceiveCameraFrame == null
                || perceiveLayer == null) {
            return;
        }
        if (perceivePhotoScroll.getVisibility() != View.VISIBLE) return;
        int stripHeight = perceivePhotoScroll.getHeight();
        if (stripHeight <= 0 || perceiveCameraFrame.getWidth() <= 0) return;
        int[] frameLocation = new int[2];
        int[] layerLocation = new int[2];
        perceiveCameraFrame.getLocationOnScreen(frameLocation);
        perceiveLayer.getLocationOnScreen(layerLocation);
        float left = frameLocation[0] - layerLocation[0];
        float lensBottom = frameLocation[1] - layerLocation[1]
                + perceiveCameraFrame.getHeight();
        perceivePhotoScroll.setX(left);
        perceivePhotoScroll.setY(lensBottom + dp(12) - stripHeight);
    }

    private void beginPerceiveFromCompose() {
        if (!composing || perceiving || perceiveClosing || wishClosing
                || root == null || root.getProgress() > 0.01f) {
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            pendingPerceiveSource = composePerceive;
            perceiveFromCompose = true;
            requestPermissions(new String[]{android.Manifest.permission.CAMERA},
                    REQUEST_CAMERA_PERMISSION);
            return;
        }
        perceiveFromCompose = true;
        hideKeyboard(composeInput);
        composeInput.clearFocus();
        openPerceivePage(composePerceive);
    }

    private void beginPerceiveFlow(View source) {
        perceiveFromCompose = false;
        if (composing || perceiving || perceiveClosing || toolsOpen || openTask != null
                || root == null || root.getProgress() > 0.01f) {
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            pendingPerceiveSource = source;
            requestPermissions(new String[]{android.Manifest.permission.CAMERA},
                    REQUEST_CAMERA_PERMISSION);
            return;
        }
        openPerceivePage(source);
    }

    private void openPerceivePage(View source) {
        perceiving = true;
        updateSystemGestureExclusion();
        registerTaskBackCallback();
        haltHomeRows();
        resetPerceiveField();
        if (perceiveMasthead != null) perceiveMasthead.setVisibility(View.VISIBLE);
        if (perceiveFromCompose) {
            composeLayer.animate().cancel();
            composeLayer.setVisibility(View.VISIBLE);
            composeLayer.setAlpha(1f);
            composeLayer.animate().alpha(0f).setDuration(180L)
                    .withEndAction(() -> {
                        if (perceiving) composeLayer.setVisibility(View.GONE);
                    })
                    .start();
        } else {
            homeContent.animate().cancel();
            homeContent.setVisibility(View.VISIBLE);
            homeContent.setAlpha(1f);
            homeContent.animate().alpha(0f).setDuration(180L).start();
        }
        setAlpha(homePosterTitle, 0f);
        resetHomeExitTransforms();
        perceiveLayer.animate().cancel();
        perceiveLayer.setVisibility(View.VISIBLE);
        perceiveLayer.setAlpha(0f);
        perceiveLayer.setTranslationY(0f);
        perceiveLayer.animate().alpha(1f).setDuration(220L).start();
        perceiveLayer.post(() -> {
            if (!perceiving) return;
            positionPerceiveCamera();
            preparePerceiveContentEntrance();
            if (perceiveCameraFrame != null) {
                perceiveCameraFrame.animate().cancel();
                perceiveCameraFrame.setAlpha(1f);
                perceiveCameraFrame.setTranslationX(0f);
                perceiveCameraFrame.setScaleX(1f);
                perceiveCameraFrame.setScaleY(1f);
            }
            if (perceiveCaptureHint != null) {
                perceiveCaptureHint.animate().cancel();
                perceiveCaptureHint.setAlpha(1f);
                perceiveCaptureHint.setTranslationY(0f);
            }
            if (perceiveInputBar != null) {
                perceiveInputBar.animate().cancel();
                perceiveInputBar.setAlpha(1f);
                perceiveInputBar.setTranslationY(0f);
            }
            if (perceiveSend != null) {
                perceiveSend.animate().cancel();
                perceiveSend.setAlpha(1f);
                perceiveSend.setTranslationX(0f);
            }
            startPerceiveCamera();
            perceiveInput.requestFocus();
            showKeyboard(perceiveInput);
        });
    }

    private void startPerceiveTransition(View source) {
        if (!perceiving) return;
        positionPerceiveCamera();

        if (homePerceiveRow == null || transitionLayer == null || perceiveMasthead == null) {
            startHomeExit();
            finishPerceiveReveal();
            return;
        }

        int[] layerLocation = new int[2];
        int[] mastheadLocation = new int[2];
        int[] rowLocation = new int[2];
        int[] pageLocation = new int[2];
        transitionLayer.getLocationOnScreen(layerLocation);
        perceiveMasthead.getLocationOnScreen(mastheadLocation);
        homePerceiveRow.getLocationOnScreen(rowLocation);
        perceiveLayer.getLocationOnScreen(pageLocation);
        int rowWidth = homePerceiveRow.getWidth();
        int rowHeight = homePerceiveRow.getHeight();
        int layerHeight = perceiveLayer.getHeight();
        if (rowWidth <= 0 || rowHeight <= 0 || layerHeight <= 0) {
            startHomeExit();
            finishPerceiveReveal();
            return;
        }

        float scale = perceiveMasthead.getMastheadTextSize()
                / Math.max(1f, firstTextSize(homePerceiveRow));
        // The rotated ticker must be exactly as long as the page is tall.
        float targetWidth = layerHeight / Math.max(0.1f, scale);
        float homeCenterX = rowLocation[0] - layerLocation[0] + rowWidth / 2f;
        float homeY = rowLocation[1] - layerLocation[1];
        float mastheadCenterX = mastheadLocation[0] - layerLocation[0]
                + perceiveMasthead.getWidth() / 2f;
        float pageCenterY = pageLocation[1] - layerLocation[1] + layerHeight / 2f;
        float targetX = mastheadCenterX - targetWidth / 2f;
        float targetY = pageCenterY - rowHeight / 2f;

        // The real horizontal ticker is the masthead: it rotates up the left
        // rail, lengthens to the full page height and keeps scrolling there.
        liftRow(homePerceiveRow, false);
        ViewGroup.LayoutParams rowParams = homePerceiveRow.getLayoutParams();
        rowParams.width = Math.round(targetWidth);
        rowParams.height = rowHeight;
        homePerceiveRow.setLayoutParams(rowParams);
        homePerceiveRow.setPivotX(targetWidth / 2f);
        homePerceiveRow.setPivotY(rowHeight / 2f);
        homePerceiveRow.setX(homeCenterX - targetWidth / 2f);
        homePerceiveRow.setY(homeY);
        homePerceiveRow.setRotation(0f);
        homePerceiveRow.setScaleX(1f);
        homePerceiveRow.setScaleY(1f);
        perceiveMasthead.setVisibility(View.INVISIBLE);
        perceiveRowOpenScale = scale;
        startHomeExit();
        perceiveLayer.animate().cancel();
        perceiveLayer.animate()
                .alpha(1f)
                .setDuration(480L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        homePerceiveRow.post(() -> {
            if (!perceiving) return;
            homePerceiveRow.animate()
                    .x(targetX)
                    .y(targetY)
                    .rotation(-90f)
                    .scaleX(scale)
                    .scaleY(scale)
                    .setDuration(480L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        });

        homePerceiveRow.postDelayed(this::finishPerceiveReveal, 540L);
    }

    private void preparePerceiveContentEntrance() {
        if (perceiveCameraColumn != null) {
            perceiveCameraColumn.setAlpha(1f);
            perceiveCameraColumn.setTranslationX(0f);
            perceiveCameraColumn.setScaleX(1f);
            perceiveCameraColumn.setScaleY(1f);
        }
        if (perceiveCameraFrame != null) {
            perceiveCameraFrame.animate().cancel();
            perceiveCameraFrame.setAlpha(0f);
            perceiveCameraFrame.setTranslationX(dp(34));
            perceiveCameraFrame.setScaleX(0.97f);
            perceiveCameraFrame.setScaleY(0.97f);
        }
        if (perceiveCaptureHint != null) {
            perceiveCaptureHint.animate().cancel();
            perceiveCaptureHint.setAlpha(0f);
            perceiveCaptureHint.setTranslationY(dp(10));
        }
        if (perceiveInputBar != null) {
            perceiveInputBar.animate().cancel();
            perceiveInputBar.setAlpha(0f);
            perceiveInputBar.setTranslationY(dp(26));
        }
        if (perceiveSend != null) {
            perceiveSend.animate().cancel();
            perceiveSend.setAlpha(0f);
            perceiveSend.setTranslationX(dp(14));
        }
    }

    private void startPerceiveContentEntrance() {
        if (perceiveCameraFrame != null) {
            perceiveCameraFrame.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(380L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
        if (perceiveCaptureHint != null) {
            perceiveCaptureHint.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(150L)
                    .setDuration(260L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
        if (perceiveInputBar != null) {
            perceiveInputBar.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(90L)
                    .setDuration(330L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
        if (perceiveSend != null) {
            perceiveSend.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setStartDelay(230L)
                    .setDuration(240L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    private void finishPerceiveReveal() {
        if (!perceiving) return;
        if (transitionLayer != null) transitionLayer.setVisibility(View.VISIBLE);
        homeContent.setVisibility(View.GONE);
        preparePerceiveContentEntrance();
        perceiveLayer.setAlpha(1f);
        startPerceiveCamera();
        startPerceiveContentEntrance();
        startPerceiveTicker();
        mainHandler.postDelayed(() -> {
            if (!perceiving || perceiveInput == null) return;
            perceiveInput.requestFocus();
            showKeyboard(perceiveInput);
        }, 440L);
    }

    private void startPerceiveCamera() {
        if (!perceiving || perceivePreview == null) return;
        ProcessCameraProvider.getInstance(this).addListener(() -> {
            if (!perceiving) return;
            try {
                ProcessCameraProvider provider = ProcessCameraProvider.getInstance(this).get();
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(perceivePreview.getSurfaceProvider());
                ImageCapture capture = new ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build();
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA,
                        preview, capture);
                cameraProvider = provider;
                imageCapture = capture;
            } catch (Exception error) {
                Log.w(TAG, "Unable to start camera", error);
                Toast.makeText(this, R.string.camera_failed, Toast.LENGTH_SHORT).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void stopPerceiveCamera() {
        if (cameraProvider != null) {
            cameraProvider.unbindAll();
            cameraProvider = null;
        }
        imageCapture = null;
        perceiveCapturing = false;
    }

    private void capturePerceivePhoto() {
        if (!perceiving || imageCapture == null || perceiveCapturing) return;
        perceiveCapturing = true;
        flashPerceive();
        File file;
        try {
            file = File.createTempFile("perceive_", ".jpg", getCacheDir());
        } catch (Exception error) {
            Log.w(TAG, "Unable to create capture file", error);
            perceiveCapturing = false;
            return;
        }
        ImageCapture.OutputFileOptions options =
                new ImageCapture.OutputFileOptions.Builder(file).build();
        imageCapture.takePicture(options, ContextCompat.getMainExecutor(this),
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(ImageCapture.OutputFileResults results) {
                        appLoader.execute(() -> {
                            byte[] jpeg = compressPhoto(file);
                            file.delete();
                            runOnUiThread(() -> {
                                perceiveCapturing = false;
                                if (jpeg != null) stagePerceiveImage(jpeg);
                            });
                        });
                    }

                    @Override
                    public void onError(ImageCaptureException exception) {
                        file.delete();
                        perceiveCapturing = false;
                        Log.w(TAG, "Unable to capture photo", exception);
                        Toast.makeText(MainActivity.this,
                                R.string.camera_failed, Toast.LENGTH_SHORT).show();
                        if (perceiveInput != null) {
                            perceiveInput.requestFocus();
                            showKeyboard(perceiveInput);
                        }
                    }
                });
    }

    private void flashPerceive() {
        if (perceiveFlash == null) return;
        perceiveFlash.animate().cancel();
        perceiveFlash.setVisibility(View.VISIBLE);
        perceiveFlash.setAlpha(0.55f);
        perceiveFlash.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction(() -> perceiveFlash.setVisibility(View.GONE))
                .start();
    }

    private void stagePerceiveImage(byte[] jpeg) {
        perceiveImage = jpeg;
        Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bitmap != null) addPolaroid(bitmap);
    }

    /** One captured frame becomes a slightly rotated print under the lens. */
    private void addPolaroid(Bitmap bitmap) {
        if (perceivePhotoStrip == null || perceivePhotoScroll == null) return;
        FrameLayout card = new FrameLayout(this);
        card.setBackgroundColor(Color.WHITE);
        card.setPadding(dp(4), dp(4), dp(4), dp(14));

        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImageBitmap(bitmap);
        FrameLayout.LayoutParams imageParams =
                new FrameLayout.LayoutParams(dp(70), dp(76));
        imageParams.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(image, imageParams);

        card.setRotation((float) (Math.random() * 10 - 5));
        card.setTranslationY(dp(Math.round((float) (Math.random() * 6 - 3))));
        card.setElevation(dp(4));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                dp(82), ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMarginStart(dp(2));
        params.setMarginEnd(dp(8));
        card.setAlpha(0f);
        card.setScaleX(0.82f);
        card.setScaleY(0.82f);

        perceivePhotoStrip.addView(card, params);
        perceivePhotoScroll.setVisibility(View.VISIBLE);
        card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        perceivePhotoScroll.post(() -> {
            positionPerceivePhotos();
            perceivePhotoScroll.fullScroll(View.FOCUS_RIGHT);
        });
    }

    private void submitPerceive() {
        if (!perceiving) return;
        String text = perceiveInput == null
                ? "" : perceiveInput.getText().toString().trim();
        byte[] image = perceiveImage;
        if (text.isEmpty() && image == null) return;

        String prompt = text.isEmpty() ? "I PERCEIVE." : text;
        if (sendToReferencedTask(prompt, image)) {
            closePerceive();
            mainHandler.post(this::refreshHomeFeed);
            persistThreads();
            return;
        }
        AgentTask task = addTaskShell(taskTitle(prompt));
        tasks.add(task);
        String submitted = withReference(prompt);
        if (image != null) task.controller.submitTextWithImage(submitted, image);
        else task.controller.submitText(submitted);
        if (!submitted.equals(prompt)) clearReference();

        // Return to the launcher; the conversation is available from the red
        // rail or the body when the user chooses to open it.
        closePerceive();
        mainHandler.post(this::refreshHomeFeed);
        persistThreads();
    }

    private void closePerceive() {
        if (!perceiving || perceiveClosing) return;
        perceiveClosing = true;
        perceiving = false;
        updateSystemGestureExclusion();
        perceiveDragging = false;
        if (perceiveDragAnimator != null) {
            perceiveDragAnimator.cancel();
            perceiveDragAnimator = null;
        }
        stopPerceiveTicker();
        unregisterTaskBackCallback();
        hideKeyboard(perceiveInput);
        perceiveInput.clearFocus();
        stopPerceiveCamera();

        if (transitionLayer != null) {
            transitionLayer.animate().cancel();
            transitionLayer.setVisibility(View.GONE);
            transitionLayer.removeAllViews();
        }

        perceiveLayer.animate().cancel();
        perceiveLayer.setVisibility(View.GONE);
        perceiveLayer.setAlpha(1f);
        perceiveLayer.setTranslationY(0f);
        resetPerceiveField();
        boolean returnToCompose = perceiveFromCompose;
        perceiveFromCompose = false;
        if (returnToCompose) {
            composing = true;
            composeLayer.setVisibility(View.VISIBLE);
            composeLayer.setAlpha(1f);
            composeInput.requestFocus();
            composeInput.post(() -> {
                if (composing && !perceiving) showKeyboard(composeInput);
            });
        } else {
            showHomeInstant();
        }
        perceiveClosing = false;
    }

    private void returnPerceiveRow() {
        if (homePerceiveRow == null || !perceiveRowInMasthead) {
            if (homePerceiveRow != null) homePerceiveRow.setAlpha(1f);
            return;
        }
        stopPerceiveTicker();
        View placeholder = perceiveRowPlaceholder;
        if (placeholder == null || transitionLayer == null) {
            dropRow(homePerceiveRow, false);
            return;
        }
        // The row is still the longer masthead width and is centred on the
        // home row while it rotates back. Shifting its content by the same
        // half-extra width at the hand-off keeps the text that sits at the
        // middle of the masthead under the middle of the home row, instead of
        // letting it snap sideways when the row is re-laid out.
        perceiveReturnScrollShift = Math.max(0,
                (homePerceiveRow.getWidth() - placeholder.getWidth()) / 2);
        homePerceiveRow.animate().cancel();
        int[] location = new int[2];
        int[] layerLocation = new int[2];
        placeholder.getLocationOnScreen(location);
        transitionLayer.getLocationOnScreen(layerLocation);
        float targetX = location[0] - layerLocation[0] + placeholder.getWidth() / 2f;
        float targetY = location[1] - layerLocation[1] + placeholder.getHeight() / 2f;
        int rowWidth = homePerceiveRow.getWidth();
        int rowHeight = homePerceiveRow.getHeight();
        float openDelta = Math.max(0.001f, perceiveRowOpenScale - 1f);
        float progress = Math.max(0f, Math.min(1f,
                (homePerceiveRow.getScaleX() - 1f) / openDelta));
        long duration = 180L + Math.round(320L * progress);

        // The actual masthead row turns back down into its home row; no copy.
        homePerceiveRow.animate()
                .x(targetX - rowWidth / 2f)
                .y(targetY - rowHeight / 2f)
                .rotation(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(duration)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    // Scrolling and re-parenting happen in the same frame, so
                    // the two sideways moves cancel instead of being seen.
                    if (homePerceiveRow != null && perceiveReturnScrollShift > 0) {
                        homePerceiveRow.scrollBy(perceiveReturnScrollShift, 0);
                        perceiveReturnScrollShift = 0;
                    }
                    dropRow(homePerceiveRow, false);
                    if (homePerceiveRow != null) homePerceiveRow.setAlpha(1f);
                })
                .start();
    }

    private void resetPerceiveField() {
        perceiveImage = null;
        perceiveCapturing = false;
        perceiveLayer.animate().cancel();
        perceiveLayer.setAlpha(1f);
        perceiveLayer.setTranslationY(0f);
        if (perceiveInput != null) {
            perceiveInput.setText("");
            perceiveInput.clearFocus();
        }
        if (perceiveInputBar != null) {
            perceiveInputBar.setAlpha(1f);
            perceiveInputBar.setTranslationY(0f);
        }
        if (perceiveThumb != null) {
            perceiveThumb.setVisibility(View.GONE);
            perceiveThumb.setImageDrawable(null);
        }
        if (perceivePhotoStrip != null) perceivePhotoStrip.removeAllViews();
        if (perceivePhotoScroll != null) perceivePhotoScroll.setVisibility(View.GONE);
        if (perceiveTypeWatermark != null) {
            perceiveTypeWatermark.setVisibility(View.VISIBLE);
        }
        if (perceiveCaptureHint != null) {
            perceiveCaptureHint.setText("TAP TO CAPTURE");
            perceiveCaptureHint.animate().cancel();
            perceiveCaptureHint.setAlpha(1f);
            perceiveCaptureHint.setTranslationY(0f);
        }
        if (perceiveSend != null) {
            perceiveSend.animate().cancel();
            perceiveSend.setAlpha(1f);
            perceiveSend.setTranslationX(0f);
        }
        if (perceiveCameraFrame != null) {
            perceiveCameraFrame.animate().cancel();
            perceiveCameraFrame.setAlpha(1f);
            perceiveCameraFrame.setTranslationX(0f);
            perceiveCameraFrame.setScaleX(1f);
            perceiveCameraFrame.setScaleY(1f);
        }
        if (perceiveCameraColumn != null) {
            perceiveCameraColumn.setAlpha(1f);
            perceiveCameraColumn.setTranslationX(0f);
            perceiveCameraColumn.setScaleX(1f);
            perceiveCameraColumn.setScaleY(1f);
        }
        if (perceiveFlash != null) {
            perceiveFlash.setVisibility(View.GONE);
            perceiveFlash.setAlpha(0f);
        }
    }

    private void openPerceiveFlow(View source) {
        if (composing || toolsOpen || openTask != null
                || root == null || root.getProgress() > 0.01f) {
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            openPerceiveCamera();
            return;
        }
        if (source == null || transitionLayer == null) {
            openPerceiveCamera();
            return;
        }

        haltHomeRows();
        int[] layerLocation = new int[2];
        int[] sourceLocation = new int[2];
        transitionLayer.getLocationOnScreen(layerLocation);
        source.getLocationOnScreen(sourceLocation);

        TextView clone = new TextView(this);
        if (source instanceof TextView) {
            clone.setText(((TextView) source).getText());
            clone.setTypeface(((TextView) source).getTypeface());
            clone.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                    ((TextView) source).getTextSize());
            clone.setLetterSpacing(((TextView) source).getLetterSpacing());
        } else {
            clone.setText("I PERCEIVE.");
            clone.setTextSize(45f);
        }
        clone.setTextColor(getColor(R.color.ink));
        clone.setIncludeFontPadding(false);
        clone.setGravity(Gravity.CENTER);
        clone.setSingleLine(true);
        clone.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int cloneWidth = clone.getMeasuredWidth();
        int cloneHeight = clone.getMeasuredHeight();

        transitionLayer.setVisibility(View.VISIBLE);
        transitionLayer.removeAllViews();
        transitionLayer.addView(clone, new FrameLayout.LayoutParams(
                cloneWidth, cloneHeight));

        float sourceX = sourceLocation[0] - layerLocation[0]
                + source.getWidth() / 2f;
        float sourceY = sourceLocation[1] - layerLocation[1]
                + source.getHeight() / 2f;
        clone.setX(sourceX - cloneWidth / 2f);
        clone.setY(sourceY - cloneHeight / 2f);
        clone.setPivotX(cloneWidth / 2f);
        clone.setPivotY(cloneHeight / 2f);

        float targetX = transitionLayer.getWidth() / 2f;
        float targetY = transitionLayer.getHeight() * 0.42f;
        clone.animate()
                .x(targetX - cloneWidth / 2f)
                .y(targetY - cloneHeight / 2f)
                .scaleX(1.45f)
                .scaleY(1.45f)
                .alpha(0f)
                .setDuration(380L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        homeContent.animate()
                .alpha(0f)
                .translationY(-dp(10))
                .setDuration(300L)
                .start();

        clone.postDelayed(() -> {
            openPerceiveCamera();
            if (transitionLayer != null) {
                transitionLayer.setVisibility(View.GONE);
                transitionLayer.removeAllViews();
            }
            homeContent.setTranslationY(0f);
            homeContent.animate().alpha(1f).setDuration(220L).start();
        }, 380L);
    }

    private void openPerceiveCamera() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.CAMERA},
                    REQUEST_CAMERA_PERMISSION);
            return;
        }
        launchCamera();
    }

    private void launchCamera() {
        File directory = new File(getCacheDir(), "perceive");
        if (!directory.exists() && !directory.mkdirs()) {
            Toast.makeText(this, R.string.camera_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        File[] stale = directory.listFiles();
        if (stale != null) {
            for (File file : stale) file.delete();
        }
        try {
            File capture = File.createTempFile("perceive_", ".jpg", directory);
            Uri output = FileProvider.getUriForFile(this, getPackageName() + ".files", capture);
            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, output);
            intent.setClipData(ClipData.newRawUri("perceive", output));
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (intent.resolveActivity(getPackageManager()) == null) {
                capture.delete();
                Toast.makeText(this, R.string.camera_missing, Toast.LENGTH_SHORT).show();
                return;
            }
            pendingCaptureFile = capture;
            startActivityForResult(intent, REQUEST_CAPTURE_PHOTO);
        } catch (Exception error) {
            Log.w(TAG, "Unable to open camera", error);
            Toast.makeText(this, R.string.camera_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_LOCATION_PERMISSION) {
            if (hasLocationPermission()) refreshWeatherIfStale();
            return;
        }
        if (requestCode == REQUEST_NOTIFICATION_PERMISSION) {
            return;
        }
        if (requestCode == REQUEST_AUDIO_PERMISSION) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "权限已开启，按住麦克风说话", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "没有麦克风权限", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode != REQUEST_CAMERA_PERMISSION) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            View source = pendingPerceiveSource;
            pendingPerceiveSource = null;
            if (perceiveFromCompose) {
                beginPerceiveFromCompose();
            } else if (!perceiving && !composing) {
                openPerceivePage(source);
            }
        } else {
            pendingPerceiveSource = null;
            perceiveFromCompose = false;
            Toast.makeText(this, R.string.camera_permission, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == DiaryImages.REQUEST) {
            DiaryImages.handleResult(this, resultCode, data);
            return;
        }
        if (requestCode != REQUEST_CAPTURE_PHOTO) return;
        final File capture = pendingCaptureFile;
        pendingCaptureFile = null;
        if (capture == null) return;
        if (resultCode != RESULT_OK) {
            capture.delete();
            return;
        }
        appLoader.execute(() -> {
            byte[] jpeg = compressPhoto(capture);
            capture.delete();
            runOnUiThread(() -> {
                if (jpeg == null) {
                    Toast.makeText(this, R.string.camera_failed, Toast.LENGTH_SHORT).show();
                } else {
                    createImageTask(jpeg);
                }
            });
        });
    }

    private byte[] compressPhoto(File capture) {
        Bitmap source = BitmapFactory.decodeFile(capture.getAbsolutePath());
        if (source == null) return null;
        int rotation = 0;
        try {
            ExifInterface exif = new ExifInterface(capture.getAbsolutePath());
            int orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (orientation == ExifInterface.ORIENTATION_ROTATE_90) rotation = 90;
            else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) rotation = 180;
            else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) rotation = 270;
        } catch (Exception ignored) {
            // Orientation is optional; keep the camera's pixels.
        }
        try {
            float scale = Math.min(1f, 1280f / Math.max(source.getWidth(), source.getHeight()));
            Matrix matrix = new Matrix();
            if (rotation != 0) matrix.postRotate(rotation);
            if (scale < 1f) matrix.postScale(scale, scale);
            Bitmap transformed = Bitmap.createBitmap(source, 0, 0,
                    source.getWidth(), source.getHeight(), matrix, true);
            if (transformed != source) source.recycle();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            transformed.compress(Bitmap.CompressFormat.JPEG, 82, output);
            transformed.recycle();
            return output.toByteArray();
        } catch (Exception error) {
            source.recycle();
            return null;
        }
    }

    private void setupHomeAppRows() {
        if (homeVoice != null) {
            homeVoice.setOnTouchListener((view, event) -> {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        if (composing || perceiving || toolsOpen || openTask != null
                                || surfaceFullOpen || root == null
                                || root.getProgress() > 0.01f || homeVoiceInput == null) {
                            return false;
                        }
                        if (homeVoiceInput.getState() != VoiceInput.STATE_IDLE) return true;
                        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                                != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(
                                    new String[]{android.Manifest.permission.RECORD_AUDIO},
                                    REQUEST_AUDIO_PERMISSION);
                            return true;
                        }
                        if (!homeVoiceInput.start()) {
                            Toast.makeText(this, "麦克风不可用", Toast.LENGTH_SHORT).show();
                            return true;
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        if (homeVoiceInput != null) homeVoiceInput.stopAndTranscribe();
                        return true;
                    default:
                        return true;
                }
            });
        }
        if (homeIntentWant != null) {
            PressMotion.attach(homeIntentWant, 0.985f, 0.6f);
            homeIntentWant.setOnClickListener(view -> openWishFlow(null));
        }
        if (homeHistoryAction != null) {
            PressMotion.attach(homeHistoryAction, 0.985f, 0.6f);
            homeHistoryAction.setOnClickListener(view -> openChatHistory());
        }
        if (homeRecordsAction != null) {
            PressMotion.attach(homeRecordsAction, 0.985f, 0.6f);
            homeRecordsAction.setOnClickListener(view -> openReportArchive());
        }
        if (homeReferenceAction != null) {
            PressMotion.attach(homeReferenceAction, 0.985f, 0.6f);
            homeReferenceAction.setOnClickListener(view -> referenceCurrentSurface());
        }
        if (homeWorkGroup != null) {
            homeWorkGroup.setOnClickListener(view -> showWorkingTasks());
        }
        if (homeArchiveAction != null) {
            PressMotion.attach(homeArchiveAction, 0.985f, 0.6f);
            homeArchiveAction.setOnClickListener(view -> archiveCurrentSurface());
        }
        if (homeOpenAction != null) {
            PressMotion.attach(homeOpenAction, 0.985f, 0.6f);
            homeOpenAction.setOnClickListener(view -> openCurrentSurface());
        }
        if (homeReferenceIcon != null) {
            homeReferenceIcon.setOnClickListener(view -> openReferencedSurface());
        }
        if (composeReferenceIcon != null) {
            PressMotion.attach(composeReferenceIcon);
            composeReferenceIcon.setOnClickListener(view -> openReferencedSurface());
        }
        mainHandler.removeCallbacks(clockRunnable);
        mainHandler.post(clockRunnable);
    }

    private void updateNowClock() {
        Date now = new Date();
        if (nowTimeView != null) {
            nowTimeView.setText(nowTimeFormat.format(now));
        }
        if (nowDateView != null) {
            nowDateView.setText(new SimpleDateFormat("EEE · MMM dd", Locale.ENGLISH)
                    .format(now).toUpperCase(Locale.ROOT));
        }
    }

    /** Each status intent is its own card; the stack is rebuilt on resume. */
    /**
     * The middle is a stage, not a dashboard: it stays quiet until the
     * proactive loop decides that something deserves to be surfaced.
     */
    private static final int MAX_HOME_SURFACES = 8;
    private static final int MAX_HOME_NOTICES = 60;
    private static final String NOTICE_PREFIX = "notice:";
    private static final String PREFERENCE_PREFIX = "pref:";

    private void refreshHomeCards() {
        if (homeTaskList == null) return;
        homeTaskList.removeAllViews();
        List<NotificationCenter.Item> notices = notificationCenter == null
                ? new ArrayList<>() : notificationCenter.list();
        // Notifications that were already sitting there when the launcher
        // started are not "fresh"; only arrivals after that take the stage.
        if (lastNotificationCount < 0) lastNotificationCount = notices.size();
        boolean newNotifications = notices.size() > lastNotificationCount;
        lastNotificationCount = notices.size();

        List<AgentSurface> surfaces = surfaceStore == null
                ? new ArrayList<>() : surfaceStore.activeHomeSurfaces();
        notificationSurfaces.clear();
        List<AgentSurface> noticeSurfaces = new ArrayList<>();
        int noticeCount = Math.min(notices.size(), MAX_HOME_NOTICES);
        for (int i = 0; i < noticeCount; i++) {
            NotificationCenter.Item item = notices.get(i);
            AgentSurface notice = new AgentSurface();
            notice.id = NOTICE_PREFIX + item.id;
            notice.type = AgentSurface.TYPE_NOTIFICATION;
            notice.title = item.appLabel;
            notice.scope = AgentSurface.SCOPE_HOME;
            notice.status = AgentSurface.STATUS_ACTIVE;
            notice.updatedAt = item.postTime;
            try {
                notice.payload.put("app", item.appLabel);
                notice.payload.put("title", item.title);
                notice.payload.put("body", item.body);
                notice.payload.put("time", item.postTime);
            } catch (Exception ignored) {
            }
            noticeSurfaces.add(notice);
            notificationSurfaces.put(notice.id, item);
        }
        surfaces.addAll(0, noticeSurfaces);
        if (surfaces.size() > MAX_HOME_SURFACES + MAX_HOME_NOTICES) {
            surfaces = new ArrayList<>(surfaces.subList(0, MAX_HOME_SURFACES + MAX_HOME_NOTICES));
        }
        preferenceJustStarted = false;
        MemoryStore.Preference preference = nextPreference();
        if (preference != null) {
            AgentSurface ask = new AgentSurface();
            ask.id = PREFERENCE_PREFIX + preference.id;
            ask.type = AgentSurface.TYPE_QUESTION;
            ask.title = "A SMALL QUESTION";
            ask.scope = AgentSurface.SCOPE_HOME;
            ask.status = AgentSurface.STATUS_ACTIVE;
            try {
                ask.payload.put("candidate_id", preference.id);
                ask.payload.put("question", preference.question);
                ask.payload.put("evidence", preference.evidence);
                ask.payload.put("attribute", preference.attribute);
                ask.payload.put("value", preference.value);
            } catch (Exception ignored) {
            }
            surfaces.add(0, ask);
        }
        if (surfaces.isEmpty()) {
            homeSurfaceId = null;
            currentHomeSurface = null;
            updateHomePager(0, 0);
            addIdleSurface();
            return;
        }

        int replyIndex = -1;
        String replyId = null;
        for (int i = 0; i < surfaces.size(); i++) {
            if (AgentSurface.TYPE_REPLY.equals(surfaces.get(i).type)) {
                replyIndex = i;
                replyId = surfaces.get(i).id;
                break;
            }
        }
        boolean newReply = replyId != null && !replyId.equals(lastReplySurfaceId);

        int start = 0;
        boolean found = false;
        for (int i = 0; i < surfaces.size(); i++) {
            if (surfaces.get(i).id.equals(homeSurfaceId)) {
                start = i;
                found = true;
                break;
            }
        }
        if (!found) {
            homeSurfaceId = surfaces.get(0).id;
        } else {
            homeSurfaceId = surfaces.get(start).id;
        }

        int firstWaiting = -1;
        for (int i = 0; i < surfaces.size(); i++) {
            if (surfaces.get(i).isWaiting()) {
                firstWaiting = i;
                break;
            }
        }
        boolean currentWaiting = surfaces.get(start).isWaiting();
        boolean currentReply = AgentSurface.TYPE_REPLY.equals(surfaces.get(start).type);
        if (!currentWaiting && firstWaiting >= 0) {
            // A question/confirmation always takes the stage over a report or
            // a notification.
            start = firstWaiting;
            homeSurfaceId = surfaces.get(start).id;
        } else if (newReply && replyIndex >= 0
                && !currentWaiting && firstWaiting < 0) {
            // A fresh reply is the agent's answer; bring it to the front.
            start = replyIndex;
            homeSurfaceId = surfaces.get(start).id;
            lastReplySurfaceId = replyId;
        } else if (newNotifications && !currentWaiting && firstWaiting < 0
                && !currentReply) {
            // A freshly captured notification takes the stage first, unless a
            // curiosity question was just put in front of the deck.
            start = 0;
            if (surfaces.get(0).id.startsWith(PREFERENCE_PREFIX)) {
                for (int i = 0; i < surfaces.size(); i++) {
                    if (surfaces.get(i).id.startsWith(NOTICE_PREFIX)) {
                        start = i;
                        break;
                    }
                }
            }
            homeSurfaceId = surfaces.get(start).id;
        }
        if (preferenceJustStarted && !newReply && firstWaiting < 0) {
            // A new curiosity question is the one thing this refresh is for.
            start = 0;
            homeSurfaceId = surfaces.get(0).id;
        }

        final List<AgentSurface> deckSurfaces = surfaces;
        SurfaceDeckView deck = new SurfaceDeckView(this);
        deck.setSurfaces(deckSurfaces, start, new SurfaceDeckView.Host() {
            @Override
            public View createContent(AgentSurface surface) {
                if (surface != null && surface.id.startsWith(PREFERENCE_PREFIX)) {
                    MemoryStore.Preference preference = MemoryService.get(MainActivity.this)
                            .store().preference(surface.payload.optString("candidate_id"));
                    if (preference != null) {
                        return new ProactiveQuestionView(MainActivity.this, preference,
                                MainActivity.this::answerPreference);
                    }
                    return null;
                }
                if (surface != null
                        && AgentSurface.TYPE_NOTIFICATION.equals(surface.type)) {
                    NotificationCenter.Item item = notificationSurfaces.get(surface.id);
                    if (item != null) {
                        NotificationInsights.Insight insight = notificationInsights == null
                                ? null : notificationInsights.get(item.packageName);
                        return new NotificationPanelView(MainActivity.this, item, insight,
                                new NotificationPanelView.Listener() {
                                    @Override
                                    public void onOpen(NotificationCenter.Item openItem) {
                                        openNotificationItem(openItem);
                                    }

                                    @Override
                                    public void onAction(NotificationCenter.Item actionItem,
                                                         String kind, String value) {
                                        handleNotificationAction(actionItem, kind, value);
                                    }
                                });
                    }
                    return null;
                }
                return AgentSurfaceRenderer.render(MainActivity.this, surface,
                        AgentSurfaceRenderer.Mode.HOME, homeSurfaceCallbacks());
            }

            @Override
            public boolean isFullCard(AgentSurface surface) {
                return surface != null
                        && (AgentSurface.TYPE_NOTIFICATION.equals(surface.type)
                        || surface.id.startsWith(PREFERENCE_PREFIX));
            }

            @Override
            public void onPageSelected(AgentSurface surface, int index) {
                homeSurfaceId = surface == null ? null : surface.id;
                currentHomeSurface = surface;
                if (surface != null && AgentSurface.TYPE_REPLY.equals(surface.type)) {
                    lastReplySurfaceId = surface.id;
                }
                updateHomePager(index, deckSurfaces.size());
            }
        });
        LinearLayout.LayoutParams deckParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        homeTaskList.addView(deck, deckParams);
        homeDeck = deck;
        currentHomeSurface = deckSurfaces.get(start);
        updateHomePager(start, deckSurfaces.size());
    }

    private AgentSurface stagedSurface() {
        if (homeDeck != null) {
            AgentSurface surface = homeDeck.getCurrentSurface();
            if (surface != null) return surface;
        }
        return currentHomeSurface;
    }

    private MemoryStore.Preference nextPreference() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (!prefs.getBoolean("pref_curiosity", true)) return null;
        MemoryStore store = MemoryService.get(this).store();
        if (activePreferenceId != null) {
            MemoryStore.Preference active = store.preference(activePreferenceId);
            if (active != null && "pending".equals(active.status)) return active;
            activePreferenceId = null;
        }
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(new Date());
        if (today.equals(prefs.getString("pref_ask_day", ""))) return null;
        MemoryStore.Preference candidate = store.topPreference();
        if (candidate == null) return null;
        activePreferenceId = candidate.id;
        preferenceJustStarted = true;
        prefs.edit().putString("pref_ask_day", today)
                .putString("pref_active", candidate.id).apply();
        return candidate;
    }

    private void answerPreference(MemoryStore.Preference preference, String action) {
        if (preference == null) return;
        MemoryStore store = MemoryService.get(this).store();
        if ("remember".equals(action)) {
            store.setPreferenceStatus(preference.id, "confirmed");
            clearActivePreference();
            refreshHomeCards();
            String content = preference.attribute == null || preference.attribute.isEmpty()
                    ? preference.value
                    : preference.attribute + "：" + preference.value;
            new Thread(() -> MemoryService.get(this).add(content,
                    "preference", "user", "asked", "proactive"),
                    "preference-add").start();
        } else if ("reject".equals(action)) {
            store.setPreferenceStatus(preference.id, "rejected");
            clearActivePreference();
            refreshHomeCards();
        } else if ("mute".equals(action)) {
            store.mutePreferenceAttribute(preference.attribute);
            android.content.SharedPreferences prefs =
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            java.util.Set<String> muted = new java.util.HashSet<>(
                    prefs.getStringSet("pref_muted_attributes",
                            new java.util.HashSet<>()));
            muted.add(preference.attribute.toLowerCase(Locale.ROOT));
            prefs.edit().putStringSet("pref_muted_attributes", muted).apply();
            clearActivePreference();
            refreshHomeCards();
        } else {
            clearActivePreference();
            refreshHomeCards();
        }
    }

    private void clearActivePreference() {
        activePreferenceId = null;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit().remove("pref_active").apply();
    }

    private void updateHomePager(int selected, int count) {
        if (homePagerDots != null) homePagerDots.setDots(count, selected);
        if (homePagerCount != null) {
            if (count > 0) {
                homePagerCount.setText(String.format(Locale.ENGLISH,
                        "%02d / %02d", selected + 1, count));
                homePagerCount.setVisibility(View.VISIBLE);
            } else {
                homePagerCount.setText("");
                homePagerCount.setVisibility(View.GONE);
            }
        }
        AgentSurface surface = count > 0 ? stagedSurface() : null;
        boolean preference = surface != null && surface.id.startsWith(PREFERENCE_PREFIX);
        boolean enabled = count > 0 && !preference;
        if (homeSurfaceActions != null) {
            homeSurfaceActions.setVisibility(count > 0 && !preference
                    ? View.VISIBLE : View.INVISIBLE);
        }
        for (View action : new View[]{homeReferenceAction, homeOpenAction, homeArchiveAction}) {
            if (action == null) continue;
            action.setEnabled(enabled);
            action.setAlpha(1f);
        }
        updateReferenceButtons();
    }

    private void referenceCurrentSurface() {
        AgentSurface surface = stagedSurface();
        if (surface == null) return;
        if (surface.id.startsWith(PREFERENCE_PREFIX)) return;
        if (surface.id.equals(referencedSurfaceId)) {
            clearReference();
            return;
        }
        AgentSurface latest = surfaceStore == null ? null : surfaceStore.get(surface.id);
        if (latest != null) surface = latest;
        NotificationCenter.Item notice = notificationSurfaces.get(surface.id);
        if (notice != null) {
            String seed = "用户引用了一条通知。\n应用：" + notice.appLabel
                    + (notice.title == null || notice.title.isEmpty()
                    ? "" : "\n标题：" + notice.title)
                    + (notice.body == null || notice.body.isEmpty()
                    ? "" : "\n内容：" + notice.body)
                    + "\n\n请先简要说明这条通知，然后等待用户的下一步指示。";
            AgentTask task = createTaskInternal(seed);
            mainHandler.postDelayed(() -> {
                if (tasks.contains(task)) openTask(task);
            }, 160L);
            return;
        }

        // A report keeps its own conversation: replies continue in the task
        // that produced it instead of starting a new thread.
        referencedSurfaceId = surface.id;
        AgentTask task = findTaskByConversation(surface.conversationId);
        referencedTask = task;
        referenceContext = task == null ? buildReferenceContext(surface, null) : "";
        updateReferenceIndicators();
        flyReferenceIcon();
    }

    /** Drops the pinned report; the next message starts without its context. */
    private void clearReference() {
        referencedTask = null;
        referenceContext = "";
        referencedSurfaceId = "";
        if (root != null) {
            View flying = root.findViewWithTag("reference-flight");
            if (flying != null) root.removeView(flying);
        }
        updateReferenceIndicators();
    }

    private void archiveCurrentSurface() {
        AgentSurface surface = stagedSurface();
        android.util.Log.i("CreamArchive", "archive deck="
                + (homeDeck == null ? null : homeDeck.getCurrentSurface() == null
                ? "null" : homeDeck.getCurrentSurface().id)
                + " cached=" + (currentHomeSurface == null ? "null" : currentHomeSurface.id));
        if (surface == null) return;
        if (surface.id.startsWith(PREFERENCE_PREFIX)) {
            clearActivePreference();
            refreshHomeCards();
            return;
        }
        NotificationCenter.Item notice = notificationSurfaces.get(surface.id);
        if (notice != null) {
            if (notificationCenter != null) notificationCenter.remove(notice.id);
        } else {
            dismissAgentSurface(surface);
        }
        if (surface.id.equals(referencedSurfaceId)) {
            clearReference();
        }
    }

    private String buildReferenceContext(AgentSurface surface,
                                         NotificationCenter.Item notice) {
        if (notice != null) {
            return "应用：" + notice.appLabel
                    + (notice.title == null || notice.title.isEmpty()
                    ? "" : "\n标题：" + notice.title)
                    + (notice.body == null || notice.body.isEmpty()
                    ? "" : "\n内容：" + notice.body);
        }
        String title = surface.title == null ? "" : surface.title.trim();
        String body = surfaceBody(surface);
        if (body.isEmpty()) body = surface.subtitle == null ? "" : surface.subtitle.trim();
        return (title.isEmpty() ? "" : "标题：" + title + "\n") + "内容：" + body;
    }

    private void updateReferenceIndicators() {
        boolean pinned = !referencedSurfaceId.isEmpty();
        if (homeReferenceIcon != null) {
            homeReferenceIcon.setVisibility(pinned ? View.VISIBLE : View.INVISIBLE);
        }
        if (composeReferenceIcon != null) {
            composeReferenceIcon.setVisibility(pinned ? View.VISIBLE : View.GONE);
        }
        updateReferenceButtons();
    }

    private void updateReferenceButtons() {
        if (homeReferenceLabel == null) return;
        AgentSurface staged = stagedSurface();
        boolean pinned = staged != null && staged.id.equals(referencedSurfaceId);
        homeReferenceLabel.setText(pinned ? "UNLINK" : "REFERENCE");
        homeReferenceLabel.setTextColor(getColor(pinned ? R.color.muted : R.color.accent));
    }

    private void openReferencedSurface() {
        if (referencedSurfaceId.isEmpty() || surfaceStore == null) return;
        AgentSurface surface = surfaceStore.get(referencedSurfaceId);
        if (surface != null) openSurfaceFullPage(surface);
    }

    private void openCurrentSurface() {
        AgentSurface surface = stagedSurface();
        if (surface == null) return;
        if (surface.id.startsWith(PREFERENCE_PREFIX)) return;
        NotificationCenter.Item notice = notificationSurfaces.get(surface.id);
        if (notice != null) {
            openNotificationItem(notice);
            return;
        }
        openSurfaceFullPage(surface);
    }

    /** The report icon peels off the stage and flies down to the WANT dock. */
    private void flyReferenceIcon() {
        if (root == null || homeReferenceIcon == null) return;
        homeReferenceIcon.setVisibility(View.INVISIBLE);
        View old = root.findViewWithTag("reference-flight");
        if (old != null) root.removeView(old);

        int size = dp(40);
        ImageView flying = new ImageView(this);
        flying.setTag("reference-flight");
        flying.setImageResource(R.drawable.ic_report);
        flying.setImageTintList(android.content.res.ColorStateList.valueOf(
                getColor(R.color.accent)));
        flying.setAlpha(0f);
        flying.setRotation(-30f);
        flying.setScaleX(0.5f);
        flying.setScaleY(0.5f);
        root.addView(flying, new FrameLayout.LayoutParams(size, size));

        int[] rootLoc = new int[2];
        root.getLocationInWindow(rootLoc);
        int[] iconLoc = new int[2];
        homeReferenceIcon.getLocationInWindow(iconLoc);
        int[] stageLoc = new int[2];
        if (homeTaskList != null) {
            homeTaskList.getLocationInWindow(stageLoc);
        } else {
            stageLoc[0] = rootLoc[0];
            stageLoc[1] = rootLoc[1] + dp(90);
        }

        float endX = iconLoc[0] - rootLoc[0]
                + (homeReferenceIcon.getWidth() - size) / 2f;
        float endY = iconLoc[1] - rootLoc[1]
                + (homeReferenceIcon.getHeight() - size) / 2f;
        float startX = root.getWidth() / 2f - size / 2f;
        float startY = Math.max(0, stageLoc[1] - rootLoc[1] + dp(8));

        flying.setX(startX);
        flying.setY(startY);
        flying.animate()
                .x(endX)
                .y(endY)
                .alpha(1f)
                .rotation(-12f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(460L)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> {
                    root.removeView(flying);
                    if (homeReferenceIcon != null) {
                        homeReferenceIcon.setVisibility(referencedSurfaceId.isEmpty()
                                ? View.INVISIBLE : View.VISIBLE);
                    }
                })
                .start();
    }

    private void openNotificationItem(NotificationCenter.Item item) {
        if (item == null || notificationCenter == null) return;
        StatusBarNotification sbn = notificationCenter.live(item.id);
        if (sbn != null) {
            openNotification(sbn);
        } else {
            openPackage(item.packageName);
        }
    }

    private void handleNotificationAction(NotificationCenter.Item item,
                                          String kind, String value) {
        android.util.Log.i("CreamArchive", "action kind=" + kind
                + " item=" + (item == null ? "null" : item.id));
        if (item == null) return;
        if ("archive".equals(kind)) {
            if (notificationCenter != null) notificationCenter.remove(item.id);
            return;
        }
        if ("reply".equals(kind)) {
            String text = value == null ? "" : value.trim();
            if (text.isEmpty() && notificationInsights != null) {
                NotificationInsights.Insight insight =
                        notificationInsights.get(item.packageName);
                text = insight == null ? "" : insight.reply;
            }
            if (!text.isEmpty()) openWishWithText(text);
            return;
        }
        openNotificationItem(item);
    }

    private void openWishWithText(String text) {
        if (text == null || text.isEmpty()) return;
        pendingComposeText = text;
        openWishFlow(null);
    }

    private void openPackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        for (AppEntry app : new ArrayList<>(allApps)) {
            if (packageName.equals(app.component.getPackageName())) {
                openApp(app);
                return;
            }
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) return;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(launch);
        } catch (RuntimeException ignored) {
            // Nothing else to open.
        }
    }

    private void clearNotificationReport() {
        if (notificationCenter != null) notificationCenter.clear();
    }

    /** Opens the conversation behind a home card and puts the cursor in it. */
    private void replyToSurface(AgentSurface surface) {
        if (surface == null) return;
        AgentTask task = findTaskByConversation(surface.conversationId);
        if (task == null || task.controller == null) return;
        openTask(task);
        View input = task.page.findViewById(R.id.agent_input);
        if (input == null) return;
        input.post(() -> {
            input.requestFocus();
            showKeyboard(input);
        });
    }

    private AgentSurfaceRenderer.Callbacks homeSurfaceCallbacks() {
        return new AgentSurfaceRenderer.Callbacks() {
            @Override
            public void onAction(AgentSurface surface, String actionId, String value) {
                handleSurfaceAction(surface, actionId, value, false);
            }

            @Override
            public void onOpen(AgentSurface surface) {
                openSurfaceFullPage(surface);
            }

            @Override
            public void onDismiss(AgentSurface surface) {
                dismissAgentSurface(surface);
            }
        };
    }

    private void onSurfaceStoreChanged() {
        if (isFinishing() || isDestroyed()) return;
        refreshHomeFeed();
        if (surfaceFullOpen && fullSurface != null) {
            AgentSurface latest = surfaceStore == null ? null : surfaceStore.get(fullSurface.id);
            if (latest == null || AgentSurface.STATUS_DISMISSED.equals(latest.status)
                    || AgentSurface.STATUS_SUPERSEDED.equals(latest.status)
                    || AgentSurface.STATUS_EXPIRED.equals(latest.status)) {
                closeSurfaceFullPage();
            } else {
                openSurfaceFullPage(latest);
            }
        }
    }

    private void handleSurfaceAction(AgentSurface surface, String actionId,
                                     String value, boolean fromFullPage) {
        if (surface == null) return;
        AgentSurface latest = surfaceStore == null ? null : surfaceStore.get(surface.id);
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

    private void openSurfaceFullPage(AgentSurface surface) {
        if (surface == null || surfaceFullHost == null) return;
        fullSurface = surface;
        surfaceFullOpen = true;
        hideKeyboard(agentPageHost == null ? surfaceFullHost : agentPageHost);
        surfaceFullHost.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(getColor(R.color.cream));
        page.setPadding(dp(20), dp(10), dp(20), 0);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = homeText("BACK", 10f, R.color.muted);
        back.setTypeface(Fonts.bold());
        back.setLetterSpacing(0.18f);
        back.setPadding(0, dp(8), dp(14), dp(8));
        back.setOnClickListener(v -> closeSurfaceFullPage());
        PressMotion.attach(back);
        header.addView(back);
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView type = homeText("SURFACE", 9f, R.color.accent);
        type.setTypeface(Fonts.bold());
        type.setLetterSpacing(0.22f);
        header.addView(type);
        page.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View line = new View(this);
        line.setBackgroundColor(getColor(R.color.line));
        page.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        View content = AgentSurfaceRenderer.render(this, surface,
                AgentSurfaceRenderer.Mode.FULL, new AgentSurfaceRenderer.Callbacks() {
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
                });
        scroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        surfaceFullHost.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        surfaceFullHost.setVisibility(View.VISIBLE);
        surfaceFullHost.bringToFront();
        showSystemBars();
        updateSystemGestureExclusion();
    }

    private void closeSurfaceFullPage() {
        surfaceFullOpen = false;
        fullSurface = null;
        if (surfaceFullHost != null) {
            surfaceFullHost.removeAllViews();
            surfaceFullHost.setVisibility(View.GONE);
        }
        showSystemBars();
        updateSystemGestureExclusion();
    }

    @Nullable
    private AgentTask findTaskByConversation(String conversationId) {
        if (conversationId == null || conversationId.isEmpty()) return null;
        for (AgentTask task : tasks) {
            if (task.controller == null) continue;
            if (conversationId.equals(task.controller.getSessionId())
                    || conversationId.equals(task.pendingSession)) {
                return task;
            }
        }
        return null;
    }

    private void addIdleSurface() {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, dp(26), 0, dp(18));

        TextView eyebrow = homeText("SURFACE", 9f, R.color.accent);
        eyebrow.setTypeface(Fonts.bold());
        eyebrow.setLetterSpacing(0.24f);
        block.addView(eyebrow);

        TextView title = homeText("All quiet.", 30f, R.color.ink);
        title.setTypeface(Fonts.regular());
        title.setLetterSpacing(-0.02f);
        title.setPadding(0, dp(8), 0, 0);
        block.addView(title);

        TextView note = homeText(
                "The proactive loop will surface a card here when it decides something matters.",
                11f, R.color.muted);
        note.setLineSpacing(0f, 1.35f);
        note.setPadding(0, dp(8), 0, 0);
        block.addView(note);

        homeTaskList.addView(block, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView homeText(String text, float sizeSp, int colorRes) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setIncludeFontPadding(false);
        view.setTextColor(getColor(colorRes));
        return view;
    }

    private void openAppListPage() {
        if (root == null || root.getProgress() > 0.01f
                || composing || toolsOpen || openTask != null) {
            return;
        }
        openAppSearch();
        root.openImmediately();
        resultsList.post(() -> resultsList.scrollToPosition(0));
    }

    private void openMiniApp(MiniApps.App app) {
        MiniApps.Page page = MiniApps.create(this, app, this::closeMiniApp);
        showInternalPage(page.view, page.onBack);
    }

    private void openChatHistory() {
        List<MiniApps.ChatEntry> entries = new ArrayList<>();
        for (int i = tasks.size() - 1; i >= 0; i--) {
            AgentTask task = tasks.get(i);
            entries.add(new MiniApps.ChatEntry(task.title, () -> openTaskFromHistory(task)));
        }
        showInternalPage(MiniApps.createChatHistory(this, entries, this::closeMiniApp),
                this::closeMiniApp);
    }

    private void openTaskFromHistory(AgentTask task) {
        if (task == null || task.controller == null) return;
        miniAppOpen = false;
        miniAppBack = null;
        if (miniAppHost != null) {
            miniAppHost.removeAllViews();
            miniAppHost.setVisibility(View.GONE);
        }
        openTask(task);
    }

    private void openRagMem() {
        showInternalPage(MiniApps.createRagMem(this, this::closeMiniApp),
                this::closeMiniApp);
    }

    private void openProactive() {
        showInternalPage(MiniApps.createProactive(this, this::closeMiniApp),
                this::closeMiniApp);
    }

    /** One list for every user-visible report, reply, approval, form and notice. */
    private void openReportArchive() {
        List<MiniApps.ReportEntry> entries = new ArrayList<>();
        if (surfaceStore != null) {
            for (AgentSurface surface : surfaceStore.allSurfaces()) {
                if (surface == null) continue;
                final String surfaceId = surface.id;
                entries.add(new MiniApps.ReportEntry(
                        reportLogType(surface.type),
                        reportLogTitle(surface),
                        reportLogSubtitle(surface),
                        reportLogStatus(surface),
                        surface.updatedAt,
                        () -> {
                            AgentSurface latest = surfaceStore == null
                                    ? null : surfaceStore.get(surfaceId);
                            if (latest != null) openSurfaceFullPage(latest);
                        }));
            }
        }
        if (notificationCenter != null) {
            for (NotificationCenter.Item item : notificationCenter.history()) {
                final NotificationCenter.Item notice = item;
                String title = item.title == null ? "" : item.title.trim();
                if (title.isEmpty()) title = item.appLabel;
                String subtitle = item.body == null ? "" : item.body.trim();
                if (!item.appLabel.isEmpty() && !item.appLabel.equals(title)) {
                    subtitle = subtitle.isEmpty()
                            ? item.appLabel : subtitle + " · " + item.appLabel;
                }
                entries.add(new MiniApps.ReportEntry("NOTICE",
                        title.isEmpty() ? "通知" : title, subtitle, "",
                        item.postTime, () -> showNotificationRecord(notice)));
            }
        }
        entries.sort((a, b) -> Long.compare(b.time, a.time));
        showInternalPage(MiniApps.createReportLog(this, entries, this::closeMiniApp),
                this::closeMiniApp);
    }

    private void showNotificationRecord(NotificationCenter.Item item) {
        if (item == null) return;
        StringBuilder body = new StringBuilder();
        if (!item.appLabel.isEmpty()) body.append(item.appLabel).append("\n");
        if (!item.title.isEmpty()) body.append(item.title).append("\n");
        if (!item.body.isEmpty()) body.append("\n").append(item.body).append("\n");
        body.append("\n").append(reportLogTime(item.postTime));
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("通知记录")
                .setMessage(body.toString().trim())
                .setNegativeButton("关闭", null);
        if (!item.packageName.isEmpty()) {
            builder.setPositiveButton("打开应用",
                    (dialog, which) -> openPackage(item.packageName));
        }
        builder.show();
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
        if (AgentSurface.STATUS_DISMISSED.equals(surface.status)) return "DISMISSED";
        if (AgentSurface.STATUS_SUPERSEDED.equals(surface.status)) return "SUPERSEDED";
        if (AgentSurface.STATUS_EXPIRED.equals(surface.status)) return "EXPIRED";
        return "";
    }

    private static String reportLogTime(long millis) {
        if (millis <= 0L) return "";
        return new SimpleDateFormat("MMM d, HH:mm", Locale.ENGLISH)
                .format(new Date(millis)).toUpperCase(Locale.ROOT);
    }

    private void showInternalPage(View page) {
        showInternalPage(page, this::closeMiniApp);
    }

    private void showInternalPage(View page, Runnable onBack) {
        if (page == null) return;
        if (root != null && root.getProgress() > 0.01f) {
            root.closeImmediately();
        }
        hideKeyboard(searchInput);
        if (searchInput != null) searchInput.clearFocus();
        hideKeyboard(composeInput);
        composeInput.clearFocus();
        if (miniAppHost == null || homeContent == null) return;
        miniAppHost.removeAllViews();
        miniAppHost.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        miniAppHost.setVisibility(View.VISIBLE);
        homeContent.setVisibility(View.GONE);
        miniAppOpen = true;
        miniAppBack = onBack;
        registerTaskBackCallback();
        updateSystemGestureExclusion();
    }

    private void closeMiniApp() {
        if (!miniAppOpen) return;
        miniAppOpen = false;
        miniAppBack = null;
        hideImeImmediately();
        if (miniAppHost != null) {
            miniAppHost.removeAllViews();
            miniAppHost.setVisibility(View.GONE);
        }
        if (homeContent != null) {
            homeContent.setVisibility(View.VISIBLE);
            homeContent.setAlpha(1f);
            resetHomeExitTransforms();
        }
        unregisterTaskBackCallback();
        showSystemBars();
        refreshHomeFeed();
    }

    /** Drops weather cached by the old IP lookup so the home never shows an IP guess. */
    private void purgeIpWeatherIfNeeded() {
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (WEATHER_SOURCE_DEVICE.equals(preferences.getString(PREF_WEATHER_SOURCE, ""))) return;
        preferences.edit()
                .remove(PREF_WEATHER_TEMP)
                .remove(PREF_WEATHER_LOCATION)
                .remove(PREF_WEATHER_CONDITION)
                .remove(PREF_WEATHER_CODE)
                .remove(PREF_WEATHER_TIME)
                .remove(PREF_WEATHER_HOURS)
                .apply();
    }

    private void loadCachedWeather() {
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String temperature = preferences.getString(PREF_WEATHER_TEMP, "--°C");
        String condition = preferences.getString(PREF_WEATHER_CONDITION, "WEATHER");
        String location = preferences.getString(PREF_WEATHER_LOCATION, "");
        int code = preferences.getInt(PREF_WEATHER_CODE, -1);
        if (code < 0) code = WeatherClient.codeForCondition(condition);

        loadCachedHours(preferences);
        if (weatherHours.isEmpty()) {
            long at = preferences.getLong(PREF_WEATHER_TIME, 0L);
            String time = at > 0L
                    ? weatherTimeFormat.format(new Date(at))
                    : "--:--";
            weatherHours.add(new WeatherClient.Hour(
                    time, temperature, condition, code));
        }
        showWeather(temperature, condition, code, location);
    }

    private void showWeather(String temperature, String condition, int code, String location) {
        if (weatherLocation != null) {
            weatherLocation.setText(location == null || location.trim().isEmpty()
                    ? "—" : location.toUpperCase(java.util.Locale.ROOT));
        }
        if (weatherCondition != null) {
            weatherCondition.setText(condition == null
                    ? "WEATHER" : condition.toUpperCase(java.util.Locale.ROOT));
        }
        if (weatherTemp != null) {
            weatherTemp.setText(styledTemperature(temperature));
        }
        if (weatherRow != null) weatherRow.post(this::positionHomeBody);
        if (weatherBlocks != null) {
            weatherBlocks.setColors(weatherHourColors(code));
        }
    }

    /** The number stays hero-sized; the unit drops to a quiet suffix. */
    private CharSequence styledTemperature(String temperature) {
        String value = temperature == null || temperature.trim().isEmpty()
                ? "--°C" : temperature;
        SpannableStringBuilder styled = new SpannableStringBuilder(value);
        int unit = value.indexOf('°');
        if (unit <= 0) unit = value.indexOf('C');
        if (unit > 0) {
            styled.setSpan(new RelativeSizeSpan(0.4f), unit, value.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new ForegroundColorSpan(getColor(R.color.muted)),
                    unit, value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return styled;
    }

    private int[] weatherHourColors(int fallbackCode) {
        if (weatherHours.isEmpty()) return weatherPaletteForCode(fallbackCode);
        int[] colors = new int[weatherHours.size()];
        for (int i = 0; i < weatherHours.size(); i++) {
            colors[i] = weatherPaletteForCode(weatherHours.get(i).code)[0];
        }
        return colors;
    }

    private void loadCachedHours(SharedPreferences preferences) {
        weatherHours.clear();
        String raw = preferences.getString(PREF_WEATHER_HOURS, "");
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONArray entries = new JSONArray(raw);
            for (int i = 0; i < entries.length(); i++) {
                JSONArray entry = entries.optJSONArray(i);
                if (entry == null) continue;
                String time = entry.optString(0, "");
                String temperature = entry.optString(1, "");
                String condition = entry.optString(2, "");
                int code = entry.optInt(3, -1);
                if (!time.isEmpty() && !temperature.isEmpty()) {
                    weatherHours.add(new WeatherClient.Hour(
                            time, temperature, condition, code));
                }
            }
        } catch (Exception ignored) {
            // A damaged forecast cache falls back to the current reading.
        }
    }

    private void replaceWeatherHours(List<WeatherClient.Hour> hours) {
        if (hours == null || hours.isEmpty()) return;
        weatherHours.clear();
        weatherHours.addAll(hours);
        try {
            JSONArray entries = new JSONArray();
            for (WeatherClient.Hour hour : weatherHours) {
                entries.put(new JSONArray()
                        .put(hour.time)
                        .put(hour.temperature)
                        .put(hour.condition)
                        .put(hour.code));
            }
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(PREF_WEATHER_HOURS, entries.toString())
                    .apply();
        } catch (Exception ignored) {
            // The live list still works without a cache.
        }
    }

    private void showWeatherScrub(int index, int count) {
        if (weatherHours.isEmpty() || weatherScrub == null) return;
        mainHandler.removeCallbacks(hideWeatherScrubRunnable);
        // One block equals the next forecast hour; blocks past the available
        // hourly entries hold on the last known hour.
        int hourIndex = Math.max(0, Math.min(weatherHours.size() - 1, index));
        WeatherClient.Hour hour = weatherHours.get(hourIndex);

        int[] palette = weatherPaletteForCode(hour.code);
        int textColor = weatherTextColor(palette[0]);
        if (weatherScrubMarker != null) {
            weatherScrubMarker.setBackgroundColor(palette[0]);
        }
        if (weatherScrubTime != null) {
            weatherScrubTime.setText("+" + (hourIndex + 1) + "H  " + hour.time);
            weatherScrubTime.setTextColor(textColor);
        }
        if (weatherScrubTemp != null) {
            weatherScrubTemp.setText(hour.temperature);
            weatherScrubTemp.setTextColor(textColor);
        }
        if (weatherScrubCondition != null) {
            weatherScrubCondition.setText(hour.condition);
            weatherScrubCondition.setTextColor(textColor);
        }
        weatherScrub.setVisibility(View.VISIBLE);
    }

    private void hideWeatherScrub() {
        mainHandler.removeCallbacks(hideWeatherScrubRunnable);
        if (weatherScrub != null) weatherScrub.setVisibility(View.GONE);
    }

    private int[] weatherPaletteForCode(int code) {
        switch (code) {
            case 0:
                return palette(R.color.macaron_pistachio, R.color.macaron_mint,
                        R.color.macaron_pistachio);
            case 1:
                return palette(R.color.macaron_pistachio, R.color.macaron_mint,
                        R.color.macaron_lemon);
            case 2:
                return palette(R.color.macaron_lemon, R.color.macaron_pistachio,
                        R.color.macaron_cloud);
            case 51:
            case 53:
            case 55:
                return palette(R.color.macaron_sky, R.color.macaron_cloud,
                        R.color.macaron_sky);
            case 61:
            case 63:
            case 65:
            case 80:
            case 81:
            case 82:
                return palette(R.color.macaron_rain, R.color.macaron_sky,
                        R.color.macaron_rain);
            case 56:
            case 57:
            case 66:
            case 67:
            case 71:
            case 73:
            case 75:
            case 77:
            case 85:
            case 86:
                return palette(R.color.macaron_snow, R.color.macaron_sky,
                        R.color.macaron_snow);
            case 95:
            case 96:
            case 99:
                return palette(R.color.macaron_storm, R.color.macaron_lavender,
                        R.color.macaron_cloud);
            case 45:
            case 48:
                return palette(R.color.macaron_cloud, R.color.macaron_lavender,
                        R.color.macaron_cloud);
            case 3:
                return palette(R.color.macaron_cloud, R.color.macaron_sky,
                        R.color.macaron_lavender);
            default:
                return palette(R.color.macaron_cloud, R.color.macaron_lavender,
                        R.color.macaron_sky);
        }
    }

    private int[] palette(int... colors) {
        int[] values = new int[colors.length];
        for (int i = 0; i < colors.length; i++) {
            values[i] = getColor(colors[i]);
        }
        return values;
    }

    /** Keeps the macaron tint but deepens it enough to read at 14sp. */
    private int weatherTextColor(int base) {
        int ink = getColor(R.color.ink);
        float mix = 0.38f;
        return Color.rgb(
                Math.round(Color.red(base) * (1f - mix) + Color.red(ink) * mix),
                Math.round(Color.green(base) * (1f - mix) + Color.green(ink) * mix),
                Math.round(Color.blue(base) * (1f - mix) + Color.blue(ink) * mix));
    }

    /** Refreshes from the device location no more than twice an hour. */
    private void refreshWeatherIfStale() {
        if (weatherLoading) return;
        if (!hasLocationPermission()) {
            requestLocationPermissionOnce();
            return;
        }
        final SharedPreferences preferences =
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        long last = preferences.getLong(PREF_WEATHER_TIME, 0L);
        boolean deviceSourced = WEATHER_SOURCE_DEVICE.equals(
                preferences.getString(PREF_WEATHER_SOURCE, ""));
        boolean missingColor = preferences.getInt(PREF_WEATHER_CODE, -1) < 0
                && !preferences.getString(PREF_WEATHER_TEMP, "").isEmpty();
        boolean missingLocation = preferences.getString(PREF_WEATHER_LOCATION, "").isEmpty();
        if (deviceSourced && !missingColor && !missingLocation && last > 0L
                && System.currentTimeMillis() - last < WEATHER_REFRESH_MS) {
            return;
        }

        weatherLoading = true;
        try {
            weatherLoader.execute(() -> {
                WeatherClient.Weather weather = WeatherClient.fetch(this);
                if (weather != null) {
                    android.content.SharedPreferences.Editor editor = preferences.edit()
                            .putString(PREF_WEATHER_TEMP, weather.temperature)
                            .putString(PREF_WEATHER_CONDITION, weather.condition)
                            .putInt(PREF_WEATHER_CODE, weather.code)
                            .putString(PREF_WEATHER_SOURCE, WEATHER_SOURCE_DEVICE)
                            .putLong(PREF_WEATHER_TIME, weather.fetchedAt);
                    if (!weather.location.isEmpty()) {
                        editor.putString(PREF_WEATHER_LOCATION, weather.location);
                    }
                    editor.apply();
                }
                runOnUiThread(() -> {
                    weatherLoading = false;
                    if (!isFinishing() && !isDestroyed() && weather != null) {
                        replaceWeatherHours(weather.hours);
                        showWeather(weather.temperature, weather.condition,
                                weather.code, weather.location);
                    }
                });
            });
        } catch (RuntimeException error) {
            weatherLoading = false;
        }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestLocationPermissionOnce() {
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (preferences.getBoolean(PREF_LOCATION_ASKED, false)) return;
        preferences.edit().putBoolean(PREF_LOCATION_ASKED, true).apply();
        requestPermissions(new String[]{
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION}, REQUEST_LOCATION_PERMISSION);
    }

    private void loadUsageStats() {
        appOpenCounts.clear();
        appLastUsed.clear();
        usageEvents.clear();

        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String raw = preferences.getString(PREF_APP_OPEN_COUNTS, "");
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONObject counts = new JSONObject(raw);
                java.util.Iterator<String> keys = counts.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    int value = counts.optInt(key, 0);
                    if (value > 0) appOpenCounts.put(key, value);
                }
            } catch (Exception ignored) {
                // A bad count blob should never stop the desktop from starting.
            }
        }

        String lastRaw = preferences.getString(PREF_APP_LAST_USED, "");
        if (lastRaw != null && !lastRaw.isEmpty()) {
            try {
                JSONObject last = new JSONObject(lastRaw);
                java.util.Iterator<String> keys = last.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    long at = last.optLong(key, 0L);
                    if (at > 0L) appLastUsed.put(key, at);
                }
            } catch (Exception ignored) {
                // Recency is optional.
            }
        }

        long cutoff = System.currentTimeMillis() - USAGE_RETENTION_MS;
        String eventsRaw = preferences.getString(PREF_APP_USAGE_EVENTS, "");
        if (eventsRaw != null && !eventsRaw.isEmpty()) {
            try {
                JSONArray events = new JSONArray(eventsRaw);
                for (int i = 0; i < events.length(); i++) {
                    JSONArray pair = events.optJSONArray(i);
                    if (pair == null) continue;
                    String key = pair.optString(0, "");
                    long at = pair.optLong(1, 0L);
                    if (key.isEmpty() || at < cutoff) continue;
                    usageEvents.add(new UsageEvent(key, at));
                    Long known = appLastUsed.get(key);
                    if (known == null || at > known) appLastUsed.put(key, at);
                }
            } catch (Exception ignored) {
                // The refresh log is a nicety.
            }
        }
        while (usageEvents.size() > USAGE_EVENT_LIMIT) usageEvents.remove(0);
    }

    private void recordAppOpen(AppEntry entry) {
        String key = countKey(entry);
        long now = System.currentTimeMillis();
        appOpenCounts.put(key, appOpenCounts.getOrDefault(key, 0) + 1);
        appLastUsed.put(key, now);
        usageEvents.add(new UsageEvent(key, now));

        long cutoff = now - USAGE_RETENTION_MS;
        for (int i = usageEvents.size() - 1; i >= 0; i--) {
            if (usageEvents.get(i).at < cutoff) usageEvents.remove(i);
        }
        while (usageEvents.size() > USAGE_EVENT_LIMIT) usageEvents.remove(0);

        persistUsage();
    }

    private void persistUsage() {
        try {
            JSONObject counts = new JSONObject();
            for (Map.Entry<String, Integer> pair : appOpenCounts.entrySet()) {
                counts.put(pair.getKey(), pair.getValue());
            }

            JSONObject last = new JSONObject();
            for (Map.Entry<String, Long> pair : appLastUsed.entrySet()) {
                last.put(pair.getKey(), pair.getValue());
            }

            JSONArray events = new JSONArray();
            for (UsageEvent event : usageEvents) {
                events.put(new JSONArray().put(event.key).put(event.at));
            }

            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(PREF_APP_OPEN_COUNTS, counts.toString())
                    .putString(PREF_APP_LAST_USED, last.toString())
                    .putString(PREF_APP_USAGE_EVENTS, events.toString())
                    .apply();
        } catch (Exception ignored) {
            // Counting is a nicety; never fail an app launch over it.
        }
    }

    private static String countKey(AppEntry entry) {
        return entry.component.flattenToString();
    }


    private void setupNotifications() {
        notificationAdapter = new NotificationAdapter(this, this::openNotification);
        notificationList.setLayoutManager(
                new LinearLayoutManager(this, RecyclerView.HORIZONTAL, false));
        notificationList.setAdapter(notificationAdapter);
        notificationList.setItemAnimator(null);
        notificationList.setHasFixedSize(true);
        PagerSnapHelper snap = new PagerSnapHelper();
        snap.attachToRecyclerView(notificationList);
        notificationCenter = NotificationCenter.getInstance(this);
        notificationCenter.addListener(notificationCenterListener);
        notificationInsights = NotificationInsights.getInstance(this);
        notificationInsights.addListener(notificationInsightsListener);
        absorbExistingNotifications();
    }

    /** Move anything already sitting in the shade onto the home report. */
    private void absorbExistingNotifications() {
        if (notificationCenter == null) return;
        for (StatusBarNotification sbn : AgentNotificationListener.displayableActive()) {
            NotificationCenter.Item item = notificationCenter.capture(sbn);
            if (item != null) NotificationAnalyzer.get(this).onCaptured(item);
            AgentNotificationListener.cancel(sbn.getKey());
        }
    }

    private void scheduleNotificationRefresh() {
        mainHandler.removeCallbacks(notificationRefreshRunnable);
        mainHandler.postDelayed(notificationRefreshRunnable, 40L);
    }

    private void refreshNotifications() {
        if (posterNotifications == null || notificationAdapter == null) return;
        List<StatusBarNotification> active = AgentNotificationListener.displayableActive();
        notificationAdapter.submit(active);
        // Notifications remain off the poster; the NOW cards replace them.
        posterNotifications.setVisibility(View.GONE);
        if (notificationCount != null) {
            notificationCount.setText(String.format(Locale.ENGLISH, "%02d", active.size()));
        }
        if (!active.isEmpty()) {
            notificationList.post(() -> notificationList.scrollToPosition(0));
        }
    }

    private void openNotification(StatusBarNotification sbn) {
        if (sbn == null) return;
        String packageName = sbn.getPackageName();
        boolean handled = false;

        AppEntry matching = null;
        for (AppEntry app : new ArrayList<>(allApps)) {
            if (packageName.equals(app.component.getPackageName())) {
                matching = app;
                break;
            }
        }

        // Prefer the notification's own intent: for merged chats it opens the
        // exact conversation instead of the app's home screen.
        Notification notification = sbn.getNotification();
        if (notification != null && notification.contentIntent != null) {
            try {
                notification.contentIntent.send();
                handled = true;
                if (matching != null) recordAppOpen(matching);
            } catch (Exception ignored) {
                // Fall through to the launcher intent.
            }
        }

        if (!handled && matching != null) {
            openApp(matching);
            handled = true;
        }

        if (!handled) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    startActivity(launch);
                    handled = true;
                } catch (RuntimeException ignored) {
                    // Nothing else to open.
                }
            }
        }

        if (handled) {
            AgentNotificationListener.cancel(sbn.getKey());
            scheduleNotificationRefresh();
        }
    }

    private void refreshHomeFeed() {
        updateNowClock();
        refreshHomeCards();
        refreshWorkIndicator();
        updateSystemGestureExclusion();
    }

    private void refreshWorkIndicator() {
        int working = 0;
        int waiting = 0;
        for (AgentTask task : tasks) {
            if (task.controller == null) continue;
            if (task.controller.isWorking()) working++;
            else if (task.controller.isWaitingForUser()) waiting++;
        }
        if (homeWorkGroup == null || homeWorkText == null) return;
        if (working + waiting == 0) {
            homeWorkGroup.setVisibility(View.GONE);
            stopWorkPulse();
            return;
        }
        homeWorkGroup.setVisibility(View.VISIBLE);
        StringBuilder label = new StringBuilder();
        if (working > 0) label.append(working).append(" WORKING");
        if (waiting > 0) {
            if (label.length() > 0) label.append(" · ");
            label.append(waiting).append(" WAITING");
        }
        homeWorkText.setText(label.toString());
        homeWorkText.setTextColor(getColor(working > 0 ? R.color.ink_soft : R.color.accent));
        if (working > 0) startWorkPulse();
        else stopWorkPulse();
    }

    private void startWorkPulse() {
        if (homeWorkDot == null) return;
        if (workPulse == null) {
            workPulse = android.animation.ValueAnimator.ofFloat(1f, 0.25f);
            workPulse.setDuration(700L);
            workPulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            workPulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            workPulse.addUpdateListener(
                    animation -> homeWorkDot.setAlpha((float) animation.getAnimatedValue()));
        }
        if (!workPulse.isStarted()) workPulse.start();
    }

    private void stopWorkPulse() {
        if (workPulse != null) workPulse.cancel();
        if (homeWorkDot != null) homeWorkDot.setAlpha(1f);
    }

    private void showWorkingTasks() {
        List<AgentTask> active = new ArrayList<>();
        for (AgentTask task : tasks) {
            if (task.controller != null
                    && (task.controller.isWorking() || task.controller.isWaitingForUser())) {
                active.add(task);
            }
        }
        if (active.isEmpty()) return;
        String[] labels = new String[active.size()];
        for (int i = 0; i < active.size(); i++) {
            AgentTask task = active.get(i);
            labels[i] = task.title + (task.controller.isWaitingForUser()
                    ? "  ·  WAITING" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("WORKING")
                .setItems(labels, (dialog, which) -> openTask(active.get(which)))
                .setNegativeButton("CLOSE", null)
                .show();
    }

    private void styleFeatured(AgentTask task, int index) {
        String title = task.title == null ? "" : task.title.trim();
        task.row.setPadding(0, 0, 0, 0);
        task.titleView.setVisibility(View.VISIBLE);
        task.titleView.setSingleLine(true);
        task.titleView.setMaxLines(1);
        task.titleView.setEllipsize(TextUtils.TruncateAt.END);
        task.titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
        task.titleView.setTypeface(Fonts.bold());
        task.titleView.setTextColor(getColor(R.color.ink));
        task.titleView.setIncludeFontPadding(false);
        task.titleView.setGravity(Gravity.TOP | Gravity.START);
        task.titleView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        task.titleView.setPadding(0, 0, 0, 0);
        task.titleView.setText(title);
        task.excerptView.setVisibility(View.GONE);
        // The home only carries the conversation title; the full Markdown
        // thread and the input live in the agent page opened from here.
        task.row.setOnClickListener(view -> openTask(task));
        task.row.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                openTask(task);
            }
            return true;
        });
    }
    private void styleCompact(AgentTask task, int index) {
        task.row.setPadding(0, dp(5), 0, dp(5));
        styleTaskTitle(task.titleView, index, task.title, 16f);
        task.excerptView.setVisibility(View.GONE);
    }

    private void styleTaskTitle(TextView view, int index, String title, float size) {
        view.setTextSize(size);
        SpannableStringBuilder builder = new SpannableStringBuilder();
        String number = String.format(Locale.ENGLISH, "%02d", index);
        int start = builder.length();
        builder.append(number);
        builder.setSpan(new RelativeSizeSpan(size >= 24f ? 0.42f : 0.72f),
                start, builder.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.setSpan(new ForegroundColorSpan(getColor(R.color.muted)),
                start, builder.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.setSpan(new TypefaceSpan(Fonts.bold()),
                start, builder.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.append("   ").append(title);
        view.setText(builder);
    }

    /**
     * Prepares the index as the upward swipe begins. The sheet itself follows
     * the finger inside {@link SearchOverlayLayout} and settles open on release.
     */
    private void openAppSearch() {
        if (root == null || root.getProgress() > 0.01f) return;
        appIndexLeftHanded = false;
        applyAppIndexHandedness(false);
        prepareAppIndex();
        resultsList.scrollToPosition(0);
        if (alphabetRail != null) alphabetRail.setAlpha(0f);
    }

    /** The full app list may only be pulled up from the two app rows. */
    private boolean isOverHomeAppRows(float startX, float startY) {
        if (homeAppRows == null || homeAppRows.getVisibility() != View.VISIBLE
                || root == null) {
            return false;
        }
        int[] rootLocation = new int[2];
        int[] rowsLocation = new int[2];
        root.getLocationOnScreen(rootLocation);
        homeAppRows.getLocationOnScreen(rowsLocation);
        float screenX = rootLocation[0] + startX;
        float screenY = rootLocation[1] + startY;
        return screenX >= rowsLocation[0]
                && screenX <= rowsLocation[0] + homeAppRows.getWidth()
                && screenY >= rowsLocation[1]
                && screenY <= rowsLocation[1] + homeAppRows.getHeight();
    }

    private static float dragProgress(float dy, float homeY, float targetY) {
        float travel = Math.max(1f, Math.abs(homeY - targetY));
        return Math.max(0f, Math.min(1f, -dy / travel));
    }

    private void beginWishDrag() {
        if (composing || perceiving || wishClosing || perceiveClosing || toolsOpen || openTask != null
                || root == null || root.getProgress() > 0.01f) {
            return;
        }
        composing = true;
        updateSystemGestureExclusion();
        wishDragging = true;
        wishDragReady = false;
        wishDragDy = 0f;
        wishDragProgress = 0f;
        wishDragEndOpen = null;
        wishDragView = null;
        wishDragGhost = null;
        registerTaskBackCallback();
        haltHomeRows();
        composeInput.setText("");
        resetComposeField();
        composeHero.setVisibility(View.INVISIBLE);
        composeLayer.setVisibility(View.VISIBLE);
        composeLayer.setAlpha(0f);
        setAlpha(homePosterTitle, 0f);
        resetHomeExitTransforms();
        composeLayer.post(() -> {
            if (!composing) return;
            if (homeWishRow == null || transitionLayer == null || composeHero == null) {
                wishDragReady = true;
                endWishDrag(false);
                return;
            }
            int[] layerLocation = new int[2];
            int[] heroLocation = new int[2];
            int[] rowLocation = new int[2];
            transitionLayer.getLocationOnScreen(layerLocation);
            composeHero.getLocationOnScreen(heroLocation);
            homeWishRow.getLocationOnScreen(rowLocation);
            int rowWidth = homeWishRow.getWidth();
            int rowHeight = homeWishRow.getHeight();
            if (rowWidth <= 0 || rowHeight <= 0) {
                wishDragReady = true;
                endWishDrag(false);
                return;
            }
            float heroX = heroLocation[0] - layerLocation[0]
                    + composeHero.getWidth() / 2f;
            float heroY = heroLocation[1] - layerLocation[1]
                    + composeHero.getHeight() / 2f;
            float scale = composeHero.getTextSize()
                    / Math.max(1f, firstTextSize(homeWishRow));

            wishDragBitmap = android.graphics.Bitmap.createBitmap(
                    rowWidth, rowHeight, android.graphics.Bitmap.Config.ARGB_8888);
            homeWishRow.draw(new android.graphics.Canvas(wishDragBitmap));
            ImageView ghost = new ImageView(this);
            ghost.setImageBitmap(wishDragBitmap);
            ghost.setScaleType(ImageView.ScaleType.FIT_XY);
            transitionLayer.setVisibility(View.VISIBLE);
            transitionLayer.addView(ghost, new FrameLayout.LayoutParams(rowWidth, rowHeight));
            ghost.setX(rowLocation[0] - layerLocation[0]);
            ghost.setY(rowLocation[1] - layerLocation[1]);
            ghost.setPivotX(rowWidth / 2f);
            ghost.setPivotY(rowHeight / 2f);
            wishDragGhost = ghost;
            wishDragView = ghost;
            homeWishRow.setAlpha(0f);

            wishRowOpenScale = scale;
            wishDragHomeX = ghost.getX();
            wishDragHomeY = ghost.getY();
            wishDragTargetX = heroX - rowWidth / 2f;
            wishDragTargetY = heroY - rowHeight / 2f;
            wishDragTargetScale = scale;
            wishDragReady = true;
            applyWishDrag(dragProgress(wishDragDy, wishDragHomeY, wishDragTargetY));
            if (wishDragEndOpen != null) {
                boolean open = wishDragEndOpen;
                wishDragEndOpen = null;
                handoffWishDragToReal();
                settleWishDrag(open);
            }
        });
    }

    private void dragWish(float dy) {
        if (!wishDragging) return;
        wishDragDy = dy;
        if (!wishDragReady) return;
        applyWishDrag(dragProgress(dy, wishDragHomeY, wishDragTargetY));
    }

    private void applyWishDrag(float progress) {
        wishDragProgress = Math.max(0f, Math.min(1f, progress));
        if (!wishDragReady || wishDragView == null) return;
        if (composeLayer != null) composeLayer.setAlpha(wishDragProgress);
        wishDragView.setX(wishDragHomeX
                + (wishDragTargetX - wishDragHomeX) * wishDragProgress);
        wishDragView.setY(wishDragHomeY
                + (wishDragTargetY - wishDragHomeY) * wishDragProgress);
        // The row reaches full size while the finger is still moving, so it
        // never reaches the header first and then grows on its own.
        float scaleProgress = Math.min(1f, wishDragProgress * 1.35f);
        float scale = 1f + (wishDragTargetScale - 1f) * scaleProgress;
        wishDragView.setScaleX(scale);
        wishDragView.setScaleY(scale);
    }

    private void handoffWishDragToReal() {
        if (wishDragGhost == null || homeWishRow == null) return;
        float x = wishDragGhost.getX();
        float y = wishDragGhost.getY();
        float scale = wishDragGhost.getScaleX();
        liftRow(homeWishRow, true);
        homeWishRow.setAlpha(1f);
        homeWishRow.setX(x);
        homeWishRow.setY(y);
        homeWishRow.setScaleX(scale);
        homeWishRow.setScaleY(scale);
        homeWishRow.setRotation(0f);
        transitionLayer.removeView(wishDragGhost);
        wishDragGhost = null;
        if (wishDragBitmap != null) {
            wishDragBitmap.recycle();
            wishDragBitmap = null;
        }
        wishDragView = homeWishRow;
    }

    private void endWishDrag(boolean flingUp) {
        if (!wishDragging) return;
        wishDragging = false;
        boolean open = flingUp || wishDragProgress > 0.3f;
        if (!wishDragReady) {
            wishDragEndOpen = open;
            return;
        }
        // Move the real row only after this touch has fully ended.
        homeWishRow.post(() -> {
            if (!composing) return;
            handoffWishDragToReal();
            settleWishDrag(open);
        });
    }

    private void settleWishDrag(boolean open) {
        if (wishDragAnimator != null) wishDragAnimator.cancel();
        float target = open ? 1f : 0f;
        wishDragAnimator = ValueAnimator.ofFloat(wishDragProgress, target);
        wishDragAnimator.setDuration(240L);
        wishDragAnimator.setInterpolator(new DecelerateInterpolator());
        wishDragAnimator.addUpdateListener(animation ->
                applyWishDrag((float) animation.getAnimatedValue()));
        wishDragAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (open) finishWishDragOpen(); else cancelWishDrag();
            }
        });
        wishDragAnimator.start();
    }

    private void finishWishDragOpen() {
        if (!composing) return;
        composeLayer.setAlpha(1f);
        startWishExit();
        composeInput.requestFocus();
        showKeyboard(composeInput);
        startWishTicker();
    }

    private void cancelWishDrag() {
        composing = false;
        updateSystemGestureExclusion();
        wishDragging = false;
        wishDragReady = false;
        wishDragEndOpen = null;
        unregisterTaskBackCallback();
        stopWishTicker();
        if (wishDragGhost != null) {
            if (transitionLayer != null) transitionLayer.removeView(wishDragGhost);
            wishDragGhost = null;
        }
        if (wishDragBitmap != null) {
            wishDragBitmap.recycle();
            wishDragBitmap = null;
        }
        if (homeWishRow != null) homeWishRow.setAlpha(1f);
        if (wishRowInHeader) dropRow(homeWishRow, true);
        composeLayer.animate().cancel();
        composeLayer.setVisibility(View.GONE);
        composeLayer.setAlpha(1f);
        composeInput.setText("");
        resetComposeField();
        setAlpha(homePosterTitle, 1f);
        wishDragView = null;
    }

    private void beginPerceiveDrag() {
        if (composing || perceiving || wishClosing || perceiveClosing || toolsOpen || openTask != null
                || root == null || root.getProgress() > 0.01f) {
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            beginPerceiveFlow(null);
            return;
        }
        perceiving = true;
        updateSystemGestureExclusion();
        perceiveDragging = true;
        perceiveDragReady = false;
        perceiveDragDy = 0f;
        perceiveDragProgress = 0f;
        perceiveDragEndOpen = null;
        perceiveDragView = null;
        perceiveDragGhost = null;
        registerTaskBackCallback();
        haltHomeRows();
        resetPerceiveField();
        preparePerceiveContentEntrance();
        perceiveLayer.setVisibility(View.VISIBLE);
        perceiveLayer.setAlpha(0f);
        setAlpha(homePosterTitle, 0f);
        resetHomeExitTransforms();
        perceiveLayer.post(() -> {
            if (!perceiving) return;
            if (homePerceiveRow == null || transitionLayer == null || perceiveMasthead == null) {
                perceiveDragReady = true;
                endPerceiveDrag(false);
                return;
            }
            int[] layerLocation = new int[2];
            int[] mastheadLocation = new int[2];
            int[] rowLocation = new int[2];
            transitionLayer.getLocationOnScreen(layerLocation);
            perceiveMasthead.getLocationOnScreen(mastheadLocation);
            homePerceiveRow.getLocationOnScreen(rowLocation);
            int rowWidth = homePerceiveRow.getWidth();
            int rowHeight = homePerceiveRow.getHeight();
            if (rowWidth <= 0 || rowHeight <= 0) {
                perceiveDragReady = true;
                endPerceiveDrag(false);
                return;
            }
            float scale = perceiveMasthead.getMastheadTextSize()
                    / Math.max(1f, firstTextSize(homePerceiveRow));
            int layerHeight = perceiveLayer.getHeight();
            if (layerHeight <= 0) {
                perceiveDragReady = true;
                endPerceiveDrag(false);
                return;
            }
            float targetWidth = layerHeight / Math.max(0.1f, scale);
            int[] pageLocation = new int[2];
            perceiveLayer.getLocationOnScreen(pageLocation);
            float mastheadCenterX = mastheadLocation[0] - layerLocation[0]
                    + perceiveMasthead.getWidth() / 2f;
            float pageCenterY = pageLocation[1] - layerLocation[1] + layerHeight / 2f;
            float homeCenterX = rowLocation[0] - layerLocation[0] + rowWidth / 2f;
            float homeY = rowLocation[1] - layerLocation[1];

            // Snapshot the row at its full open length now, so the extra width
            // is already waiting off-screen when the rotation starts.
            int originalLeft = homePerceiveRow.getLeft();
            int originalTop = homePerceiveRow.getTop();
            int originalRight = homePerceiveRow.getRight();
            int originalBottom = homePerceiveRow.getBottom();
            ViewGroup.LayoutParams homeParams = homePerceiveRow.getLayoutParams();
            int originalWidthParam = homeParams.width;
            int originalHeightParam = homeParams.height;
            homeParams.width = Math.round(targetWidth);
            homeParams.height = rowHeight;
            homePerceiveRow.setLayoutParams(homeParams);
            homePerceiveRow.measure(
                    View.MeasureSpec.makeMeasureSpec(Math.round(targetWidth),
                            View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(rowHeight,
                            View.MeasureSpec.EXACTLY));
            homePerceiveRow.layout(0, 0, Math.round(targetWidth), rowHeight);
            perceiveDragBitmap = android.graphics.Bitmap.createBitmap(
                    Math.round(targetWidth), rowHeight,
                    android.graphics.Bitmap.Config.ARGB_8888);
            homePerceiveRow.draw(new android.graphics.Canvas(perceiveDragBitmap));
            homeParams.width = originalWidthParam;
            homeParams.height = originalHeightParam;
            homePerceiveRow.setLayoutParams(homeParams);
            homePerceiveRow.measure(
                    View.MeasureSpec.makeMeasureSpec(rowWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(rowHeight, View.MeasureSpec.EXACTLY));
            homePerceiveRow.layout(originalLeft, originalTop, originalRight, originalBottom);

            ImageView ghost = new ImageView(this);
            ghost.setImageBitmap(perceiveDragBitmap);
            ghost.setScaleType(ImageView.ScaleType.FIT_XY);
            transitionLayer.setVisibility(View.VISIBLE);
            transitionLayer.addView(ghost,
                    new FrameLayout.LayoutParams(Math.round(targetWidth), rowHeight));
            ghost.setX(homeCenterX - targetWidth / 2f);
            ghost.setY(homeY);
            ghost.setPivotX(targetWidth / 2f);
            ghost.setPivotY(rowHeight / 2f);
            perceiveDragGhost = ghost;
            perceiveDragView = ghost;
            homePerceiveRow.setAlpha(0f);
            perceiveMasthead.setVisibility(View.INVISIBLE);

            perceiveRowOpenScale = scale;
            perceiveDragHomeX = ghost.getX();
            perceiveDragHomeY = ghost.getY();
            perceiveDragTargetX = mastheadCenterX - targetWidth / 2f;
            perceiveDragTargetY = pageCenterY - rowHeight / 2f;
            perceiveDragTargetScale = scale;
            perceiveDragTargetWidth = targetWidth;
            perceiveDragReady = true;
            applyPerceiveDrag(dragProgress(perceiveDragDy,
                    perceiveDragHomeY, perceiveDragTargetY));
            if (perceiveDragEndOpen != null) {
                boolean open = perceiveDragEndOpen;
                perceiveDragEndOpen = null;
                handoffPerceiveDragToReal();
                settlePerceiveDrag(open);
            }
        });
    }

    private void dragPerceive(float dy) {
        if (!perceiveDragging) return;
        perceiveDragDy = dy;
        if (!perceiveDragReady) return;
        applyPerceiveDrag(dragProgress(dy, perceiveDragHomeY,
                perceiveDragTargetY));
    }

    private void applyPerceiveDrag(float progress) {
        perceiveDragProgress = Math.max(0f, Math.min(1f, progress));
        if (!perceiveDragReady || perceiveDragView == null) return;
        if (perceiveLayer != null) perceiveLayer.setAlpha(perceiveDragProgress);
        perceiveDragView.setX(perceiveDragHomeX
                + (perceiveDragTargetX - perceiveDragHomeX) * perceiveDragProgress);
        perceiveDragView.setY(perceiveDragHomeY
                + (perceiveDragTargetY - perceiveDragHomeY) * perceiveDragProgress);
        perceiveDragView.setRotation(-90f * perceiveDragProgress);
        float scale = 1f + (perceiveDragTargetScale - 1f) * perceiveDragProgress;
        perceiveDragView.setScaleX(scale);
        perceiveDragView.setScaleY(scale);
    }

    private void handoffPerceiveDragToReal() {
        if (perceiveDragGhost == null || homePerceiveRow == null) return;
        float x = perceiveDragGhost.getX();
        float y = perceiveDragGhost.getY();
        float scale = perceiveDragGhost.getScaleX();
        float rotation = perceiveDragGhost.getRotation();
        liftRow(homePerceiveRow, false);
        int targetWidth = Math.round(perceiveDragTargetWidth);
        int rowHeight = homePerceiveRow.getHeight();
        ViewGroup.LayoutParams params = homePerceiveRow.getLayoutParams();
        params.width = targetWidth;
        params.height = rowHeight;
        homePerceiveRow.setLayoutParams(params);
        homePerceiveRow.setPivotX(perceiveDragTargetWidth / 2f);
        homePerceiveRow.setPivotY(rowHeight / 2f);
        homePerceiveRow.setAlpha(1f);
        homePerceiveRow.setX(x);
        homePerceiveRow.setY(y);
        homePerceiveRow.setScaleX(scale);
        homePerceiveRow.setScaleY(scale);
        homePerceiveRow.setRotation(rotation);
        transitionLayer.removeView(perceiveDragGhost);
        perceiveDragGhost = null;
        if (perceiveDragBitmap != null) {
            perceiveDragBitmap.recycle();
            perceiveDragBitmap = null;
        }
        perceiveDragView = homePerceiveRow;
    }

    private void endPerceiveDrag(boolean flingUp) {
        if (!perceiveDragging) return;
        perceiveDragging = false;
        boolean open = flingUp || perceiveDragProgress > 0.3f;
        if (!perceiveDragReady) {
            perceiveDragEndOpen = open;
            return;
        }
        // Move the real row only after this touch has fully ended.
        homePerceiveRow.post(() -> {
            if (!perceiving) return;
            handoffPerceiveDragToReal();
            settlePerceiveDrag(open);
        });
    }

    private void settlePerceiveDrag(boolean open) {
        if (perceiveDragAnimator != null) perceiveDragAnimator.cancel();
        float target = open ? 1f : 0f;
        perceiveDragAnimator = ValueAnimator.ofFloat(perceiveDragProgress, target);
        perceiveDragAnimator.setDuration(240L);
        perceiveDragAnimator.setInterpolator(new DecelerateInterpolator());
        perceiveDragAnimator.addUpdateListener(animation ->
                applyPerceiveDrag((float) animation.getAnimatedValue()));
        perceiveDragAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (open) finishPerceiveDragOpen(); else cancelPerceiveDrag();
            }
        });
        perceiveDragAnimator.start();
    }

    /** Stretches the opened masthead ticker over the whole page height. */
    private void expandPerceiveMasthead() {
        if (homePerceiveRow == null || perceiveLayer == null || perceiveMasthead == null) {
            return;
        }
        int layerHeight = perceiveLayer.getHeight();
        if (layerHeight <= 0) return;
        float scale = perceiveMasthead.getMastheadTextSize()
                / Math.max(1f, firstTextSize(homePerceiveRow));
        float targetWidth = layerHeight / Math.max(0.1f, scale);
        int[] pageLocation = new int[2];
        int[] mastheadLocation = new int[2];
        perceiveLayer.getLocationOnScreen(pageLocation);
        perceiveMasthead.getLocationOnScreen(mastheadLocation);
        float centerX = mastheadLocation[0] + perceiveMasthead.getWidth() / 2f;
        float centerY = pageLocation[1] + layerHeight / 2f;
        int rowHeight = homePerceiveRow.getHeight();

        ViewGroup.LayoutParams params = homePerceiveRow.getLayoutParams();
        params.width = Math.round(targetWidth);
        params.height = rowHeight;
        homePerceiveRow.setLayoutParams(params);
        homePerceiveRow.setPivotX(targetWidth / 2f);
        homePerceiveRow.setPivotY(rowHeight / 2f);
        homePerceiveRow.animate()
                .x(centerX - targetWidth / 2f)
                .y(centerY - rowHeight / 2f)
                .rotation(-90f)
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(200L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private void finishPerceiveDragOpen() {
        if (!perceiving) return;
        perceiveLayer.setAlpha(1f);
        homeContent.setVisibility(View.GONE);
        startPerceiveCamera();
        startPerceiveContentEntrance();
        startPerceiveTicker();
        mainHandler.postDelayed(() -> {
            if (!perceiving || perceiveInput == null) return;
            perceiveInput.requestFocus();
            showKeyboard(perceiveInput);
        }, 440L);
    }

    private void cancelPerceiveDrag() {
        perceiving = false;
        updateSystemGestureExclusion();
        perceiveDragging = false;
        perceiveDragReady = false;
        perceiveDragEndOpen = null;
        unregisterTaskBackCallback();
        stopPerceiveTicker();
        if (perceiveDragGhost != null) {
            if (transitionLayer != null) transitionLayer.removeView(perceiveDragGhost);
            perceiveDragGhost = null;
        }
        if (perceiveDragBitmap != null) {
            perceiveDragBitmap.recycle();
            perceiveDragBitmap = null;
        }
        if (homePerceiveRow != null) homePerceiveRow.setAlpha(1f);
        if (perceiveRowInMasthead) dropRow(homePerceiveRow, false);
        perceiveLayer.animate().cancel();
        perceiveLayer.setVisibility(View.GONE);
        resetPerceiveField();
        setAlpha(homePosterTitle, 1f);
        perceiveDragView = null;
    }

    private void openWishFlow(View source) {
        if (composing || perceiving || wishClosing || perceiveClosing || toolsOpen || openTask != null
                || root == null || root.getProgress() > 0.01f) {
            return;
        }
        composing = true;
        perceiveFromCompose = false;
        updateSystemGestureExclusion();
        registerTaskBackCallback();
        haltHomeRows();
        composeInput.setText("");
        if (pendingComposeText != null) {
            String draft = pendingComposeText;
            pendingComposeText = null;
            composeInput.setText(draft);
            composeInput.setSelection(draft.length());
        }
        resetComposeField();
        composeHero.setVisibility(View.VISIBLE);
        homeContent.setVisibility(View.GONE);
        homeContent.setAlpha(1f);
        setAlpha(homePosterTitle, 0f);
        resetHomeExitTransforms();
        composeLayer.animate().cancel();
        composeLayer.setVisibility(View.VISIBLE);
        composeLayer.setAlpha(1f);
        composeLayer.setTranslationY(0f);
        composeInput.requestFocus();
        composeInput.post(() -> {
            if (composing) showKeyboard(composeInput);
        });
    }

    private float sp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                getResources().getDisplayMetrics());
    }

    private float firstTextSize(RecyclerView row) {
        TextView text = firstTextChild(row);
        return text == null ? sp(45f) : text.getTextSize();
    }

    /**
     * Moves the real ticker row into the transition layer, leaving a spacer
     * behind so the home layout does not jump. The row itself becomes the
     * open-state header, and can keep scrolling there.
     */
    private void liftRow(RecyclerView row, boolean wishRow) {
        if (row == null || transitionLayer == null || row.getParent() == null) return;
        row.animate().cancel();
        ViewGroup parent = (ViewGroup) row.getParent();
        int index = parent.indexOfChild(row);
        ViewGroup.LayoutParams params = row.getLayoutParams();
        int width = row.getWidth();
        int height = row.getHeight();
        if (width <= 0 || height <= 0) return;
        int[] rowLocation = new int[2];
        int[] layerLocation = new int[2];
        row.getLocationOnScreen(rowLocation);
        transitionLayer.getLocationOnScreen(layerLocation);

        View placeholder = new View(this);
        placeholder.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height));
        parent.addView(placeholder, index);
        parent.removeView(row);

        transitionLayer.setVisibility(View.VISIBLE);
        transitionLayer.addView(row, new FrameLayout.LayoutParams(width, height));
        row.setTranslationX(0f);
        row.setTranslationY(0f);
        row.setX(rowLocation[0] - layerLocation[0]);
        row.setY(rowLocation[1] - layerLocation[1]);
        row.setPivotX(width / 2f);
        row.setPivotY(height / 2f);
        row.setScaleX(1f);
        row.setScaleY(1f);
        row.setRotation(0f);
        row.setAlpha(1f);

        if (wishRow) {
            wishRowInHeader = true;
            wishRowParent = parent;
            wishRowIndex = index;
            wishRowParams = params;
            wishRowPlaceholder = placeholder;
        } else {
            perceiveRowInMasthead = true;
            perceiveRowParent = parent;
            perceiveRowIndex = index;
            perceiveRowParams = params;
            perceiveRowPlaceholder = placeholder;
        }
    }

    /** Puts the ticker row back exactly where its spacer sits. */
    private void dropRow(RecyclerView row, boolean wishRow) {
        if (row == null) return;
        if (transitionLayer != null) transitionLayer.removeView(row);
        ViewGroup parent = wishRow ? wishRowParent : perceiveRowParent;
        View placeholder = wishRow ? wishRowPlaceholder : perceiveRowPlaceholder;
        int index = wishRow ? wishRowIndex : perceiveRowIndex;
        ViewGroup.LayoutParams params = wishRow ? wishRowParams : perceiveRowParams;
        if (parent != null && placeholder != null) {
            parent.removeView(placeholder);
            parent.addView(row, Math.max(0, Math.min(index, parent.getChildCount())), params);
        }
        row.setTranslationX(0f);
        row.setTranslationY(0f);
        row.setScaleX(1f);
        row.setScaleY(1f);
        row.setRotation(0f);
        row.setAlpha(1f);
        if (transitionLayer != null && transitionLayer.getChildCount() == 0) {
            transitionLayer.setVisibility(View.GONE);
        }
        if (wishRow) {
            wishRowInHeader = false;
            wishRowParent = null;
            wishRowPlaceholder = null;
            wishRowParams = null;
        } else {
            perceiveRowInMasthead = false;
            perceiveRowParent = null;
            perceiveRowPlaceholder = null;
            perceiveRowParams = null;
        }
    }

    private void startWishTicker() {
        mainHandler.removeCallbacks(wishTickerRunnable);
        mainHandler.post(wishTickerRunnable);
    }

    private void stopWishTicker() {
        mainHandler.removeCallbacks(wishTickerRunnable);
    }

    private void startPerceiveTicker() {
        mainHandler.removeCallbacks(perceiveTickerRunnable);
        mainHandler.post(perceiveTickerRunnable);
    }

    private void stopPerceiveTicker() {
        mainHandler.removeCallbacks(perceiveTickerRunnable);
    }

    private void startWishLift(View source) {
        if (!composing) return;
        if (homeWishRow == null || transitionLayer == null || composeHero == null) {
            startWishExit();
            composeLayer.postDelayed(() -> {
                if (!composing) return;
                composeLayer.setAlpha(1f);
                composeInput.requestFocus();
                showKeyboard(composeInput);
            }, 500L);
            return;
        }

        int[] layerLocation = new int[2];
        int[] heroLocation = new int[2];
        transitionLayer.getLocationOnScreen(layerLocation);
        composeHero.getLocationOnScreen(heroLocation);
        int rowWidth = homeWishRow.getWidth();
        int rowHeight = homeWishRow.getHeight();
        if (rowWidth <= 0 || rowHeight <= 0) {
            startWishExit();
            return;
        }

        float heroX = heroLocation[0] - layerLocation[0]
                + composeHero.getWidth() / 2f;
        float heroY = heroLocation[1] - layerLocation[1]
                + composeHero.getHeight() / 2f;
        float scale = composeHero.getTextSize()
                / Math.max(1f, firstTextSize(homeWishRow));

        // The whole ticker row rises as one piece and stays as the header.
        liftRow(homeWishRow, true);
        wishRowOpenScale = scale;
        // The page fades in with the row, not after it, so the header and the
        // page read as one continuous move.
        composeLayer.animate().cancel();
        composeLayer.animate()
                .alpha(1f)
                .setDuration(520L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        // Wait for the row to be laid out at its home position before moving
        // it; otherwise the first frame can snap to the header.
        homeWishRow.post(() -> {
            if (!composing) return;
            homeWishRow.animate()
                    .x(heroX - rowWidth / 2f)
                    .y(heroY - rowHeight / 2f)
                    .scaleX(scale)
                    .scaleY(scale)
                    .setDuration(520L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        });
        startWishExit();

        homeWishRow.postDelayed(() -> {
            if (!composing) return;
            composeLayer.setAlpha(1f);
            composeInput.requestFocus();
            showKeyboard(composeInput);
            startWishTicker();
        }, 540L);
    }

    private void startWishExit() {
        startHomeExit();
        homeContent.postDelayed(() -> {
            if (!composing) return;
            homeContent.setVisibility(View.GONE);
            composeLayer.setAlpha(1f);
        }, 500L);
    }

    private void startHomeExit() {
        if (homeContent == null || root == null) return;
        int[] rootLocation = new int[2];
        root.getLocationOnScreen(rootLocation);
        float over = dp(24);

        exitElement(homePosterTitle, EXIT_UP, 0L, 280L, rootLocation, over);
        exitElement(weatherVertical, EXIT_UP, 0L, 280L, rootLocation, over);
        exitElement(posterNotifications, EXIT_LEFT, 50L, 280L, rootLocation, over);
        if (!wishRowInHeader) exitRow(homeWishRow, true, 70L, 320L, over);
        exitElement(homeTaskList, EXIT_LEFT, 90L, 300L, rootLocation, over);
        if (!perceiveRowInMasthead) exitRow(homePerceiveRow, false, 110L, 340L, over);
        exitRow(homeAppRows, true, 150L, 340L, over);
    }

    private void exitElement(View view, int direction, long delay, long duration,
                             int[] rootLocation, float over) {
        if (!isVisible(view)) return;
        float[] offset = exitOffset(view, direction, rootLocation, over);
        translateOut(view, offset[0], offset[1], delay, duration);
    }

    private void enterRow(View row, boolean fromLeft, long delay, long duration, float over) {
        if (row == null || root == null) return;
        row.animate().cancel();
        float distance = Math.max(row.getWidth(), root.getWidth());
        float start = (fromLeft ? -1f : 1f) * (distance + over);
        row.setTranslationX(start);
        row.setTranslationY(0f);
        row.setAlpha(1f);
        row.animate()
                .translationX(0f)
                .setStartDelay(delay)
                .setDuration(duration)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private void exitRow(View row, boolean toLeft, long delay, long duration, float over) {
        if (row == null || root == null) return;
        row.animate().cancel();
        float distance = Math.max(row.getWidth(), root.getWidth());
        float end = (toLeft ? -1f : 1f) * (distance + over);
        row.setTranslationX(0f);
        row.setTranslationY(0f);
        row.animate()
                .translationX(end)
                .setStartDelay(delay)
                .setDuration(duration)
                .setInterpolator(new AccelerateInterpolator(1.2f))
                .start();
    }

    private void parkRow(View row, boolean fromLeft, float over) {
        if (row == null || root == null) return;
        row.animate().cancel();
        float distance = Math.max(row.getWidth(), root.getWidth());
        row.setTranslationX((fromLeft ? -1f : 1f) * (distance + over));
        row.setTranslationY(0f);
    }

    private void enterElement(View view, int direction, long delay, long duration,
                              int[] rootLocation, float over) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        float[] offset = exitOffset(view, direction, rootLocation, over);
        view.animate().cancel();
        view.setTranslationX(offset[0]);
        view.setTranslationY(offset[1]);
        view.setAlpha(1f);
        view.animate()
                .translationX(0f)
                .translationY(0f)
                .setStartDelay(delay)
                .setDuration(duration)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private float[] exitOffset(View view, int direction, int[] rootLocation, float over) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        float left = location[0] - rootLocation[0];
        float top = location[1] - rootLocation[1];
        float tx = 0f;
        float ty = 0f;
        switch (direction) {
            case EXIT_UP:
                ty = -(top + view.getHeight() + over);
                break;
            case EXIT_DOWN:
                ty = root.getHeight() - top + over;
                break;
            case EXIT_LEFT:
                tx = -(left + view.getWidth() + over);
                break;
            case EXIT_RIGHT:
                tx = root.getWidth() - left + over;
                break;
        }
        return new float[]{tx, ty};
    }

    private static boolean isVisible(@Nullable View view) {
        return view != null && view.getVisibility() == View.VISIBLE && view.getHeight() > 0;
    }

    private static void translateOut(View view, float tx, float ty,
                                     long delay, long duration) {
        view.animate().cancel();
        view.setTranslationX(0f);
        view.setTranslationY(0f);
        view.animate()
                .translationX(tx)
                .translationY(ty)
                .setStartDelay(delay)
                .setDuration(duration)
                .setInterpolator(new AccelerateInterpolator(1.35f))
                .start();
    }

    private void resetHomeExitTransforms() {
        homeContent.animate().cancel();
        homeContent.setAlpha(1f);
        homeContent.setTranslationX(0f);
        homeContent.setTranslationY(0f);
        resetExitTransform(homePosterTitle);
        resetExitTransform(weatherVertical);
        resetExitTransform(posterNotifications);
        resetExitTransform(homeTaskList);
        resetExitTransform(homeWishRow);
        resetExitTransform(homePerceiveRow);
        resetExitTransform(homeAppRows);
    }

    private static void resetExitTransform(@Nullable View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setTranslationX(0f);
        view.setTranslationY(0f);
    }

    private void openCompose() {
        if (composing) return;
        composing = true;
        updateSystemGestureExclusion();
        haltHomeRows();
        composeInput.setText("");
        resetComposeField();
        fadeOut(homeContent, () -> {
            if (!composing) return;
            homeContent.setVisibility(View.GONE);
            composeLayer.setVisibility(View.VISIBLE);
            fadeIn(composeLayer);
            composeInput.requestFocus();
            composeInput.post(() -> {
                if (composing) showKeyboard(composeInput);
            });
        });
    }

    private void hideHomeForReturn() {
        setAlpha(homePosterTitle, 0f);
        setAlpha(weatherVertical, 0f);
        setAlpha(posterNotifications, 0f);
        setAlpha(homeTaskList, 0f);
        if (!wishRowInHeader) setAlpha(homeWishRow, 0f);
        if (!perceiveRowInMasthead) setAlpha(homePerceiveRow, 0f);
        setAlpha(homeAppRows, 0f);
    }

    private static void setAlpha(@Nullable View view, float alpha) {
        if (view != null) view.setAlpha(alpha);
    }

    private void closeCompose() {
        if (!composing || wishClosing) return;
        wishClosing = true;
        if (voiceInput != null) voiceInput.cancel();
        composing = false;
        perceiveFromCompose = false;
        updateSystemGestureExclusion();
        wishDragging = false;
        if (wishDragAnimator != null) {
            wishDragAnimator.cancel();
            wishDragAnimator = null;
        }
        stopWishTicker();
        unregisterTaskBackCallback();
        hideKeyboard(composeInput);
        composeInput.clearFocus();

        if (transitionLayer != null) {
            transitionLayer.animate().cancel();
            transitionLayer.setVisibility(View.GONE);
            transitionLayer.removeAllViews();
        }

        composeHero.setVisibility(View.INVISIBLE);
        composeLayer.animate().cancel();
        composeLayer.setVisibility(View.GONE);
        composeLayer.setAlpha(1f);
        composeLayer.setTranslationY(0f);
        composeInput.setText("");
        resetComposeField();
        showHomeInstant();
        wishClosing = false;
    }

    /** Restores every home element without a return transition. */
    private void showHomeInstant() {
        if (homeContent == null) return;
        homeContent.setVisibility(View.VISIBLE);
        homeContent.setAlpha(1f);
        homeContent.setTranslationX(0f);
        homeContent.setTranslationY(0f);
        resetHomeExitTransforms();
        setAlpha(homePosterTitle, 1f);
        setAlpha(weatherVertical, 1f);
        setAlpha(posterNotifications, 1f);
        setAlpha(homeTaskList, 1f);
        setAlpha(homeWishRow, 1f);
        setAlpha(homePerceiveRow, 1f);
        setAlpha(homeAppRows, 1f);
        positionHomeBody();
    }

    private void parkElement(View view, int direction, int[] rootLocation, float over) {
        if (!isVisible(view)) return;
        float[] offset = exitOffset(view, direction, rootLocation, over);
        view.animate().cancel();
        view.setTranslationX(offset[0]);
        view.setTranslationY(offset[1]);
    }

    private void returnWishRow() {
        if (homeWishRow == null || !wishRowInHeader) {
            if (homeWishRow != null) homeWishRow.setAlpha(1f);
            return;
        }
        stopWishTicker();
        View placeholder = wishRowPlaceholder;
        if (placeholder == null || transitionLayer == null) {
            dropRow(homeWishRow, true);
            return;
        }
        homeWishRow.animate().cancel();
        int[] location = new int[2];
        int[] layerLocation = new int[2];
        placeholder.getLocationOnScreen(location);
        transitionLayer.getLocationOnScreen(layerLocation);
        float targetX = location[0] - layerLocation[0] + placeholder.getWidth() / 2f;
        float targetY = location[1] - layerLocation[1] + placeholder.getHeight() / 2f;
        int rowWidth = homeWishRow.getWidth();
        int rowHeight = homeWishRow.getHeight();
        float openDelta = Math.max(0.001f, wishRowOpenScale - 1f);
        float progress = Math.max(0f, Math.min(1f,
                (homeWishRow.getScaleX() - 1f) / openDelta));
        long duration = 180L + Math.round(320L * progress);

        // The same ticker row that became the header travels back down,
        // starting from wherever the opening animation currently is.
        homeWishRow.animate()
                .x(targetX - rowWidth / 2f)
                .y(targetY - rowHeight / 2f)
                .scaleX(1f)
                .scaleY(1f)
                .rotation(0f)
                .setDuration(duration)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    dropRow(homeWishRow, true);
                    if (homeWishRow != null) homeWishRow.setAlpha(1f);
                })
                .start();
    }

    private TextView addTransitionText(CharSequence text, Typeface typeface,
                                       float textSizePx, float letterSpacing,
                                       float centerX, float centerY,
                                       float scale, float rotation, float alpha) {
        TextView clone = new TextView(this);
        clone.setText(text);
        clone.setTypeface(typeface);
        clone.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textSizePx);
        clone.setTextColor(getColor(R.color.ink));
        clone.setLetterSpacing(letterSpacing);
        clone.setIncludeFontPadding(false);
        clone.setGravity(Gravity.CENTER);
        clone.setSingleLine(true);
        clone.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int width = clone.getMeasuredWidth();
        int height = clone.getMeasuredHeight();
        transitionLayer.addView(clone, new FrameLayout.LayoutParams(width, height));
        clone.setX(centerX - width / 2f);
        clone.setY(centerY - height / 2f);
        clone.setPivotX(width / 2f);
        clone.setPivotY(height / 2f);
        clone.setScaleX(scale);
        clone.setScaleY(scale);
        clone.setRotation(rotation);
        clone.setAlpha(alpha);
        return clone;
    }

    private void animateTransitionText(TextView clone, float endCenterX,
                                       float endCenterY, float endScale,
                                       float endRotation, float endAlpha,
                                       long duration) {
        int width = clone.getMeasuredWidth();
        int height = clone.getMeasuredHeight();
        clone.animate()
                .x(endCenterX - width / 2f)
                .y(endCenterY - height / 2f)
                .scaleX(endScale)
                .scaleY(endScale)
                .rotation(endRotation)
                .alpha(endAlpha)
                .setDuration(duration)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private void resetComposeField() {
        composeInput.setText("");
        composeInput.clearFocus();
        if (composeTypeWatermark != null) {
            composeTypeWatermark.setVisibility(View.VISIBLE);
        }
        composeHero.setAlpha(1f);
        composeHero.setScaleX(1f);
        composeHero.setScaleY(1f);
        composeHero.setTranslationY(0f);
        composePanel.setTranslationY(0f);
        composePanel.setAlpha(1f);
        composePanel.setScaleX(1f);
        composePanel.setScaleY(1f);
    }

    private void submitCompose() {
        if (!composing || wishClosing) return;
        String text = composeInput.getText().toString().trim();
        if (text.isEmpty()) {
            closeCompose();
            return;
        }

        // Start the reply in the background, then return home with the normal
        // closing transition. The task is opened only when the user taps it.
        if (!sendToReferencedTask(text, null)) createTask(text);
        closeCompose();
    }

    /**
     * Continues the conversation behind a referenced report. Returns false
     * when there is no referenced conversation, so the caller starts a new.
     */
    private boolean sendToReferencedTask(String text, byte[] jpeg) {
        AgentTask task = referencedTask;
        if (task == null || task.controller == null) return false;
        if (task.controller.isWorking()) {
            Toast.makeText(this, "正在回复中，稍后再发", Toast.LENGTH_SHORT).show();
            return true;
        }
        ensureTaskRestored(task);
        if (jpeg != null && jpeg.length > 0) {
            task.controller.submitTextWithImage(text, jpeg);
        } else {
            task.controller.submitText(text);
        }
        persistThreads();
        clearReference();
        return true;
    }

    private void ensureTaskRestored(AgentTask task) {
        if (task == null || task.controller == null) return;
        if (task.messagesRestored || task.pendingMessages == null) return;
        task.messagesRestored = true;
        JSONArray messages = task.pendingMessages;
        task.pendingMessages = null;
        task.controller.restore(messages, task.pendingSession);
    }

    private void createImageTask(byte[] jpeg) {
        AgentTask target = referencedTask;
        if (sendToReferencedTask("I PERCEIVE.", jpeg)) {
            mainHandler.post(() -> {
                if (target != null && tasks.contains(target)) openTask(target);
            });
            return;
        }
        boolean usedReference = !referenceContext.isEmpty();
        AgentTask task = addTaskShell("I PERCEIVE.");
        tasks.add(task);
        task.controller.submitTextWithImage(withReference("I PERCEIVE."), jpeg);
        if (usedReference) clearReference();
        mainHandler.post(this::refreshHomeFeed);
        persistThreads();
        mainHandler.postDelayed(() -> {
            if (tasks.contains(task)) openTask(task);
        }, 160L);
    }

    static boolean startScreenshotTaskInBackground(String path) {
        MainActivity activity = currentActivity == null ? null : currentActivity.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        activity.mainHandler.post(() -> activity.createScreenshotTaskFromPath(path, false));
        return true;
    }

    private void createScreenshotTaskFromPath(String path, boolean open) {
        for (AgentTask task : tasks) {
            if (path.equals(task.screenshotPath)) {
                if (open) openTask(task);
                return;
            }
        }
        File file = new File(path);
        if (!file.isFile()) return;
        byte[] jpeg = screenshotJpeg(file);
        if (jpeg == null) return;
        String prompt = "用户刚截了一张图，图片已附上。先看图片，用 reply 简短说明你看到了什么、"
                + "可能想做什么；本轮只使用 reply 或 ask_question，不要调用其他工具，"
                + "不要直接操作其他 App，也不要重新截屏；不确定就用 ask_question 问用户下一步。";
        AgentTask task = addTaskShell("截图");
        task.screenshotPath = path;
        tasks.add(task);
        task.controller.submitTextWithImage(prompt, jpeg);
        mainHandler.post(this::refreshHomeFeed);
        persistThreads();
        if (open) {
            mainHandler.postDelayed(() -> {
                if (tasks.contains(task)) openTask(task);
            }, 160L);
        }
    }

    private void requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (preferences.getBoolean(PREF_NOTIFICATION_ASKED, false)) return;
        preferences.edit().putBoolean(PREF_NOTIFICATION_ASKED, true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                REQUEST_NOTIFICATION_PERMISSION);
    }

    private boolean handleScreenshotIntent(Intent intent) {
        if (intent == null) return false;
        String path = intent.getStringExtra(ScreenshotNotifier.EXTRA_SCREENSHOT_PATH);
        if (path == null || path.isEmpty()) return false;
        intent.removeExtra(ScreenshotNotifier.EXTRA_SCREENSHOT_PATH);
        File file = new File(path);
        if (!file.isFile()) return false;
        if (root != null && root.getProgress() > 0.01f) root.closeImmediately();
        if (composing) closeCompose();
        if (perceiving) closePerceive();
        if (toolsOpen) closeTools();
        if (miniAppOpen) closeMiniApp();
        if (openTask != null) closeTask();
        createScreenshotTaskFromPath(path, true);
        return true;
    }

    private byte[] screenshotJpeg(File file) {
        Bitmap bitmap = null;
        try {
            bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
            if (bitmap == null) return null;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) return null;
            return output.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    private AgentTask createTask(String text) {
        boolean usedReference = !referenceContext.isEmpty();
        AgentTask task = createTaskInternal(withReference(text));
        if (usedReference) clearReference();
        return task;
    }

    private String withReference(String text) {
        if (referenceContext.isEmpty()) return text;
        return "【引用上下文】\n" + referenceContext
                + "\n【引用结束】\n\n" + text;
    }

    private AgentTask createTaskInternal(String text) {
        AgentTask task = addTaskShell(taskTitle(text));
        tasks.add(task);
        task.controller.submitText(text);
        mainHandler.post(this::refreshHomeFeed);
        persistThreads();
        return task;
    }

    private AgentTask addTaskShell(String title) {
        View page = getLayoutInflater().inflate(R.layout.agent_page, agentPageHost, false);
        TextView headerTitle = page.findViewById(R.id.agent_header_title);
        headerTitle.setText(title);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        PressMotion.attach(row);

        TextView titleView = new TextView(this);
        titleView.setTypeface(taskTitleTypeface());
        titleView.setTextColor(getColor(R.color.ink));
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView excerptView = new TextView(this);
        excerptView.setTextSize(14f);
        excerptView.setTextColor(getColor(R.color.ink_soft));
        excerptView.setLineSpacing(0f, 1.4f);
        excerptView.setJustificationMode(android.text.Layout.JUSTIFICATION_MODE_INTER_WORD);
        excerptView.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY);
        excerptView.setMaxLines(5);
        excerptView.setEllipsize(TextUtils.TruncateAt.END);
        excerptView.setPadding(0, dp(4), 0, 0);
        excerptView.setVisibility(View.GONE);
        row.addView(excerptView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        AgentTask task = new AgentTask(title, page, row, titleView, excerptView);
        task.controller = new AgentChatController(this, page, agentHost,
                () -> removeTask(task), this::closeTask,
                content -> updateTaskExcerpt(task, content), this::persistThreads);
        task.controller.setOnWorkStateChanged(
                () -> mainHandler.post(this::refreshWorkIndicator));
        page.findViewById(R.id.agent_back).setOnClickListener(view -> closeTask());
        page.setVisibility(View.GONE);
        agentPageHost.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        row.setOnClickListener(view -> openTask(task));
        return task;
    }

    private void updateTaskExcerpt(AgentTask task, String content) {
        task.markdown = content == null ? "" : content;
        task.excerpt = RichText.excerpt(content, 2400);
        if (tasks.contains(task)) {
            persistThreads();
        }
    }

    private void restoreThreads() {
        if (threadStore == null) return;
        try {
            appLoader.execute(() -> {
                JSONArray saved = threadStore.load();
                if (saved == null || saved.length() == 0) return;
                mainHandler.post(() -> restoreThreadBatch(saved, 0));
            });
        } catch (RuntimeException ignored) {
        }
    }

    /** Creates restored agent pages in small slices so the home stays responsive. */
    private void restoreThreadBatch(JSONArray saved, int index) {
        if (isFinishing() || isDestroyed()) return;
        long deadline = android.os.SystemClock.uptimeMillis() + 30L;
        int i = index;
        while (i < saved.length() && android.os.SystemClock.uptimeMillis() < deadline) {
            JSONObject entry = saved.optJSONObject(i);
            i++;
            if (entry == null) continue;
            String title = entry.optString("title", "").trim();
            if (title.isEmpty()) title = "CHAT";

            AgentTask task = addTaskShell(title);
            task.excerpt = entry.optString("excerpt", "");
            task.markdown = entry.optString("markdown", "");
            if (task.markdown.trim().isEmpty()) {
                task.markdown = lastAssistantContent(entry.optJSONArray("messages"));
            }
            JSONArray messages = entry.optJSONArray("messages");
            if (messages != null && messages.length() > 0) {
                task.pendingMessages = messages;
                task.pendingSession = entry.optString("session", "");
            }
            tasks.add(task);
        }
        if (i < saved.length()) {
            final int next = i;
            mainHandler.post(() -> restoreThreadBatch(saved, next));
        } else if (!tasks.isEmpty()) {
            refreshHomeFeed();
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
                        entry.put("title", task.title);
                        entry.put("excerpt", task.excerpt);
                        entry.put("markdown", task.markdown);
                        entry.put("updated", System.currentTimeMillis());
                        if (task.controller != null) {
                            entry.put("session", task.controller.getSessionId());
                            entry.put("messages", task.snapshotMessages());
                        }
                        threads.put(entry);
                    } catch (Exception ignored) {
                        // Skip one damaged thread rather than losing the rest.
                    }
                }
                threadStore.save(threads);
            });
        } catch (RuntimeException ignored) {
            // The activity is shutting down; the previous write is still valid.
        }
    }

    /** The newest assistant reply, used to seed Markdown previews of old threads. */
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
        return title;
    }

    private Typeface taskTitleTypeface() {
        return Fonts.regular();
    }

    private void openTask(AgentTask task) {
        if (task == null || task.controller == null || task == openTask) return;
        haltHomeRows();
        if (!task.messagesRestored && task.pendingMessages != null) {
            task.messagesRestored = true;
            JSONArray messages = task.pendingMessages;
            task.pendingMessages = null;
            task.controller.restore(messages, task.pendingSession);
        }
        if (openTask != null) openTask.page.setVisibility(View.GONE);
        openTask = task;
        registerTaskBackCallback();
        hideKeyboard(composeInput);
        hideImeImmediately();
        task.controller.scrollToLatest();
        homeContent.setVisibility(View.GONE);
        agentPageHost.setAlpha(1f);
        agentPageHost.setVisibility(View.VISIBLE);
        task.page.setVisibility(View.VISIBLE);
        updateSystemGestureExclusion();
    }

    private void closeTask() {
        if (openTask == null) return;
        AgentTask task = openTask;
        openTask = null;
        unregisterTaskBackCallback();
        View input = task.page.findViewById(R.id.agent_input);
        hideKeyboard(input);
        hideImeImmediately();
        input.clearFocus();
        agentPageHost.setVisibility(View.GONE);
        task.page.setVisibility(View.GONE);
        resetHomeExitTransforms();
        homeContent.setVisibility(View.VISIBLE);
        homeContent.setAlpha(1f);
        updateSystemGestureExclusion();
    }

    private void fadeOut(View view, Runnable onEnd) {
        if (view == null) {
            if (onEnd != null) onEnd.run();
            return;
        }
        view.animate().cancel();
        view.setVisibility(View.VISIBLE);
        view.animate().alpha(0f).setDuration(160L).withEndAction(onEnd).start();
    }

    private void fadeIn(View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setVisibility(View.VISIBLE);
        view.setAlpha(0f);
        view.animate().alpha(1f).setDuration(200L).start();
    }

    private void removeTask(AgentTask task) {
        if (task == null) return;
        mainHandler.post(this::refreshWorkIndicator);
        if (task == referencedTask) {
            clearReference();
        }
        if (task.controller != null) {
            if (surfaceStore != null) {
                surfaceStore.removeForConversation(task.controller.getSessionId());
            }
            task.controller.destroy();
            task.controller = null;
        }
        if (openTask == task) {
            openTask = null;
            unregisterTaskBackCallback();
            tasks.remove(task);
            refreshHomeFeed();
            persistThreads();
            agentPageHost.removeView(task.page);
            agentPageHost.setVisibility(View.GONE);
            resetHomeExitTransforms();
            homeContent.setVisibility(View.VISIBLE);
            homeContent.setAlpha(1f);
            return;
        }
        agentPageHost.removeView(task.page);
        tasks.remove(task);
        refreshHomeFeed();
        persistThreads();
    }

    private void openTools() {
        if (toolsOpen) return;
        toolsOpen = true;
        haltHomeRows();
        if (openTask != null && openTask.controller != null) {
            View input = openTask.page.findViewById(R.id.agent_input);
            input.clearFocus();
            hideKeyboard(input);
        }
        final View base = openTask != null ? agentPageHost : homeContent;
        base.setVisibility(View.GONE);
        toolsLayer.setAlpha(1f);
        toolsLayer.setVisibility(View.VISIBLE);
        updateSystemGestureExclusion();
    }

    private void closeTools() {
        if (!toolsOpen) return;
        toolsOpen = false;
        toolsLayer.setVisibility(View.GONE);
        View base = openTask != null ? agentPageHost : homeContent;
        base.setVisibility(View.VISIBLE);
        base.setAlpha(1f);
        updateSystemGestureExclusion();
    }

    private void showKeyDialog() {
        SharedPreferences preferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String current = preferences.getString(PREF_API_KEY, "");
        EditText keyInput = new EditText(this);
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyInput.setHint(R.string.agent_api_key_hint);
        keyInput.setText(current == null ? "" : current);
        keyInput.setSingleLine(true);
        keyInput.setTransformationMethod(PasswordTransformationMethod.getInstance());

        FrameLayout holder = new FrameLayout(this);
        holder.setPadding(dp(20), dp(4), dp(20), 0);
        holder.addView(keyInput, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle(R.string.agent_settings_title)
                .setView(holder)
                .setPositiveButton(R.string.agent_save, (dialog, which) -> {
                    String key = keyInput.getText().toString().trim();
                    if (key.isEmpty()) return;
                    preferences.edit().putString(PREF_API_KEY, key).apply();
                    for (AgentTask task : tasks) {
                        if (task.controller != null) task.controller.reloadKey();
                    }
                    Toast.makeText(this, R.string.agent_saved, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.agent_cancel, null)
                .show();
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
        if (matches.size() > limit) {
            return new ArrayList<>(matches.subList(0, limit));
        }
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
                    if (isFinishing() || isDestroyed() || generation != loadGeneration) {
                        return;
                    }
                    allApps.clear();
                    allApps.addAll(result);
                    allApps.addAll(internalAppEntries());
                    updateResults(currentSearchQuery());
                });
            });
        } catch (RuntimeException error) {
            Log.e(TAG, "Unable to queue app load", error);
        }
    }

    private void syncSystemWallpaperOnce() {
        final SharedPreferences preferences =
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (preferences.getInt(KEY_WALLPAPER_VERSION, 0) >= WALLPAPER_VERSION) return;
        if (appLoader.isShutdown()) return;

        final Context appContext = getApplicationContext();
        try {
            appLoader.execute(() -> {
                boolean applied = SolidWallpaper.apply(appContext);
                if (applied) {
                    runOnUiThread(() -> preferences.edit()
                            .putInt(KEY_WALLPAPER_VERSION, WALLPAPER_VERSION)
                            .apply());
                }
            });
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to queue wallpaper sync", error);
        }
    }

    private void syncLockWallpaperOnce() {
        final SharedPreferences preferences =
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (preferences.getInt(KEY_LOCK_WALLPAPER_VERSION, 0) >= LOCK_WALLPAPER_VERSION) {
            return;
        }
        if (appLoader.isShutdown()) return;

        final Context appContext = getApplicationContext();
        try {
            appLoader.execute(() -> {
                boolean applied = LockWallpaper.apply(appContext);
                if (applied) {
                    runOnUiThread(() -> preferences.edit()
                            .putInt(KEY_LOCK_WALLPAPER_VERSION, LOCK_WALLPAPER_VERSION)
                            .apply());
                }
            });
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to queue lock wallpaper sync", error);
        }
    }

    private void registerPackageReceiver() {
        packageReceiver = new BroadcastReceiver() {            @Override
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

    private void registerUserPresentReceiver() {
        if (userPresentReceiver != null) return;
        userPresentReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!Intent.ACTION_USER_PRESENT.equals(intent.getAction())) return;
                scheduleHomeEntrance(220L);
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(userPresentReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(userPresentReceiver, filter);
        }
    }

    private void scheduleHomeEntrance(long delay) {
        mainHandler.removeCallbacks(homeEntranceRunnable);
        if (homeContent != null) homeContent.removeCallbacks(homeEntranceRunnable);
        preparkHomeForEntrance();
        if (homeContent != null) homeContent.postDelayed(homeEntranceRunnable, delay);
        else mainHandler.postDelayed(homeEntranceRunnable, delay);
    }

    private void preparkHomeForEntrance() {
        // The home is simply there; no entrance choreography.
    }

    private void playHomeEntrance() {
        if (isFinishing() || isDestroyed() || root == null || homeContent == null) return;
        pendingHomeEntrance = false;
        if (composing || perceiving || toolsOpen || openTask != null
                || root.getProgress() > 0.01f) {
            return;
        }
        homeContent.setVisibility(View.VISIBLE);
        homeContent.setAlpha(1f);
        homeContent.setTranslationX(0f);
        homeContent.setTranslationY(0f);
        resetHomeExitTransforms();
        setAlpha(homePosterTitle, 1f);
        setAlpha(weatherVertical, 1f);
        setAlpha(posterNotifications, 1f);
        setAlpha(homeTaskList, 1f);
        setAlpha(homeWishRow, 1f);
        setAlpha(homePerceiveRow, 1f);
        setAlpha(homeAppRows, 1f);
        positionHomeBody();
    }

    private void openApp(AppEntry entry) {
        String className = entry.component.getClassName();
        if (className != null && className.startsWith("internal.")) {
            switch (className) {
                case "internal.todo":
                    openMiniApp(MiniApps.App.TODO);
                    return;
                case "internal.calendar":
                    openMiniApp(MiniApps.App.CALENDAR);
                    return;
                case "internal.diary":
                    openMiniApp(MiniApps.App.DIARY);
                    return;
                case "internal.money":
                    openMiniApp(MiniApps.App.LEDGER);
                    return;
                case "internal.ragmem":
                    openRagMem();
                    return;
                case "internal.proactive":
                    openProactive();
                    return;
                default:
                    break;
            }
        }
        hideKeyboard(searchInput);
        if (searchInput != null) searchInput.clearFocus();
        root.closeImmediately();

        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(entry.component)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(intent);
            recordAppOpen(entry);
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to launch " + entry.component.flattenToShortString(), error);
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show();
        }
    }

    private void closeOverlay() {
        // Let the sheet slide down and fade first; onClosed then puts the
        // keyboard away.
        root.closeOverlay();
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
        View decor = getWindow().getDecorView();
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), decor);
        controller.hide(WindowInsetsCompat.Type.ime());
    }

    private void showKeyboard(View view) {
        if (view == null) return;
        InputMethodManager manager =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private boolean isDefaultLauncher() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo resolved = getPackageManager().resolveActivity(
                    home, PackageManager.MATCH_DEFAULT_ONLY);
            return resolved != null
                    && resolved.activityInfo != null
                    && getPackageName().equals(resolved.activityInfo.packageName);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void setTopMargin(View view, int pixels) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
        if (margins.topMargin == pixels) return;
        margins.topMargin = pixels;
        view.setLayoutParams(margins);
    }

    private void setBottomMargin(View view, int pixels) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
        if (margins.bottomMargin == pixels) return;
        margins.bottomMargin = pixels;
        view.setLayoutParams(margins);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onStart() {
        super.onStart();
        lifecycleRegistry.setCurrentState(Lifecycle.State.STARTED);
    }

    @Override
    protected void onResume() {
        super.onResume();
        lifecycleRegistry.setCurrentState(Lifecycle.State.RESUMED);
        showSystemBars();
        AgentNotificationListener.setListener(notificationListener);
        absorbExistingNotifications();
        refreshNotifications();
        refreshWeatherIfStale();
        if (glyphController != null) glyphController.onResume();
        randomizeTickerOffsets();
        if (perceiving && perceiveLayer != null
                && perceiveLayer.getVisibility() == View.VISIBLE
                && perceiveLayer.getAlpha() > 0.9f) {
            startPerceiveCamera();
        }
        if (composing && wishRowInHeader) startWishTicker();
        if (perceiving && perceiveRowInMasthead) startPerceiveTicker();
        refreshHomeFeed();
        mainHandler.removeCallbacks(clockRunnable);
        mainHandler.post(clockRunnable);
        scheduleHomeEntrance(0L);
        updateSystemGestureExclusion();
    }

    @Override
    protected void onPause() {
        // The index is a layer on top of the home. When the launcher leaves
        // the foreground (home gesture, recents, screen off), drop it before
        // the system builds its transition so the sheet never travels with
        // the window and visibly shakes.
        if (root != null && root.getProgress() > 0.01f) {
            root.closeImmediately();
            updateSystemGestureExclusion();
        }
        mainHandler.removeCallbacks(clockRunnable);
        if (voiceInput != null && voiceInput.isRecording()) voiceInput.cancel();
        if (homeVoiceInput != null && homeVoiceInput.isRecording()) homeVoiceInput.cancel();
        if (perceiving) stopPerceiveCamera();
        stopWishTicker();
        stopPerceiveTicker();
        lifecycleRegistry.setCurrentState(Lifecycle.State.STARTED);
        AgentNotificationListener.setListener(null);
        haltHomeRows();
        persistThreads();
        if (glyphController != null) glyphController.onPause();
        super.onPause();
    }

    @Override
    protected void onStop() {
        stopPerceiveCamera();
        lifecycleRegistry.setCurrentState(Lifecycle.State.CREATED);
        super.onStop();
    }

    private void haltHomeRows() {
        if (homeWishRow != null) homeWishRow.stopScroll();
        if (homePerceiveRow != null) homePerceiveRow.stopScroll();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            showSystemBars();
            if (!threadsRestored) {
                threadsRestored = true;
                mainHandler.postDelayed(this::restoreThreads, 300L);
            }
            if (pendingHomeEntrance) {
                pendingHomeEntrance = false;
                mainHandler.postDelayed(this::playHomeEntrance, 60L);
            }
        }
    }

    private static boolean isHomeIntent(Intent intent) {
        return intent != null
                && Intent.ACTION_MAIN.equals(intent.getAction())
                && intent.getCategories() != null
                && intent.getCategories().contains(Intent.CATEGORY_HOME);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (miniAppOpen && !DiaryImages.isPicking()) closeMiniApp();
        if (root != null && root.getProgress() > 0.01f) {
            // Leaving the launcher while the index is up: drop it now so the
            // system transition never carries a half-sheet with it.
            root.closeImmediately();
            updateSystemGestureExclusion();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (handleScreenshotIntent(intent)) return;
        if (miniAppOpen && isHomeIntent(intent)) {
            closeMiniApp();
            return;
        }
        if (wishDragging) {
            endWishDrag(false);
            return;
        }
        if (perceiveDragging) {
            endPerceiveDrag(false);
            return;
        }
        if (root != null && root.getProgress() > 0.01f) {
            if (isHomeIntent(intent)) {
                // A home gesture/button is a hard cut, not a sheet animation:
                // the system is already animating the window.
                root.closeImmediately();
                updateSystemGestureExclusion();
            } else {
                closeOverlay();
            }
        } else if (toolsOpen) {
            closeTools();
        } else if (perceiving) {
            closePerceive();
        } else if (composing) {
            closeCompose();
        } else if (openTask != null) {
            closeTask();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (root != null) ViewCompat.requestApplyInsets(root);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_HOME && miniAppOpen) {
            closeMiniApp();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBack();
    }

    /**
     * Handles both the legacy and predictive back paths. At the root home
     * there is no previous page: consume the gesture instead of finishing the
     * task, otherwise the system immediately relaunches an identical home.
     */
    private void registerTaskBackCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || taskBackCallback != null) {
            return;
        }
        taskBackCallback = this::handleBack;
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_OVERLAY, taskBackCallback);
    }

    private void unregisterTaskBackCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || taskBackCallback == null) {
            return;
        }
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(taskBackCallback);
        taskBackCallback = null;
    }

    private void handleBack() {
        if (surfaceFullOpen) {
            closeSurfaceFullPage();
            return;
        }
        if (wishDragging) {
            endWishDrag(false);
            return;
        }
        if (perceiveDragging) {
            endPerceiveDrag(false);
            return;
        }
        if (miniAppOpen) {
            if (miniAppBack != null) miniAppBack.run();
            return;
        }
        if (searchMode) {
            closeSearchMode();
            return;
        }
        if (root != null && root.getProgress() > 0.01f) {
            closeOverlay();
            return;
        }
        if (toolsOpen) {
            closeTools();
            return;
        }
        if (perceiving) {
            closePerceive();
            return;
        }
        if (composing) {
            closeCompose();
            return;
        }
        if (openTask != null) {
            closeTask();
            return;
        }
    }

    @Override
    protected void onDestroy() {
        MainActivity current = currentActivity == null ? null : currentActivity.get();
        if (current == this) currentActivity = null;
        mainHandler.removeCallbacks(appReloadRunnable);
        mainHandler.removeCallbacks(clockRunnable);
        mainHandler.removeCallbacks(homeEntranceRunnable);
        if (surfaceStore != null) surfaceStore.removeListener(surfaceListener);
        if (notificationCenter != null) {
            notificationCenter.removeListener(notificationCenterListener);
        if (notificationInsights != null) {
            notificationInsights.removeListener(notificationInsightsListener);
        }
        }
        stopPerceiveCamera();
        lifecycleRegistry.setCurrentState(Lifecycle.State.DESTROYED);
        AgentNotificationListener.setListener(null);
        if (pendingCaptureFile != null) {
            pendingCaptureFile.delete();
            pendingCaptureFile = null;
        }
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
                // Already unregistered.
            }
        }
        if (userPresentReceiver != null) {
            try {
                unregisterReceiver(userPresentReceiver);
            } catch (IllegalArgumentException ignored) {
                // Already unregistered.
            }
            userPresentReceiver = null;
        }
        appLoader.shutdownNow();
        weatherLoader.shutdownNow();
        threadWriter.shutdown();
        super.onDestroy();
    }

    private static final class UsageEvent {
        final String key;
        final long at;

        UsageEvent(String key, long at) {
            this.key = key;
            this.at = at;
        }
    }

    private static final class AgentTask {
        final String title;
        final View page;
        final LinearLayout row;
        final TextView titleView;
        final TextView excerptView;
        String excerpt = "";
        String markdown = "";
        String screenshotPath = "";
        JSONArray pendingMessages;
        String pendingSession = "";
        boolean messagesRestored;
        @Nullable
        AgentChatController controller;

        AgentTask(String title, View page, LinearLayout row,
                  TextView titleView, TextView excerptView) {
            this.title = title;
            this.page = page;
            this.row = row;
            this.titleView = titleView;
            this.excerptView = excerptView;
        }

        JSONArray snapshotMessages() {
            if (!messagesRestored && pendingMessages != null) return pendingMessages;
            return controller == null ? new JSONArray() : controller.snapshotMessages();
        }
    }
}

