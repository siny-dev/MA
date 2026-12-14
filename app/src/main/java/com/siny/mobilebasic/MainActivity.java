package com.siny.mobilebasic;

import android.app.Activity;
import android.app.AlertDialog;
import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;
import android.widget.Toast;
import android.speech.tts.TextToSpeech;

import com.siny.mobilebasic.assistant.GeminiAssistantClient;
import com.siny.mobilebasic.assistant.GeminiLiveAssistantClient;
import com.siny.mobilebasic.assistant.AssistantDialogueMemory;
import com.siny.mobilebasic.assistant.AssistantFlowGuard;
import com.siny.mobilebasic.assistant.DestinationContext;
import com.siny.mobilebasic.assistant.DestinationConversation;
import com.siny.mobilebasic.assistant.NaverMapLink;
import com.siny.mobilebasic.assistant.NaverPlaceRelevance;
import com.siny.mobilebasic.assistant.NaverPlaceSearchClient;
import com.siny.mobilebasic.assistant.PcmAudioRecorder;
import com.siny.mobilebasic.assistant.PlaceCandidate;
import com.siny.mobilebasic.assistant.RejectedPlaceRegistry;

import com.siny.mobilebasic.modules.AutoSyncModule;
import com.siny.mobilebasic.modules.AutoUpdateModule;
import com.siny.mobilebasic.modules.AppSettingsBackup;
import com.siny.mobilebasic.modules.MobileJobs;
import com.siny.mobilebasic.modules.SecureSettings;
import com.siny.mobilebasic.storage.MobileStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** MA voice assistant with shared AutoUpdate and AutoSync modules. */
public class MainActivity extends Activity {
    private static final int REQUEST_AUDIO = 41;
    private static final int REQUEST_IMPORT_API_BACKUP = 52;
    private AlertDialog settingsDialog;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "mobile-basic-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService assistantWorker = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "ma-assistant-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService voiceWorker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "ma-clova-voice");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean syncRunning = new AtomicBoolean(false);
    private final AtomicBoolean updateRunning = new AtomicBoolean(false);
    private MobileStore store;
    private SecureSettings settings;
    private AutoSyncModule autosync;
    private AutoUpdateModule autoupdate;
    private LinearLayout root;
    private FrameLayout screen;
    private FrameLayout mandatoryUpdateOverlay;
    private TextView syncStatus;
    private TextView updateStatus;
    private TextView appVersionStatus;
    private String moduleFailure = "";
    private Button microphoneButton;
    private TextView conversationStatus;
    private TextView settingsSyncStatus;
    private TextView settingsUpdateStatus;
    private final PcmAudioRecorder recorder = new PcmAudioRecorder();
    private volatile GeminiLiveAssistantClient liveAssistant;
    private Runnable liveReplyTimeout;
    private static final long LIVE_REPLY_TIMEOUT_MS = 25_000L;
    private volatile long liveVerifiedTaskId;
    private volatile boolean liveVoiceCaptureActive;
    private volatile boolean liveRouteLaunchPending;
    private final AtomicBoolean recording = new AtomicBoolean(false);
    private final AtomicBoolean finishingRecording = new AtomicBoolean(false);
    private final AtomicLong dialogueInputGeneration = new AtomicLong();
    private final Object assistantRequestLock = new Object();
    private final AtomicReference<GeminiAssistantClient> activeAssistantClient = new AtomicReference<>();
    private final AtomicLong destinationTaskSequence = new AtomicLong();
    private final AtomicLong typedPlaceSearchSequence = new AtomicLong();
    private volatile long activeDialogueInputGeneration;
    private volatile long activeDestinationTaskId;
    private final DestinationConversation conversation = new DestinationConversation();
    private final RejectedPlaceRegistry rejectedPlaces = new RejectedPlaceRegistry();
    private final AssistantDialogueMemory dialogueMemory = new AssistantDialogueMemory();
    private final AssistantFlowGuard destinationFlowGuard = new AssistantFlowGuard();
    private TextToSpeech speech;
    private boolean speechReady;
    private final AtomicLong speechGeneration = new AtomicLong();
    private MediaPlayer clovaPlayer;
    private File clovaAudioFile;
    private volatile long clovaVoiceRetryAfterMillis;
    private boolean installPermissionSettingsOpened;
    private boolean overlayPermissionSettingsOpened;
    private boolean overlayPermissionPromptDismissed;
    private boolean overlayPermissionDialogShowing;
    private int handledUpdateInstallSessionId = -1;
    private int handledUpdateInstallStatus = -1;
    private volatile String destinationRequest = "";
    private final Runnable maxRecordingTime = this::finishVoiceInput;
    private final Runnable voiceLevelTick = new Runnable() {
        @Override public void run() {
            if (!recording.get()) return;
            showConversation(recorder.hasCapturedSignal()
                    ? "음성이 들어오고 있어요. 다 말씀하신 뒤 손을 떼세요."
                    : "듣고 있어요. 마이크를 누른 채 가까이 말씀해 주세요.");
            handler.postDelayed(this, 160L);
        }
    };

    private final Runnable syncTick = new Runnable() {
        @Override public void run() {
            runSync();
            handler.postDelayed(this, AutoSyncModule.FOREGROUND_INTERVAL_MS);
        }
    };
    private final Runnable updateTick = new Runnable() {
        @Override public void run() {
            runUpdateCheck();
            handler.postDelayed(this, AutoUpdateModule.FOREGROUND_INTERVAL_MS);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        logPackageInstallerRelaunchIntent(getIntent());
        settings = new SecureSettings(this, AppIdentity.APP_ID);
        restoreAutomaticSettingsIfNeeded();
        store = new MobileStore(this);
        autosync = new AutoSyncModule(this, store, settings);
        autoupdate = new AutoUpdateModule(this, settings);
        // A successful PackageInstaller callback is not the final acknowledgement. Confirm
        // the installed version as soon as the relaunched process starts, then release the
        // staged APK so the callback activity can distinguish a real relaunch from a dropped
        // Android background launch.
        clearCompletedPendingUpdateIfInstalled();
        moduleFailure = verifyModuleContract();
        MobileJobs.schedule(this);
        buildUi();
        speech = new TextToSpeech(this, status -> {
            speechReady = status == TextToSpeech.SUCCESS;
            if (speechReady && speech != null) speech.setLanguage(Locale.KOREAN);
        });
        if (!moduleFailure.isEmpty()) {
            showSync("기본 모듈 확인 필요: " + moduleFailure);
            showUpdate("자동 업데이트를 시작하지 않았습니다.");
        } else {
            showLocalSyncState();
            showUpdate("앱 버전 " + installedVersionText() + " · 업데이트 확인 대기 중");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        handleUpdateInstallResult(getIntent());
        if (overlayPermissionSettingsOpened) {
            overlayPermissionSettingsOpened = false;
            if (AutoUpdateModule.hasInstallerCallbackOverlayAccess(this)) {
                overlayPermissionPromptDismissed = false;
                if (settings != null && !settings.pendingUpdatePath().isEmpty()) applyUpdate();
            } else {
                overlayPermissionPromptDismissed = true;
                showUpdate("Android 설정에서 ‘다른 앱 위에 표시’를 허용해야 업데이트 뒤 MA가 자동으로 다시 열립니다.");
            }
        }
        if (moduleFailure.isEmpty()
                && AutoUpdateModule.needsInstallerCallbackOverlayAccess(Build.VERSION.SDK_INT,
                AutoUpdateModule.hasInstallerCallbackOverlayAccess(this))) {
            requestInstallerCallbackOverlayAccess();
        }
        syncMandatoryUpdateGate();
        if (moduleFailure.isEmpty()) {
            handler.removeCallbacks(syncTick);
            handler.post(syncTick);
            handler.removeCallbacks(updateTick);
            handler.post(updateTick);
        }
    }

    @Override protected void onPause() {
        if (recording.get()) cancelVoiceInput();
        handler.removeCallbacks(syncTick);
        handler.removeCallbacks(updateTick);
        super.onPause();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        logPackageInstallerRelaunchIntent(intent);
        handleUpdateInstallResult(intent);
    }

    private static void logPackageInstallerRelaunchIntent(Intent intent) {
        if (intent != null && com.siny.mobilebasic.modules.UpdateStatusActivity.ACTION_INSTALL_RESULT
                .equals(intent.getAction())) {
            android.util.Log.i("AutoUpdateInstall", "MA received PackageInstaller completion launch");
        }
    }

    @Override protected void onDestroy() {
        clearLiveReplyTimeout();
        handler.removeCallbacksAndMessages(null);
        // AudioRecord.stop()/release can wait for a blocking read; never do that on the UI thread.
        recorder.cancelAsync();
        cancelActiveAssistantRequest();
        GeminiLiveAssistantClient live = liveAssistant;
        liveAssistant = null;
        if (live != null) live.close();
        dialogueMemory.clear();
        stopSpeechPlayback();
        if (speech != null) {
            speech.stop();
            speech.shutdown();
        }
        worker.shutdown();
        assistantWorker.shutdownNow();
        voiceWorker.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        getWindow().setStatusBarColor(0xffffffff);
        getWindow().setNavigationBarColor(0xffffffff);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().getInsetsController().setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        screen = new FrameLayout(this);
        screen.setBackgroundColor(0xffffffff);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(4), dp(22), dp(14));

        FrameLayout header = new FrameLayout(this);
        LinearLayout brand = new LinearLayout(this);
        brand.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        brand.setOrientation(LinearLayout.VERTICAL);
        // Keep the brand below the status bar and camera cutout; the outer insets are applied to screen below.
        brand.setPadding(0, dp(12), 0, 0);
        TextView title = new TextView(this);
        title.setText("MA");
        title.setTextSize(40);
        title.setTextColor(0xff102a2e);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setIncludeFontPadding(false);
        brand.addView(title);
        TextView subtitle = new TextView(this);
        subtitle.setText("Mother’s Assistant");
        subtitle.setTextSize(18);
        subtitle.setTextColor(0xff718087);
        LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(-2, -2);
        subtitleParams.topMargin = dp(4);
        brand.addView(subtitle, subtitleParams);
        TextView versionLabel = new TextView(this);
        versionLabel.setText("버전 " + installedVersionName());
        versionLabel.setTextSize(14);
        versionLabel.setTextColor(0xff718087);
        versionLabel.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams versionParams = new LinearLayout.LayoutParams(-2, -2);
        versionParams.topMargin = dp(2);
        brand.addView(versionLabel, versionParams);
        header.addView(brand, new FrameLayout.LayoutParams(-1, dp(136), Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        Button settingsButton = new Button(this);
        settingsButton.setText("⚙");
        settingsButton.setTextSize(29);
        settingsButton.setTextColor(0xff718087);
        settingsButton.setAllCaps(false);
        settingsButton.setMinWidth(dp(48));
        settingsButton.setMinHeight(dp(48));
        settingsButton.setPadding(0, 0, 0, 0);
        settingsButton.setBackgroundColor(0x00000000);
        settingsButton.setContentDescription("설정");
        settingsButton.setOnClickListener(v -> showSettings());
        header.addView(settingsButton, new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP | Gravity.END));
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(146)));

        root.addView(new Space(this), new LinearLayout.LayoutParams(1, 0, 0.95f));
        EditText placeQuery = new EditText(this);
        placeQuery.setHint("예: 부산 금정구 서동 피부과");
        placeQuery.setContentDescription("장소 검색어");
        placeQuery.setTextSize(21);
        placeQuery.setSingleLine(true);
        placeQuery.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        root.addView(placeQuery, new LinearLayout.LayoutParams(-1, dp(58)));

        Button searchPlaces = new Button(this);
        searchPlaces.setText("장소 검색");
        searchPlaces.setTextSize(22);
        searchPlaces.setAllCaps(false);
        searchPlaces.setOnClickListener(view -> searchTypedPlaces(placeQuery, searchPlaces));
        placeQuery.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            searchPlaces.performClick();
            return true;
        });
        root.addView(searchPlaces, new LinearLayout.LayoutParams(-1, dp(60)));

        conversationStatus = new TextView(this);
        conversationStatus.setTextSize(18);
        conversationStatus.setTextColor(0xff41535b);
        conversationStatus.setGravity(Gravity.CENTER);
        conversationStatus.setMaxLines(4);
        conversationStatus.setVisibility(View.GONE);
        LinearLayout.LayoutParams conversationParams = new LinearLayout.LayoutParams(-1, -2);
        conversationParams.topMargin = dp(14);
        root.addView(conversationStatus, conversationParams);
        root.addView(new Space(this), new LinearLayout.LayoutParams(1, 0, 1.3f));

        Button taxi = new Button(this);
        taxi.setText("🚕");
        taxi.setTextSize(21);
        taxi.setAllCaps(false);
        taxi.setMinWidth(0);
        taxi.setMinHeight(0);
        taxi.setPadding(0, 0, 0, 0);
        taxi.setBackgroundColor(0x00000000);
        taxi.setContentDescription("택시 호출");
        taxi.setOnClickListener(v -> openKakaoTaxi());
        screen.addView(root, new FrameLayout.LayoutParams(-1, -1));
        screen.addView(taxi, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM | Gravity.END));
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            int insetLeft;
            int insetTop;
            int insetRight;
            int insetBottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                insetLeft = safe.left;
                insetTop = safe.top;
                insetRight = safe.right;
                insetBottom = safe.bottom;
            } else {
                insetLeft = insets.getSystemWindowInsetLeft();
                insetTop = insets.getSystemWindowInsetTop();
                insetRight = insets.getSystemWindowInsetRight();
                insetBottom = insets.getSystemWindowInsetBottom();
                if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                    insetLeft = Math.max(insetLeft, insets.getDisplayCutout().getSafeInsetLeft());
                    insetTop = Math.max(insetTop, insets.getDisplayCutout().getSafeInsetTop());
                    insetRight = Math.max(insetRight, insets.getDisplayCutout().getSafeInsetRight());
                    insetBottom = Math.max(insetBottom, insets.getDisplayCutout().getSafeInsetBottom());
                }
            }
            int edge = dp(8);
            view.setPadding(edge + insetLeft, edge + insetTop, edge + insetRight, edge + insetBottom);
            return insets;
        });
        setContentView(screen);
        screen.requestApplyInsets();
        syncMandatoryUpdateGate();
    }

    private TextView statusText() {
        TextView view = new TextView(this);
        view.setTextSize(14);
        view.setTextColor(0xff364152);
        view.setPadding(dp(14), dp(12), dp(14), dp(12));
        view.setBackgroundColor(0xffffffff);
        return view;
    }

    private void addStatusBlock(String title, TextView content) {
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(17);
        heading.setTextColor(0xff17202a);
        heading.setTypeface(null, 1);
        LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(-1, -2);
        headingParams.topMargin = dp(24);
        root.addView(heading, headingParams);
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(-1, -2);
        contentParams.topMargin = dp(8);
        root.addView(content, contentParams);
    }

    private Button actionButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinHeight(dp(52));
        return button;
    }

    private LinearLayout.LayoutParams actionParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(10);
        return params;
    }

    private void showLocalSyncState() {
        if (settings.repository().trim().isEmpty() || settings.githubToken().trim().isEmpty()) {
            showSync("\ube44\uacf5\uac1c GitHub \uc800\uc7a5\uc18c\uc640 \uc778\uc99d\uc744 \uc124\uc815\ud558\uba74 \uc5ec\ub7ec \uae30\uae30\uc5d0\uc11c \ub3d9\uae30\ud654\ub429\ub2c8\ub2e4.");
        } else {
            showSync("GitHub \uc628\ub77c\uc778 \uc800\uc7a5\uc18c \uc5f0\uacb0\uc744 \ud655\uc778\ud558\uace0 \uc788\uc2b5\ub2c8\ub2e4.");
        }
    }

    private void runSync() {
        if (!moduleFailure.isEmpty()) return;
        if (settings.repository().trim().isEmpty() || settings.githubToken().trim().isEmpty()) {
            showLocalSyncState();
            return;
        }
        if (!syncRunning.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                AutoSyncModule.Result result = null;
                String failure = null;
                try {
                    result = autosync.syncOnce();
                } catch (RuntimeException e) {
                    failure = "AutoSync 오류 · 설정과 저장 상태를 확인하세요.";
                } finally {
                    syncRunning.set(false);
                }
                AutoSyncModule.Result completed = result;
                String error = failure;
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (error != null) showSync(error);
                    else if (completed != null) {
                        if ("needs-configuration".equals(completed.status)) showLocalSyncState();
                        else showSync("AutoSync " + completed.detail + " · 대기 " + completed.pending
                                + " · 충돌 " + completed.conflicts);
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            syncRunning.set(false);
        }
    }

    private void clearCompletedPendingUpdateIfInstalled() {
        String pendingPath = settings.pendingUpdatePath();
        if (pendingPath.isEmpty()) return;
        try {
            android.content.pm.PackageInfo installed = getPackageManager().getPackageInfo(getPackageName(), 0);
            long installedCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
            if (AutoUpdateModule.pendingUpdateAlreadyInstalled(installedCode, settings.pendingUpdateVersionCode())) {
                autoupdate.clearPendingUpdateAfterSuccess();
            }
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            // The package manager may be reconciling immediately after an in-place update.
        }
    }

    /** Handles PackageInstaller results in the launcher Activity, which Android can reopen directly. */
    private void handleUpdateInstallResult(Intent intent) {
        if (settings == null || intent == null
                || !com.siny.mobilebasic.modules.UpdateStatusActivity.ACTION_INSTALL_RESULT.equals(intent.getAction())) return;
        int sessionId = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, -1);
        if (sessionId < 0 || sessionId != settings.pendingUpdateInstallSessionId()
                || settings.pendingUpdatePath().isEmpty()) return;
        int status = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,
                android.content.pm.PackageInstaller.STATUS_FAILURE);
        if (handledUpdateInstallSessionId == sessionId && handledUpdateInstallStatus == status) return;
        handledUpdateInstallSessionId = sessionId;
        handledUpdateInstallStatus = status;
        if (status == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Never turn an automatic update into a manual Android installer screen.
            // Keep the verified package so the updater can retry its no-user-action path.
            settings.markPendingUpdateInstallFailure(false);
            showUpdate("Android가 자동 설치를 아직 처리하지 못해 업데이트 파일을 보관하고 다시 시도합니다.");
        } else if (status == android.content.pm.PackageInstaller.STATUS_SUCCESS) {
            verifyInstalledUpdateResult(sessionId, 0);
        } else {
            boolean terminal = status == android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED
                    || status == android.content.pm.PackageInstaller.STATUS_FAILURE_BLOCKED
                    || status == android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT
                    || status == android.content.pm.PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                    || status == android.content.pm.PackageInstaller.STATUS_FAILURE_INVALID
                    || status == android.content.pm.PackageInstaller.STATUS_FAILURE_STORAGE;
            settings.markPendingUpdateInstallFailure(terminal);
            showUpdate(terminal ? "Android가 업데이트를 적용하지 않았습니다." : "업데이트 적용을 다시 시도합니다.");
        }
    }

    private void verifyInstalledUpdateResult(int sessionId, int attempt) {
        if (isFinishing() || isDestroyed() || sessionId != settings.pendingUpdateInstallSessionId()) return;
        long pendingVersion = settings.pendingUpdateVersionCode();
        long installedVersion = installedVersionCode();
        if (pendingVersion > 0 && installedVersion >= pendingVersion) {
            autoupdate.clearPendingUpdateAfterSuccess();
            showUpdate("업데이트 완료 · " + installedVersionText());
            return;
        }
        if (attempt + 1 < 12) {
            handler.postDelayed(() -> verifyInstalledUpdateResult(sessionId, attempt + 1), 250L);
            return;
        }
        // Keep the verified package retryable if PackageManager reports the new version late.
        settings.markPendingUpdateInstallFailure(false);
        showUpdate("업데이트 설치 상태를 확인하고 있습니다. 자동으로 다시 확인합니다.");
    }

    private long installedVersionCode() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (PackageManager.NameNotFoundException missing) {
            return 0L;
        }
    }

    private void runUpdateCheck() { runUpdateCheck(false); }

    private void runUpdateCheck(boolean userRequested) {
        if (!moduleFailure.isEmpty()) {
            if (isDebugBuild()) android.util.Log.i("AutoUpdateDiag", "check skipped: module contract failed");
            return;
        }
        clearCompletedPendingUpdateIfInstalled();
        if (!settings.pendingUpdatePath().isEmpty()) {
            if (isDebugBuild()) android.util.Log.i("AutoUpdateDiag", "pending update found · userRequested=" + userRequested
                    + " · versionCode=" + settings.pendingUpdateVersionCode() + " · attempted="
                    + settings.pendingUpdateInstallAttempted() + " · awaitingPermission="
                    + settings.pendingUpdateAwaitingPermission());
            syncMandatoryUpdateGate();
            if (userRequested && !settings.pendingUpdateMandatory()) {
                settings.resetPendingUpdateInstallRetryBudget();
                applyUpdate();
                return;
            }
            if (userRequested) settings.resetPendingUpdateInstallRetryBudget();
            if (settings.pendingUpdateAwaitingPermission()) {
                if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                    // Do not reopen Android settings on each background/10-minute check.
                    if (userRequested) applyUpdate();
                    else showUpdate("Android의 업데이트 설치 허용이 필요합니다.");
                    return;
                }
                settings.clearPendingUpdateAwaitingPermission();
                settings.resetPendingUpdateInstallAttempted();
            }
            if (AutoUpdateModule.preparePendingInstallRetry(this, settings, System.currentTimeMillis())) {
                applyUpdate();
            } else if (settings.pendingUpdateInstallBlocked()) {
                if (isDebugBuild()) android.util.Log.w("AutoUpdateDiag", "pending update install retry is blocked");
                showUpdate("업데이트 설치가 중단됐습니다. 다시 시도하려면 최신 버전 확인을 누르세요.");
            } else {
                if (isDebugBuild()) android.util.Log.i("AutoUpdateDiag", "pending update is waiting for retry window or installer session");
                showUpdate("업데이트 설치 대기 중 · " + settings.pendingUpdateVersionName());
            }
            return;
        }
        if (!updateRunning.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                AutoUpdateModule.Result result = null;
                String failure = null;
                try {
                    result = autoupdate.checkAndDownload();
                    if (isDebugBuild() && result != null) android.util.Log.i("AutoUpdateDiag", "feed check result="
                            + result.status + " · versionCode=" + result.versionCode);
                } catch (RuntimeException e) {
                    failure = "AutoUpdate 확인 실패 · 인터넷 연결을 확인하고 다시 시도하세요.";
                    if (isDebugBuild()) android.util.Log.e("AutoUpdateDiag", "feed check threw", e);
                } finally {
                    updateRunning.set(false);
                }
                AutoUpdateModule.Result completed = result;
                String error = failure;
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (error != null) showUpdate(error);
                    else if (completed != null) {
                        String candidate = completed.versionCode > 0
                                ? " · 새 버전 " + (completed.versionName.isEmpty() ? "확인됨" : completed.versionName)
                                  + " (" + completed.versionCode + ")" : "";
                        showUpdate("현재 " + installedVersionText() + candidate + " · " + completed.message);
                        if ("update-ready".equals(completed.status)) {
                            syncMandatoryUpdateGate();
                            applyUpdate();
                        }
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            updateRunning.set(false);
        }
    }

    private void applyUpdate() {
        AutoUpdateModule.Result result = autoupdate.installPending(this);
        if ("needs-relaunch-access".equals(result.status)) {
            requestInstallerCallbackOverlayAccess();
            return;
        }
        if (isDebugBuild()) android.util.Log.i("AutoUpdateDiag", "installPending result=" + result.status
                + " · versionCode=" + result.versionCode + " · pendingPathPresent="
                + !settings.pendingUpdatePath().isEmpty());
        showUpdate("install-started".equals(result.status)
                ? "MA " + settings.pendingUpdateVersionName() + " 자동 업데이트를 적용하고 있습니다."
                : "AutoUpdate · " + result.message);
        if ("needs-permission".equals(result.status)) openInstallPermissionSettings();
        syncMandatoryUpdateGate();
    }

    private void requestInstallerCallbackOverlayAccess() {
        String explanation = "Android가 업데이트 뒤 앱을 자동으로 다시 여는 것을 막고 있어요."
                + " MA는 화면 위에 창을 띄우지 않습니다. 업데이트 후 MA를 다시 열기 위한"
                + " Android 권한만 한 번 허용해 주세요.";
        showUpdate("업데이트 후 MA가 자동으로 다시 열리도록 Android 권한을 한 번 허용해 주세요.");
        if (overlayPermissionDialogShowing || overlayPermissionPromptDismissed) return;
        overlayPermissionDialogShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("업데이트 후 자동 재실행")
                .setMessage(explanation)
                .setPositiveButton("허용 설정", (dialog, which) -> {
                    overlayPermissionDialogShowing = false;
                    overlayPermissionSettingsOpened = true;
                    try {
                        startActivity(AutoUpdateModule.createInstallerCallbackOverlaySettingsIntent(this));
                    } catch (RuntimeException failure) {
                        overlayPermissionSettingsOpened = false;
                        overlayPermissionPromptDismissed = true;
                        showUpdate("Android의 ‘다른 앱 위에 표시’ 설정을 열지 못했습니다.");
                    }
                })
                .setNegativeButton("나중에", (dialog, which) -> {
                    overlayPermissionDialogShowing = false;
                    overlayPermissionPromptDismissed = true;
                })
                .setOnCancelListener(dialog -> {
                    overlayPermissionDialogShowing = false;
                    overlayPermissionPromptDismissed = true;
                })
                .show();
    }

    private void openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls()
                || installPermissionSettingsOpened) return;
        installPermissionSettingsOpened = true;
        try {
            startActivity(AutoUpdateModule.createInstallPermissionSettingsIntent(this));
        } catch (Exception e) {
            showUpdate("Android 설정에서 MA의 출처별 앱 설치를 한 번 허용해야 자동 업데이트됩니다.");
        }
    }

    private void syncMandatoryUpdateGate() {
        if (screen == null || settings == null) return;
        boolean required = settings.pendingUpdateMandatory() && !settings.pendingUpdatePath().isEmpty();
        if (!required) {
            if (mandatoryUpdateOverlay != null) {
                screen.removeView(mandatoryUpdateOverlay);
                mandatoryUpdateOverlay = null;
            }
            return;
        }
        if (mandatoryUpdateOverlay != null) return;
        mandatoryUpdateOverlay = new FrameLayout(this);
        mandatoryUpdateOverlay.setBackgroundColor(0xffffffff);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(28), dp(24), dp(28), dp(24));
        TextView title = new TextView(this);
        title.setText("긴급패치가 필요합니다");
        title.setTextSize(26);
        title.setTypeface(null, 1);
        title.setTextColor(0xff102a2e);
        title.setGravity(Gravity.CENTER);
        panel.addView(title, new LinearLayout.LayoutParams(-1, -2));
        TextView detail = new TextView(this);
        String detailText = AppIdentity.APP_NAME + "을 계속 사용하기 전에 "
                + settings.pendingUpdateVersionName() + " 긴급패치를 설치해야 합니다. "
                + "Android가 설치 확인을 요청하면 화면의 안내를 따라 주세요.";
        String emergencyMessage = settings.pendingUpdateMessage();
        if (!emergencyMessage.isEmpty()) detailText += "\n\n" + emergencyMessage;
        detail.setText(detailText);
        detail.setTextSize(18);
        detail.setTextColor(0xff41535b);
        detail.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(-1, -2);
        detailParams.topMargin = dp(20);
        panel.addView(detail, detailParams);
        Button retry = actionButton("긴급패치 적용");
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(-1, -2);
        retryParams.topMargin = dp(28);
        panel.addView(retry, retryParams);
        retry.setOnClickListener(v -> {
            settings.clearPendingUpdateAwaitingPermission();
            settings.resetPendingUpdateInstallRetryBudget();
            applyUpdate();
        });
        mandatoryUpdateOverlay.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        Button rollback = actionButton("버전 롤백");
        LinearLayout.LayoutParams rollbackParams = new LinearLayout.LayoutParams(-1, -2);
        rollbackParams.topMargin = dp(12);
        panel.addView(rollback, rollbackParams);
        rollback.setOnClickListener(v -> showRollbackVersions());
        screen.addView(mandatoryUpdateOverlay, new FrameLayout.LayoutParams(-1, -1));
        mandatoryUpdateOverlay.bringToFront();
    }

    private void showRollbackVersions() {
        if (!settings.pendingUpdatePath().isEmpty() && !settings.pendingUpdateMandatory()) {
            Toast.makeText(this, "현재 준비된 업데이트를 먼저 마쳐 주세요.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            worker.execute(() -> {
                AutoUpdateModule.RollbackCatalog catalog = null;
                String failure = null;
                try { catalog = autoupdate.getRollbackCatalog(); }
                catch (Exception e) { failure = "롤백 목록을 불러오지 못했습니다. 인터넷 연결을 확인하세요."; }
                AutoUpdateModule.RollbackCatalog found = catalog;
                String error = failure;
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (error != null) {
                        showUpdate(error);
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show();
                    } else if (found == null || found.versions.isEmpty()) {
                        Toast.makeText(this, "롤백할 수 있는 버전이 없습니다.", Toast.LENGTH_LONG).show();
                    } else {
                        String[] labels = new String[found.versions.size()];
                        for (int i = 0; i < labels.length; i++) {
                            AutoUpdateModule.RollbackVersion version = found.versions.get(i);
                            labels[i] = (version.stable ? "★ 안정 버전 · " : "")
                            + version.versionName + " · 롤백 설치 번호 " + version.installVersionCode;
                        }
                        new AlertDialog.Builder(this).setTitle("롤백할 버전 선택")
                                .setItems(labels, (dialog, which) -> confirmRollback(found.versions.get(which)))
                                .setNegativeButton("취소", null).show();
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            Toast.makeText(this, "롤백 목록을 불러오지 못했습니다.", Toast.LENGTH_LONG).show();
        }
    }

    private void confirmRollback(AutoUpdateModule.RollbackVersion version) {
        String label = (version.stable ? "★ 안정 버전 · " : "") + version.versionName;
        new AlertDialog.Builder(this).setTitle("이 버전으로 롤백할까요?")
                .setMessage(label + "을(를) 롤백합니다.")
                .setPositiveButton("롤백", (dialog, which) -> startRollback(version))
                .setNegativeButton("취소", null).show();
    }

    private void startRollback(AutoUpdateModule.RollbackVersion version) {
        if (!updateRunning.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                AutoUpdateModule.Result result = autoupdate.checkAndDownloadRollback(version);
                handler.post(() -> {
                    updateRunning.set(false);
                    if (isFinishing() || isDestroyed()) return;
                    showUpdate("AutoUpdate · " + result.message);
                    if ("update-ready".equals(result.status)) applyUpdate();
                    else Toast.makeText(this, result.message, Toast.LENGTH_LONG).show();
                });
            });
        } catch (RejectedExecutionException e) {
            updateRunning.set(false);
            Toast.makeText(this, "롤백 작업을 시작하지 못했습니다.", Toast.LENGTH_LONG).show();
        }
    }

    private void searchTypedPlaces(EditText input, Button button) {
        String query = input.getText().toString().trim();
        if (query.isEmpty()) {
            input.setError("검색할 장소를 입력해 주세요.");
            return;
        }
        String geminiKey = settings.geminiApiKey();
        String keyId = settings.naverApiKeyId();
        String key = settings.naverApiKey();
        if (geminiKey.trim().isEmpty()) {
            showTypedPlaceSearchFallback(query, "Gemini API 키가 설정되지 않았어요. AI가 검색 결과를 확인하려면 설정에서 키를 저장해 주세요.");
            return;
        }
        if (keyId.trim().isEmpty() || key.trim().isEmpty()) {
            showTypedPlaceSearchFallback(query, "NAVER 지역 검색 키가 설정되지 않았어요. 설정에서 Client ID와 Client Secret을 저장해 주세요.");
            return;
        }
        button.setEnabled(false);
        showConversation("네이버 검색 결과를 AI가 확인하고 있어요.");
        long requestId = typedPlaceSearchSequence.incrementAndGet();
        Runnable deadline = () -> {
            if (!typedPlaceSearchSequence.compareAndSet(requestId, requestId + 1L)) return;
            button.setEnabled(true);
            showTypedPlaceSearchFallback(query,
                    "AI가 네이버 검색 결과를 확인하는 데 시간이 오래 걸려 검색을 마치지 못했어요. 다시 시도해 주세요.");
        };
        handler.postDelayed(deadline, 75_000L);
        try {
            assistantWorker.execute(() -> {
                try {
                    NaverPlaceSearchClient naver = new NaverPlaceSearchClient();
                    List<PlaceCandidate> places = naver.searchForTypedConfirmation(query, query, keyId, key);
                    if (places.isEmpty()) {
                        handler.post(() -> {
                            if (typedPlaceSearchSequence.get() != requestId || isFinishing() || isDestroyed()) return;
                            handler.removeCallbacks(deadline);
                            button.setEnabled(true);
                            if (!query.equals(input.getText().toString().trim())) {
                                showConversation("");
                                return;
                            }
                            showConversation("네이버에서 ‘" + query + "’ 검색 결과를 찾지 못했어요. 어느 시·구의 동네인지 알려주세요.");
                        });
                        return;
                    }
                    GeminiAssistantClient gemini = new GeminiAssistantClient(geminiKey);
                    GeminiAssistantClient.Ranking ranking = gemini.rankTypedSearch(query, places);
                    List<PlaceCandidate> matchingPlaces = new ArrayList<>();
                    for (int index : ranking.eligibleIndexes) {
                        if (index >= 0 && index < places.size()) matchingPlaces.add(places.get(index));
                    }
                    handler.post(() -> {
                        if (typedPlaceSearchSequence.get() != requestId || isFinishing() || isDestroyed()) return;
                        handler.removeCallbacks(deadline);
                        button.setEnabled(true);
                        if (!query.equals(input.getText().toString().trim())) {
                            showConversation("");
                            return;
                        }
                        if (matchingPlaces.isEmpty()) {
                            String type = requestedPlaceType(query);
                            showConversation("‘" + query + "’의 네이버 결과에서 " + type
                                    + " 후보를 확인하지 못했어요. 어느 시·구의 동네인지 함께 입력해 주세요.");
                            return;
                        }
                        showConversation("");
                        showTypedPlaceResults(query, matchingPlaces);
                    });
                } catch (java.io.IOException failure) {
                    handler.post(() -> {
                        if (typedPlaceSearchSequence.get() != requestId || isFinishing() || isDestroyed()) return;
                        handler.removeCallbacks(deadline);
                        button.setEnabled(true);
                        showTypedPlaceSearchFallback(query, failure.getMessage() == null
                                ? "AI와 네이버 장소 검색을 완료하지 못했어요." : failure.getMessage());
                    });
                }
            });
        } catch (RejectedExecutionException failure) {
            handler.removeCallbacks(deadline);
            button.setEnabled(true);
            showConversation("잠깐 뒤 다시 검색해 주세요.");
        }
    }

    private String requestedPlaceType(String query) {
        String compact = query == null ? "" : query.replaceAll("\\s+", "");
        for (String type : new String[]{"피부과", "정형외과", "이비인후과", "산부인과", "소아청소년과",
                "소아과", "치과", "안과", "내과", "비뇨기과", "신경외과", "약국", "병원"}) {
            if (compact.contains(type)) return type;
        }
        return "장소";
    }

    private void showTypedPlaceResults(String query, List<PlaceCandidate> places) {
        if (places == null || places.isEmpty()) return;
        if (places.size() == 1) {
            showTypedPlaceConfirmation(query, places, places.get(0));
            return;
        }
        String[] labels = new String[places.size()];
        for (int i = 0; i < places.size(); i++) {
            PlaceCandidate place = places.get(i);
            String category = place.category == null || place.category.trim().isEmpty()
                    ? "네이버 분류 없음" : "분류: " + place.category;
            labels[i] = place.name + "\n" + place.displayAddress() + "\n" + category;
        }
        new AlertDialog.Builder(this)
                .setTitle("어느 지역의 장소가 맞나요?")
                .setItems(labels, (dialog, index) -> showTypedPlaceConfirmation(query, places, places.get(index)))
                .setNegativeButton("닫기", null)
                .show();
    }

    private void showTypedPlaceConfirmation(String query, List<PlaceCandidate> places, PlaceCandidate place) {
        String category = place.category == null || place.category.trim().isEmpty()
                ? "네이버 분류 없음" : "네이버 분류: " + place.category;
        String medicalType = requestedPlaceType(query);
        boolean specialtyVisible = !"장소".equals(medicalType)
                && place.category != null
                && place.category.replaceAll("\\s+", "").contains(medicalType);
        String note = !"장소".equals(medicalType) && !specialtyVisible
                ? "\n\n네이버 분류에 요청한 진료과가 표시되지 않았어요. 진료과와 주소를 확인해 주세요."
                : "";
        String message = "네이버에서 찾은 후보예요.\n\n" + place.name + "\n" + place.displayAddress()
                + "\n" + category + note + "\n\n이곳이 찾으시는 곳이 맞나요?";
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("장소 확인")
                .setMessage(message)
                .setPositiveButton("맞아요, 길찾기", (shown, which) -> openTypedTransitRoute(place))
                .setNegativeButton(places.size() > 1 ? "다른 후보" : "취소", (shown, which) -> {
                    if (places.size() > 1) showTypedPlaceResults(query, places);
                });
        dialog.show();
    }

    private void showTypedPlaceSearchFallback(String query, String message) {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("장소 검색을 완료하지 못했어요")
                .setMessage(message + "\n\n입력한 검색어 그대로 네이버 지도에서 찾아볼 수 있어요.")
                .setPositiveButton("네이버 지도에서 검색", (shown, which) -> openNaverMapSearch(query))
                .setNegativeButton("닫기", null);
        if (message.contains("인증") || message.contains("권한") || message.contains("설정")) {
            dialog.setNeutralButton("API 설정", (shown, which) -> showSettings());
        }
        dialog.show();
    }

    private void openNaverMapSearch(String query) {
        if (!isNaverMapsInstalled()) {
            new AlertDialog.Builder(this)
                    .setTitle("네이버 지도 설치")
                    .setMessage("네이버 지도 앱을 설치하면 ‘" + query + "’를 바로 검색할 수 있어요.")
                    .setPositiveButton("설치 페이지", (dialog, which) -> openNaverMapsStore())
                    .setNegativeButton("닫기", null)
                    .show();
            return;
        }
        Intent search = new Intent(Intent.ACTION_VIEW, NaverMapLink.search(query))
                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage("com.nhn.android.nmap");
        try {
            startActivity(search);
        } catch (android.content.ActivityNotFoundException | SecurityException failure) {
            showConversation("네이버 지도 검색을 열지 못했어요.");
        }
    }

    private void openTypedTransitRoute(PlaceCandidate place) {
        if (!isNaverMapsInstalled()) {
            new AlertDialog.Builder(this)
                    .setTitle("네이버 지도 설치")
                    .setMessage(place.name + "\n" + place.displayAddress()
                            + "\n네이버 지도 앱을 설치하면 대중교통 길찾기를 열 수 있어요.")
                    .setPositiveButton("설치 페이지", (dialog, which) -> openNaverMapsStore())
                    .setNegativeButton("닫기", null)
                    .show();
            return;
        }
        Intent route = new Intent(Intent.ACTION_VIEW, NaverMapLink.publicTransit(place))
                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage("com.nhn.android.nmap");
        try {
            startActivity(route);
        } catch (android.content.ActivityNotFoundException | SecurityException failure) {
            showConversation("네이버 지도에서 길찾기를 열지 못했어요.");
        }
    }

    private void startVoiceInput() {
        cancelSpeechOutput();
        GeminiLiveAssistantClient activeLive = liveAssistant;
        if (activeLive != null) activeLive.interruptOutput();
        if (recording.get()) return;
        if (finishingRecording.get()) {
            if (microphoneButton != null) microphoneButton.setText("준비 중…");
            showConversation("마이크를 정리하고 있어요. 잠깐 뒤 다시 눌러 주세요.");
            return;
        }
        // A new spoken request takes priority over a slow answer for the previous one.
        destinationFlowGuard.invalidateIf(
                () -> conversation.state() == DestinationConversation.State.SEARCHING,
                () -> {
                    conversation.reset();
                    destinationRequest = "";
                    activeDestinationTaskId = 0L;
                    rejectedPlaces.clear();
                    dialogueMemory.clear();
                });
        if (conversation.expirePendingDestinationIfStale()
                || conversation.state() == DestinationConversation.State.HANDED_OFF) {
            destinationRequest = "";
            activeDestinationTaskId = 0L;
            rejectedPlaces.clear();
            conversation.reset();
            dialogueMemory.clear();
        }
        if (settings.geminiApiKey().trim().isEmpty()) {
            showConversation("설정에서 Gemini API 키를 입력해 주세요.");
            showSettings();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
            showConversation("마이크 권한을 허용한 뒤 말하기 버튼을 다시 눌러 주세요.");
            return;
        }
        clearLiveReplyTimeout();
        activeDialogueInputGeneration = beginNewDialogueInput();
        liveRouteLaunchPending = false;
        try {
            GeminiLiveAssistantClient live = ensureLiveAssistant();
            live.startUserTurn();
            liveVoiceCaptureActive = true;
            recorder.start(live::sendPcmChunk);
            recording.set(true);
            microphoneButton.setText("듣는 중…");
            showConversation("듣고 있어요. 마이크를 누른 채 가까이 말씀해 주세요.");
            handler.removeCallbacks(voiceLevelTick);
            handler.postDelayed(voiceLevelTick, 160L);
            handler.removeCallbacks(maxRecordingTime);
            handler.postDelayed(maxRecordingTime, PcmAudioRecorder.MAX_SECONDS * 1000L);
        } catch (Exception e) {
            recording.set(false);
            liveVoiceCaptureActive = false;
            GeminiLiveAssistantClient live = liveAssistant;
            if (live != null) live.endUserTurn();
            handler.removeCallbacks(voiceLevelTick);
            long failedInputGeneration = activeDialogueInputGeneration;
            finishingRecording.set(true);
            recorder.cancelAsync(() -> handler.post(() -> {
                if (!isCurrentDialogueInput(failedInputGeneration)) return;
                finishingRecording.set(false);
                if (microphoneButton != null) microphoneButton.setText("말하기");
            }));
            String message = e.getMessage() == null ? "마이크를 시작하지 못했습니다." : e.getMessage();
            showConversation(message);
            speak(message);
        }
    }

    private synchronized GeminiLiveAssistantClient ensureLiveAssistant() {
        GeminiLiveAssistantClient existing = liveAssistant;
        if (existing != null) return existing;
        AtomicReference<GeminiLiveAssistantClient> clientRef = new AtomicReference<>();
        GeminiLiveAssistantClient created = new GeminiLiveAssistantClient(settings.geminiApiKey(),
                new GeminiLiveAssistantClient.Listener() {
                    @Override public void onReady() {
                        handler.post(() -> {
                            if (liveAssistant == clientRef.get() && !recording.get() && liveReplyTimeout == null)
                                showConversation("MA가 AI와 연결됐어요. 말하기 버튼을 누르고 말씀해 주세요.");
                        });
                    }

                    @Override public void onInputTranscription(String text) {
                        // Input is streamed as audio to the dialogue model; this transcript is not
                        // sent to a second recognition or interpretation endpoint.
                    }

                    @Override public void onOutputTranscription(String text) {
                        handler.post(() -> {
                            if (liveAssistant == clientRef.get() && !text.isEmpty())
                                showConversation("MA: " + text);
                        });
                    }

                    @Override public void onFunctionCall(String id, String name, JSONObject args) {
                        try {
                            assistantWorker.execute(() -> handleLiveFunctionCall(
                                    clientRef.get(), id, name, args, activeDialogueInputGeneration));
                        } catch (RejectedExecutionException e) {
                            try {
                                JSONObject failure = new JSONObject().put("ok", false)
                                        .put("message", "MA가 다른 요청을 처리 중이에요. 잠시 뒤 다시 말씀해 주세요.");
                                GeminiLiveAssistantClient active = clientRef.get();
                                if (active != null) active.sendToolResponse(id, name, failure);
                            } catch (Exception ignored) { }
                        }
                    }

                    @Override public void onTurnComplete() {
                        GeminiLiveAssistantClient active = clientRef.get();
                        if (active == null) return;
                        String userText = active.latestInputTranscript();
                        String assistantText = active.latestOutputTranscript();
                        if (!userText.isEmpty()) dialogueMemory.addUser(userText);
                        if (!assistantText.isEmpty()) dialogueMemory.addAssistant(assistantText);
                        boolean openRoute = liveRouteLaunchPending;
                        liveRouteLaunchPending = false;
                        handler.post(() -> {
                            if (liveAssistant != active || isFinishing() || isDestroyed()) return;
                            boolean wasWaiting = liveReplyTimeout != null;
                            clearLiveReplyTimeout();
                            if (openRoute) openConfirmedTransitRoute();
                            else if (!assistantText.isEmpty()) showConversation("MA: " + assistantText);
                            else if (wasWaiting) showConversation("AI 답변을 받지 못했어요. 다시 말씀해 주세요.");
                        });
                    }

                    @Override public void onError(String message) {
                        GeminiLiveAssistantClient failed = clientRef.get();
                        handler.post(() -> {
                            if (liveAssistant != failed || isFinishing() || isDestroyed()) return;
                            clearLiveReplyTimeout();
                            liveAssistant = null;
                            if (recording.get()) cancelVoiceInput();
                            if (failed != null) failed.close();
                            showConversation(message);
                        });
                    }
                });
        clientRef.set(created);
        liveAssistant = created;
        created.connect();
        return created;
    }

    /** Ends the held microphone turn after its final PCM frame; no completed recording is uploaded. */
    private void finishLiveVoiceInput() {
        if (!liveVoiceCaptureActive || !recording.get() || !finishingRecording.compareAndSet(false, true)) return;
        if (!recording.compareAndSet(true, false)) {
            finishingRecording.set(false);
            return;
        }
        handler.removeCallbacks(maxRecordingTime);
        handler.removeCallbacks(voiceLevelTick);
        if (microphoneButton != null) microphoneButton.setText("말하기");
        showConversation("AI가 말씀을 듣고 답하고 있어요.");
        long inputGeneration = activeDialogueInputGeneration;
        GeminiLiveAssistantClient live = liveAssistant;
        clearLiveReplyTimeout();
        liveReplyTimeout = () -> {
            liveReplyTimeout = null;
            if (!isCurrentDialogueInput(inputGeneration) || liveAssistant != live) return;
            liveAssistant = null;
            liveRouteLaunchPending = false;
            beginNewDialogueInput();
            if (live != null) live.close();
            sayAndShow("AI 답변이 늦어지고 있어요. 다시 말씀해 주세요.");
        };
        handler.postDelayed(liveReplyTimeout, LIVE_REPLY_TIMEOUT_MS);
        try {
            assistantWorker.execute(() -> {
                boolean capturedSignal = false;
                String captureError = null;
                try { capturedSignal = recorder.stopStreaming(); }
                catch (Exception e) { captureError = e.getMessage(); }
                if (live != null) live.endUserTurn();
                liveVoiceCaptureActive = false;
                finishingRecording.set(false);
                if (!isCurrentDialogueInput(inputGeneration)) return;
                if (!capturedSignal) {
                    String message = captureError == null || captureError.trim().isEmpty()
                            ? "목소리가 잘 들어오지 않았어요. 마이크를 누르고 조금 더 크게 말씀해 주세요."
                            : messageForAssistantError(new java.io.IOException(captureError));
                    handler.post(() -> {
                        if (!isCurrentDialogueInput(inputGeneration) || liveReplyTimeout == null) return;
                        clearLiveReplyTimeout();
                        showConversation(message);
                    });
                }
            });
        } catch (RejectedExecutionException e) {
            liveVoiceCaptureActive = false;
            finishingRecording.set(false);
            recorder.cancelAsync();
            if (live != null) live.endUserTurn();
            clearLiveReplyTimeout();
            sayAndShow("AI 대화를 마치지 못했어요. 다시 말씀해 주세요.");
        }
    }

    private void clearLiveReplyTimeout() {
        if (liveReplyTimeout != null) handler.removeCallbacks(liveReplyTimeout);
        liveReplyTimeout = null;
    }

    private void handleLiveFunctionCall(GeminiLiveAssistantClient live, String id, String name,
                                        JSONObject args, long inputGeneration) {
        if (live == null || id == null || id.trim().isEmpty()) return;
        JSONObject result = new JSONObject();
        try {
            if (!isCurrentDialogueInput(inputGeneration)) {
                result.put("ok", false).put("reason", "request-cancelled")
                        .put("navigation_allowed", false).put("say", "새 요청으로 바뀌었어요.");
                live.sendToolResponse(id, name, result);
                return;
            }
            if ("search_places".equals(name)) {
                if (!assistantKeysConfigured()) {
                    result.put("ok", false).put("reason", "place-search-not-configured")
                            .put("say", "장소를 검색하려면 MA 설정에 네이버 장소 검색 키를 등록해 주세요.");
                    live.sendToolResponse(id, name, result);
                    return;
                }
                String request = args.optString("request", "").trim();
                String query = args.optString("query", "").trim();
                String scope = args.optString("scope", "new");
                String utterance = live.latestInputTranscript();
                boolean refine = "refine".equalsIgnoreCase(scope) && activeDestinationTaskId > 0L;
                String previousRequest = refine ? destinationRequest : "";
                String resolvedRequest = NaverPlaceRelevance.resolveActiveRequest(previousRequest, utterance, request);
                String resolvedQuery = NaverPlaceRelevance.resolveSearchQuery(
                        previousRequest, utterance, resolvedRequest, query);
                String issue = request.isEmpty() || query.isEmpty()
                        ? "destination-required"
                        : NaverPlaceRelevance.preflight(resolvedRequest, resolvedQuery, utterance, previousRequest);
                if (!issue.isEmpty()) {
                    result.put("ok", false).put("reason", issue).put("say", messageForUnverifiedPlace(issue));
                    live.sendToolResponse(id, name, result);
                    return;
                }
                long taskId;
                if (refine) taskId = activeDestinationTaskId;
                else {
                    taskId = destinationTaskSequence.incrementAndGet();
                    rejectedPlaces.clear();
                }
                destinationRequest = resolvedRequest;
                activeDestinationTaskId = taskId;
                conversation.beginSearch();
                List<PlaceCandidate> fetched = new NaverPlaceSearchClient().search(
                        resolvedQuery, settings.naverApiKeyId(), settings.naverApiKey());
                List<PlaceCandidate> notRejected = rejectedPlaces.exclude(taskId, resolvedRequest, fetched);
                NaverPlaceRelevance.Result filtered = NaverPlaceRelevance.filter(
                        resolvedRequest, resolvedQuery, utterance, notRejected);
                if (!isCurrentDialogueInput(inputGeneration)) {
                    result.put("ok", false).put("reason", "request-cancelled").put("say", "새 요청으로 바뀌었어요.");
                    live.sendToolResponse(id, name, result);
                    return;
                }
                if (!filtered.accepted()) {
                    liveVerifiedTaskId = taskId;
                    result.put("ok", false).put("reason", filtered.rejectionReason)
                            .put("say", messageForUnverifiedPlace(filtered.rejectionReason));
                    live.sendToolResponse(id, name, result);
                    return;
                }
                List<PlaceCandidate> verified = new ArrayList<>();
                for (int sourceIndex : filtered.indexes) {
                    if (sourceIndex < 0 || sourceIndex >= notRejected.size() || verified.size() >= 5) continue;
                    PlaceCandidate place = notRejected.get(sourceIndex);
                    verified.add(place);
                }
                liveVerifiedTaskId = taskId;
                if (verified.isEmpty()) {
                    result.put("ok", false).put("reason", "no-verified-candidate")
                            .put("say", messageForUnverifiedPlace("no-verified-candidate"));
                    live.sendToolResponse(id, name, result);
                    return;
                }
                PlaceCandidate selected = verified.get(0);
                String ask = conversation.confirm(selected);
                result.put("ok", true).put("request", resolvedRequest)
                        .put("candidate", new JSONObject().put("name", selected.name)
                                .put("category", selected.category).put("address", selected.displayAddress()))
                        .put("ask_user", ask).put("navigation_allowed", false)
                        .put("instruction", "Ask whether this exact, highest-ranked verified candidate is the desired place. Wait for the user's next spoken answer before any other tool call.");
                handler.post(() -> {
                    if (isCurrentDialogueInput(inputGeneration)) showConversation(selected.confirmationDetails());
                });
                live.sendToolResponse(id, name, result);
                return;
            }

            if ("confirm_destination".equals(name)) {
                PlaceCandidate candidate = conversation.candidate();
                String intent = args.optString("intent", "unclear");
                String utterance = live.latestInputTranscript();
                if (conversation.state() != DestinationConversation.State.AWAITING_CONFIRMATION
                        || candidate == null || liveVerifiedTaskId != activeDestinationTaskId) {
                    result.put("ok", false).put("status", "no-pending-candidate")
                            .put("navigation_allowed", false).put("say", "확인할 장소가 없어요. 목적지를 다시 말씀해 주세요.");
                } else {
                    DestinationConversation.Reply reply = conversation.replyToConfirmation(utterance);
                    if (reply == DestinationConversation.Reply.UNCLEAR)
                        reply = conversation.applyAssistantConfirmation(intent, utterance);
                    if (reply == DestinationConversation.Reply.YES) {
                        liveRouteLaunchPending = true;
                        result.put("ok", true).put("status", "confirmed").put("name", candidate.name)
                                .put("navigation_allowed", true).put("say", "확인했어요. 대중교통 길찾기를 열게요.");
                    } else if (reply == DestinationConversation.Reply.NO
                            || reply == DestinationConversation.Reply.CORRECTION) {
                        rejectedPlaces.reject(activeDestinationTaskId, destinationRequest, candidate);
                        result.put("ok", true).put("status", reply == DestinationConversation.Reply.NO
                                        ? "rejected" : "correction")
                                .put("navigation_allowed", false)
                                .put("say", "이 후보를 제외했어요. 같은 장소를 되묻지 말고 다른 조건을 확인하세요.");
                    } else if (reply == DestinationConversation.Reply.CANCELLED
                            || reply == DestinationConversation.Reply.ABORTED) {
                        destinationRequest = "";
                        activeDestinationTaskId = 0L;
                        liveVerifiedTaskId = 0L;
                        rejectedPlaces.clear();
                        result.put("ok", true).put("status", "cancelled")
                                .put("navigation_allowed", false).put("say", "목적지 찾기를 끝냈어요.");
                    } else {
                        result.put("ok", false).put("status", "unclear")
                                .put("navigation_allowed", false).put("say", "길찾기는 시작하지 않았어요. 한 번만 짧게 확인해 주세요.");
                    }
                }
                live.sendToolResponse(id, name, result);
                return;
            }

            result.put("ok", false).put("reason", "unknown-tool").put("navigation_allowed", false);
            live.sendToolResponse(id, name, result);
        } catch (Exception e) {
            try {
                result.put("ok", false).put("reason", "local-operation-failed")
                        .put("say", "장소를 처리하지 못했어요. 지역과 장소 종류를 함께 다시 말씀해 주세요.")
                        .put("navigation_allowed", false);
                live.sendToolResponse(id, name, result);
            } catch (Exception ignored) { }
        }
    }

    private void finishVoiceInput() {
        if (liveVoiceCaptureActive) finishLiveVoiceInput();
        else if (recording.get()) cancelVoiceInput();
    }

    private void cancelVoiceInput() {
        if (!recording.compareAndSet(true, false)) return;
        boolean liveTurn = liveVoiceCaptureActive;
        GeminiLiveAssistantClient live = liveAssistant;
        liveVoiceCaptureActive = false;
        finishingRecording.set(true);
        handler.removeCallbacks(maxRecordingTime);
        handler.removeCallbacks(voiceLevelTick);
        recorder.stopCapture();
        if (microphoneButton != null) microphoneButton.setText("말하기");
        showConversation("음성 입력을 취소했어요.");
        recorder.cancelAsync(() -> {
            if (liveTurn && live != null) live.endUserTurn();
            handler.post(() -> finishingRecording.set(false));
        });
    }

    private long beginNewDialogueInput() {
        GeminiAssistantClient previous;
        long generation;
        synchronized (assistantRequestLock) {
            generation = dialogueInputGeneration.incrementAndGet();
            previous = activeAssistantClient.getAndSet(null);
        }
        if (previous != null) previous.cancel();
        return generation;
    }

    private GeminiAssistantClient beginAssistantRequest(long inputGeneration) {
        GeminiAssistantClient client = new GeminiAssistantClient(settings.geminiApiKey());
        GeminiAssistantClient previous;
        synchronized (assistantRequestLock) {
            if (inputGeneration != dialogueInputGeneration.get() || isFinishing() || isDestroyed()) return null;
            previous = activeAssistantClient.getAndSet(client);
        }
        if (previous != null && previous != client) previous.cancel();
        return client;
    }

    private void endAssistantRequest(GeminiAssistantClient client) {
        if (client != null) activeAssistantClient.compareAndSet(client, null);
    }

    private void cancelActiveAssistantRequest() {
        GeminiAssistantClient active;
        synchronized (assistantRequestLock) {
            active = activeAssistantClient.getAndSet(null);
        }
        if (active != null) active.cancel();
    }

    private void handleTranscript(String transcript, long inputGeneration) {
        handleTranscript(transcript, inputGeneration, null, null);
    }

    private void handleTranscript(String transcript, long inputGeneration,
                                  String audioConfirmationIntent,
                                  GeminiAssistantClient.Interpretation audioInterpretation) {
        if (!isCurrentDialogueInput(inputGeneration)) return;
        if (conversation.expirePendingDestinationIfStale()) {
            destinationRequest = "";
            activeDestinationTaskId = 0L;
            rejectedPlaces.clear();
            dialogueMemory.clear();
        }
        if (transcript == null || transcript.trim().isEmpty()) {
            sayAndShow("말씀을 알아듣지 못했어요. 다시 말씀해 주세요.");
            return;
        }
        if (DestinationConversation.isExplicitStop(transcript)
                && (conversation.state() != DestinationConversation.State.IDLE || !destinationRequest.isEmpty())) {
            conversation.reset();
            destinationRequest = "";
            activeDestinationTaskId = 0L;
            dialogueMemory.clear();
            rejectedPlaces.clear();
            sayAndShow("알겠습니다. 목적지 찾기를 끝냈어요. 길찾기는 시작하지 않았습니다.");
            return;
        }
        List<AssistantDialogueMemory.Turn> priorTurns = dialogueMemory.snapshot();
        dialogueMemory.addUser(transcript);
        if (conversation.state() == DestinationConversation.State.AWAITING_CONFIRMATION) {
            PlaceCandidate candidateBeingConfirmed = conversation.candidate();
            DestinationConversation.Reply reply = conversation.replyToConfirmation(transcript);
            if (reply == DestinationConversation.Reply.UNCLEAR && assistantKeysConfigured()) {
                if (audioConfirmationIntent != null && !audioConfirmationIntent.isEmpty()) {
                    reply = conversation.applyAssistantConfirmation(audioConfirmationIntent, transcript);
                } else {
                PlaceCandidate pending = candidateBeingConfirmed;
                try {
                    GeminiAssistantClient client = beginAssistantRequest(inputGeneration);
                    if (client == null) return;
                    String intent;
                    try {
                        intent = client.classifyConfirmation(destinationRequest, pending, transcript, priorTurns);
                    } finally {
                        endAssistantRequest(client);
                    }
                        if (!isCurrentDialogueInput(inputGeneration)) return;
                        reply = conversation.applyAssistantConfirmation(intent, transcript);
                } catch (Exception e) {
                    if (!isCurrentDialogueInput(inputGeneration)) return;
                    sayAndShow("말씀을 판단하지 못했어요. 다시 한 번 말씀해 주세요.");
                    return;
                }
                }
            }
            if (reply == DestinationConversation.Reply.YES) {
                handler.post(() -> {
                    if (isCurrentDialogueInput(inputGeneration)) openConfirmedTransitRoute();
                });
            } else if (reply == DestinationConversation.Reply.NO) {
                rejectedPlaces.reject(activeDestinationTaskId, destinationRequest, candidateBeingConfirmed);
                sayAndShow("알겠습니다. 이 후보는 제외할게요. 길찾기는 시작하지 않았어요. 원하시면 같은 조건에서 다른 곳을 찾아드릴게요.");
            } else if (reply == DestinationConversation.Reply.CANCELLED) {
                destinationRequest = "";
                activeDestinationTaskId = 0L;
                dialogueMemory.clear();
                rejectedPlaces.clear();
                sayAndShow("알겠습니다. 목적지 찾기를 끝냈어요. 길찾기는 시작하지 않았습니다.");
            } else if (reply == DestinationConversation.Reply.CORRECTION) {
                rejectedPlaces.reject(activeDestinationTaskId, destinationRequest, candidateBeingConfirmed);
                sayAndShow("알겠습니다. 말씀하신 새 조건으로 다시 찾을게요.");
                searchDestination(transcript, destinationRequest, priorTurns, inputGeneration);
            } else if (reply == DestinationConversation.Reply.ABORTED) {
                destinationRequest = "";
                activeDestinationTaskId = 0L;
                rejectedPlaces.clear();
                dialogueMemory.clear();
                sayAndShow("죄송해요. 목적지를 확인하지 못했어요. 길찾기는 시작하지 않았습니다. 원하시는 목적지를 다시 말씀해 주세요.");
            } else {
                sayAndShow("가려는 곳이면 네, 다른 곳이면 새로 말씀해 주세요.");
            }
            return;
        }
        if (conversation.state() == DestinationConversation.State.AWAITING_SELECTION) {
            String confirmation = conversation.selectByVoice(transcript);
            if (confirmation != null) {
                showPlaceConfirmation(conversation.candidate(), confirmation);
                return;
            }
            int matched = matchChoiceByName(transcript);
            if (matched >= 0) {
                List<PlaceCandidate> choices = conversation.choices();
                confirmation = conversation.confirm(choices.get(matched));
                showPlaceConfirmation(conversation.candidate(), confirmation);
                return;
            }
            searchDestination(transcript, destinationRequest, priorTurns, inputGeneration, audioInterpretation);
            return;
        }
        searchDestination(transcript, destinationRequest, priorTurns, inputGeneration, audioInterpretation);
    }

    private void searchDestination(String transcript, String previousRequest,
                                   List<AssistantDialogueMemory.Turn> priorTurns,
                                   long inputGeneration) {
        searchDestination(transcript, previousRequest, priorTurns, inputGeneration, null);
    }

    private void searchDestination(String transcript, String previousRequest,
                                   List<AssistantDialogueMemory.Turn> priorTurns,
                                   long inputGeneration,
                                   GeminiAssistantClient.Interpretation audioInterpretation) {
        String context = previousRequest == null ? "" : previousRequest.trim();
        String utterance = transcript == null ? "" : transcript.trim();
        String completeRequest = DestinationContext.combine(context, utterance);
        long flowGeneration = destinationFlowGuard.begin(() -> {
            destinationRequest = completeRequest;
            conversation.beginSearch();
        });
        if (!assistantKeysConfigured()) {
            postConversation("설정에서 Gemini API 키와 NAVER API HUB 장소 검색 키를 입력해 주세요.");
            handler.post(this::showSettings);
            return;
        }
        postConversation("말씀하신 뜻과 장소를 확인하고 있어요.");
        try {
            assistantWorker.execute(() -> {
                GeminiAssistantClient gemini = beginAssistantRequest(inputGeneration);
                if (gemini == null) return;
                try {
                    GeminiAssistantClient.Interpretation interpreted = audioInterpretation == null
                            ? gemini.interpret(context, utterance, priorTurns) : audioInterpretation;
                    String flowContext = "new".equals(interpreted.requestAction) ? "" : context;
                    String resolvedRequest = NaverPlaceRelevance.resolveActiveRequest(
                            flowContext, utterance, interpreted.resolvedRequest);
                    long requestId = activeDestinationTaskId;
                    if (!"conversation".equals(interpreted.kind)
                            && (requestId <= 0L || context.isEmpty() || "new".equals(interpreted.requestAction))) {
                        requestId = destinationTaskSequence.incrementAndGet();
                    }
                    final long taskId = requestId;
                    if (!"search".equals(interpreted.kind)) {
                        String message = interpreted.reply.isEmpty()
                                ? "어느 동네에서 어떤 장소를 찾을지 말씀해 주세요." : interpreted.reply;
                        finishDestinationFlow(flowGeneration, inputGeneration, () -> {
                            conversation.reset();
                            destinationRequest = "clarify".equals(interpreted.kind)
                                    ? resolvedRequest : "";
                            activeDestinationTaskId = "clarify".equals(interpreted.kind) ? taskId : 0L;
                            if (!"clarify".equals(interpreted.kind)) rejectedPlaces.clear();
                            sayAndShow(message);
                        });
                        return;
                    }
                    String searchQuery = NaverPlaceRelevance.resolveSearchQuery(
                            flowContext, utterance, resolvedRequest, interpreted.searchQuery);
                    String issue = NaverPlaceRelevance.preflight(
                            resolvedRequest, searchQuery, utterance, flowContext);
                    if (!issue.isEmpty()) {
                        String message = messageForUnverifiedPlace(issue);
                        finishDestinationFlow(flowGeneration, inputGeneration, () -> {
                            conversation.reset();
                            destinationRequest = resolvedRequest;
                            activeDestinationTaskId = taskId;
                            sayAndShow(message);
                        });
                        return;
                    }
                    List<PlaceCandidate> searchResults = new NaverPlaceSearchClient().search(
                            searchQuery, settings.naverApiKeyId(), settings.naverApiKey());
                    List<PlaceCandidate> places = rejectedPlaces.exclude(taskId, resolvedRequest, searchResults);
                    if (places.isEmpty()) {
                        finishDestinationFlow(flowGeneration, inputGeneration, () -> {
                            conversation.reset();
                            destinationRequest = resolvedRequest;
                            activeDestinationTaskId = taskId;
                            String message = searchResults.isEmpty()
                                    ? "말씀하신 조건에 맞는 장소를 찾지 못했어요. 동네와 장소를 다시 말씀해 주세요."
                                    : "이미 확인한 후보만 남아 있어요. 지역이나 장소 조건을 바꿔 말씀해 주세요.";
                            sayAndShow(message);
                        });
                        return;
                    }
                    GeminiAssistantClient.Ranking ranking = gemini.rank(resolvedRequest,
                            searchQuery, utterance, places);
                    finishDestinationFlow(flowGeneration, inputGeneration, () -> {
                        destinationRequest = resolvedRequest;
                        activeDestinationTaskId = taskId;
                        if ("confirm".equals(ranking.action)) {
                            String question = conversation.confirm(places.get(ranking.index));
                            showPlaceConfirmation(conversation.candidate(), question);
                        } else if ("choose".equals(ranking.action) && ranking.eligibleIndexes.size() > 1) {
                            List<PlaceCandidate> eligible = new ArrayList<>();
                            for (int index : ranking.eligibleIndexes) eligible.add(places.get(index));
                            List<String> options = conversation.offerChoices(eligible);
                            String prompt = "비슷한 곳이 몇 군데 있어요. 번호나 장소 이름을 말씀해 주세요. "
                                    + String.join(". ", options);
                            sayAndShow(prompt, prompt + "\n" + String.join("\n", conversation.choiceDetails()));
                        } else {
                            conversation.reset();
                            destinationRequest = "";
                            activeDestinationTaskId = 0L;
                            rejectedPlaces.clear();
                            sayAndShow(messageForUnverifiedPlace(ranking.rejectionReason));
                        }
                    });
                } catch (Exception e) {
                    String message = messageForAssistantError(e);
                    finishDestinationFlow(flowGeneration, inputGeneration, () -> {
                        conversation.reset();
                        sayAndShow(message);
                    });
                } finally {
                    endAssistantRequest(gemini);
                }
            });
        } catch (RejectedExecutionException e) {
            finishDestinationFlow(flowGeneration, inputGeneration, () -> {
                conversation.reset();
                sayAndShow("목적지를 찾지 못했어요. 잠시 후 다시 말씀해 주세요.");
            });
        }
    }

    private boolean isCurrentDestinationFlow(long generation) {
        return destinationFlowGuard.isCurrent(generation) && !isFinishing() && !isDestroyed();
    }

    private boolean isCurrentDialogueInput(long generation) {
        return generation == dialogueInputGeneration.get() && !isFinishing() && !isDestroyed();
    }

    private boolean finishDestinationFlow(long generation, long inputGeneration, Runnable action) {
        if (!isCurrentDialogueInput(inputGeneration)) return false;
        return destinationFlowGuard.applyIfCurrent(generation, () -> {
            if (isCurrentDialogueInput(inputGeneration)) action.run();
        });
    }

    private boolean assistantKeysConfigured() {
        return !settings.geminiApiKey().trim().isEmpty()
                && !settings.naverApiKeyId().trim().isEmpty()
                && !settings.naverApiKey().trim().isEmpty();
    }

    private void openConfirmedTransitRoute() {
        PlaceCandidate destination = conversation.candidate();
        if (destination == null) {
            conversation.reset();
            sayAndShow("확인한 목적지가 없습니다. 다시 말씀해 주세요.");
            return;
        }
        if (!isNaverMapsInstalled()) {
            conversation.reset();
            openNaverMapsStore();
            sayAndShow("네이버 지도 앱이 없어 길찾기를 열지 못했어요. 설치한 뒤 다시 말씀해 주세요.");
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, NaverMapLink.publicTransit(destination));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.setPackage("com.nhn.android.nmap");
            if (getPackageManager().queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).isEmpty()) {
                conversation.reset();
                sayAndShow("네이버 지도에서 대중교통 길찾기를 열지 못했어요. 앱을 업데이트한 뒤 다시 시도해 주세요.");
                return;
            }
            startActivity(intent);
            conversation.markHandedOff();
            destinationRequest = "";
            activeDestinationTaskId = 0L;
            rejectedPlaces.clear();
            sayAndShow(destination.name + " 대중교통 길찾기를 네이버 지도로 보냈어요. 경로 화면을 확인해 주세요.");
            dialogueMemory.clear();
        } catch (Exception e) {
            conversation.reset();
            sayAndShow("네이버 지도로 길찾기를 보내지 못했어요. 앱을 확인한 뒤 다시 시도해 주세요.");
        }
    }

    private boolean isNaverMapsInstalled() {
        try {
            getPackageManager().getPackageInfo("com.nhn.android.nmap", 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void openNaverMapsStore() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=com.nhn.android.nmap")));
        } catch (Exception noMarketApp) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=com.nhn.android.nmap")));
            } catch (Exception noBrowser) {
                // The spoken setup prompt remains available if neither store nor browser can open.
            }
        }
    }

    private void openKakaoTaxi() {
        try {
            Intent app = getPackageManager().getLaunchIntentForPackage("com.kakao.taxi");
            if (app != null) startActivity(app);
            else startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=com.kakao.taxi")));
        } catch (Exception e) {
            sayAndShow("택시 앱을 열지 못했습니다.");
        }
    }

    private int matchChoiceByName(String transcript) {
        String normalized = transcript == null ? "" : transcript.replaceAll("\\s+", "");
        List<PlaceCandidate> items = conversation.choices();
        for (int i = 0; i < items.size(); i++) {
            if (normalized.contains(items.get(i).name.replaceAll("\\s+", ""))) return i;
        }
        return -1;
    }

    private String messageForAssistantError(Exception error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof java.net.SocketTimeoutException)
                return "AI 응답이 늦어졌어요. 인터넷 연결을 확인한 뒤 다시 말씀해 주세요.";
            if (cause instanceof java.net.UnknownHostException || cause instanceof java.net.ConnectException)
                return "인터넷 연결이 끊겼어요. 연결을 확인한 뒤 다시 말씀해 주세요.";
            cause = cause.getCause();
        }
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) return "AI 연결이 잠시 끊겼어요. 다시 말씀해 주세요.";
        return message;
    }

    private void showConversation(String message) {
        if (conversationStatus == null) return;
        conversationStatus.setText(message);
        conversationStatus.setVisibility(View.VISIBLE);
    }

    private void postConversation(String message) {
        handler.post(() -> {
            if (!isFinishing() && !isDestroyed()) showConversation(message);
        });
    }

    private void sayAndShow(String message) { sayAndShow(message, message); }

    private void sayAndShow(String spokenMessage, String visibleMessage) {
        dialogueMemory.addAssistant(spokenMessage);
        postConversation(visibleMessage);
        // Gemini Live speaks the answer itself; Android TTS here would duplicate the AI voice.
        if (liveAssistant == null) speak(spokenMessage);
    }

    private void showPlaceConfirmation(PlaceCandidate candidate, String question) {
        if (candidate == null) {
            sayAndShow("장소를 확인하지 못했어요. 다시 말씀해 주세요.");
            return;
        }
        sayAndShow(question, candidate.confirmationDetails());
    }

    private String messageForUnverifiedPlace(String reason) {
        if ("destination-required".equals(reason))
            return "동네만 들렸어요. 그 동네에서 병원이나 가게처럼 찾으시는 곳도 말씀해 주세요.";
        if ("area-required".equals(reason)) return "어느 동네에서 찾을지 말씀해 주세요.";
        if ("area-clarification-required".equals(reason))
            return "지역을 정확히 확인할게요. 시와 구를 함께 말씀해 주세요.";
        if ("qualification-unverified".equals(reason))
            return "검색 정보만으로 전문의 여부를 확인할 수 없어요. 확인할 수 있는 병원 이름이나 조건을 말씀해 주세요.";
        if ("category-not-verified".equals(reason))
            return "검색 결과에서 요청하신 진료과가 확인되지 않았어요. 시·구와 동네를 함께 입력하거나 병원 이름을 입력해 주세요.";
        if ("area-not-matched".equals(reason))
            return "검색 결과가 말씀하신 동네와 맞지 않아요. 동네를 다시 말씀해 주세요.";
        return "검색 결과에서 요청하신 조건에 맞는 장소를 확인하지 못했어요. 다른 이름이나 동네를 말씀해 주세요.";
    }

    private void speak(String message) {
        speechGeneration.incrementAndGet();
        stopSpeechPlayback();
        speakWithAndroid(message);
    }

    private void speakWithAndroid(String message) {
        if (speechReady && speech != null && !isFinishing() && !isDestroyed())
            speech.speak(message, TextToSpeech.QUEUE_FLUSH, null, "ma-response");
    }

    private void playClovaSpeech(byte[] audio, String fallbackText, long generation) {
        stopSpeechPlayback();
        try {
            clovaAudioFile = File.createTempFile("ma-voice-", ".mp3", getCacheDir());
            try (FileOutputStream output = new FileOutputStream(clovaAudioFile)) { output.write(audio); }
            MediaPlayer player = new MediaPlayer();
            clovaPlayer = player;
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDataSource(clovaAudioFile.getAbsolutePath());
            player.setOnCompletionListener(completed -> stopSpeechPlayback());
            player.setOnErrorListener((failed, what, extra) -> {
                boolean shouldFallback = generation == speechGeneration.get();
                clovaVoiceRetryAfterMillis = System.currentTimeMillis() + 60_000;
                stopSpeechPlayback();
                if (shouldFallback) speakWithAndroid(fallbackText);
                return true;
            });
            player.setOnPreparedListener(prepared -> {
                if (generation == speechGeneration.get() && !isFinishing() && !isDestroyed()) prepared.start();
                else stopSpeechPlayback();
            });
            player.prepareAsync();
        } catch (Exception e) {
            clovaVoiceRetryAfterMillis = System.currentTimeMillis() + 60_000;
            stopSpeechPlayback();
            speakWithAndroid(fallbackText);
        }
    }

    private void cancelSpeechOutput() {
        speechGeneration.incrementAndGet();
        if (Looper.myLooper() == Looper.getMainLooper()) stopSpeechPlayback();
        else handler.post(this::stopSpeechPlayback);
    }

    private void stopSpeechPlayback() {
        if (speech != null) speech.stop();
        if (clovaPlayer != null) {
            MediaPlayer player = clovaPlayer;
            clovaPlayer = null;
            player.setOnCompletionListener(null);
            player.setOnErrorListener(null);
            player.setOnPreparedListener(null);
            try { if (player.isPlaying()) player.stop(); } catch (IllegalStateException ignored) { }
            player.release();
        }
        if (clovaAudioFile != null) {
            clovaAudioFile.delete();
            clovaAudioFile = null;
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_AUDIO && (grantResults.length == 0
                || grantResults[0] != PackageManager.PERMISSION_GRANTED)) {
            sayAndShow("음성 대화를 하려면 마이크 권한이 필요해요. 권한을 허용한 뒤 다시 눌러 주세요.");
        } else if (requestCode == REQUEST_AUDIO) {
            sayAndShow("마이크 권한을 허용했어요. 버튼을 누른 채 말씀해 주세요.");
        }
    }

    private void showSettings() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18), dp(8), dp(18), dp(4));

        Button geminiKeyStatus = credentialStatusButton("제미나이 API 키", settings.geminiApiKey());
        EditText geminiKey = credentialInput();
        form.addView(geminiKeyStatus, actionParams());
        form.addView(geminiKey);

        Button naverIdStatus = credentialStatusButton("네이버 API 키", settings.naverApiKeyId());
        EditText naverId = credentialInput();
        form.addView(naverIdStatus, actionParams());
        form.addView(naverId);

        Button naverSecretStatus = credentialStatusButton("네이버 PW 키", settings.naverApiKey());
        EditText naverSecret = credentialInput();
        geminiKeyStatus.setOnClickListener(v -> toggleCredentialInput(geminiKey, naverId, naverSecret));
        naverIdStatus.setOnClickListener(v -> toggleCredentialInput(naverId, geminiKey, naverSecret));
        naverSecretStatus.setOnClickListener(v -> toggleCredentialInput(naverSecret, geminiKey, naverId));
        form.addView(naverSecretStatus, actionParams());
        form.addView(naverSecret);

        Button moreSettings = actionButton("더보기");
        form.addView(moreSettings, actionParams());
        LinearLayout advancedSettings = new LinearLayout(this);
        advancedSettings.setOrientation(LinearLayout.VERTICAL);
        advancedSettings.setVisibility(View.GONE);
        moreSettings.setOnClickListener(v -> {
            boolean show = advancedSettings.getVisibility() != View.VISIBLE;
            advancedSettings.setVisibility(show ? View.VISIBLE : View.GONE);
            moreSettings.setText(show ? "접기" : "더보기");
        });

        Button importSavedApiSettings = actionButton("저장된 설정 불러오기");
        importSavedApiSettings.setOnClickListener(v -> loadAutomaticSettings());
        advancedSettings.addView(importSavedApiSettings, actionParams());
        Button importApiSettings = actionButton("다른 설정 파일 가져오기");
        importApiSettings.setOnClickListener(v -> openApiSettingsBackup());
        advancedSettings.addView(importApiSettings, actionParams());
        CheckBox clearAssistantKeys = new CheckBox(this);
        clearAssistantKeys.setText("API 키 삭제");
        advancedSettings.addView(clearAssistantKeys);

        EditText repository = field("AutoSync 저장소", settings.repository(), InputType.TYPE_CLASS_TEXT);
        advancedSettings.addView(repository);
        EditText token = field("GitHub 토큰", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setTransformationMethod(PasswordTransformationMethod.getInstance());
        if (!settings.githubToken().isEmpty()) token.setHint("새 토큰 입력");
        advancedSettings.addView(token);
        CheckBox clearToken = new CheckBox(this);
        clearToken.setText("GitHub 토큰 삭제");
        advancedSettings.addView(clearToken);
        EditText update = field("AutoUpdate 주소", settings.updateManifestUrl(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        advancedSettings.addView(update);
        TextView versionInfo = statusText();
        versionInfo.setText("현재 버전 " + installedVersionText());
        advancedSettings.addView(versionInfo);
        settingsUpdateStatus = statusText();
        settingsUpdateStatus.setText("업데이트 상태");
        advancedSettings.addView(settingsUpdateStatus);
        Button checkUpdate = actionButton("최신 버전 확인");
        checkUpdate.setOnClickListener(v -> runUpdateCheck(true));
        advancedSettings.addView(checkUpdate, actionParams());
        Button rollback = actionButton("버전 롤백");
        rollback.setOnClickListener(v -> showRollbackVersions());
        advancedSettings.addView(rollback, actionParams());
        settingsSyncStatus = statusText();
        settingsSyncStatus.setText("동기화 상태");
        advancedSettings.addView(settingsSyncStatus);
        showLocalSyncState();
        showUpdate("현재 " + installedVersionText());

        form.addView(advancedSettings);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);

        settingsDialog = new AlertDialog.Builder(this).setTitle("설정").setView(scroll).setPositiveButton("저장", (dialog, which) -> {
            try {
                String nextToken = clearToken.isChecked() ? "" : token.getText().toString();
                if (!clearToken.isChecked() && nextToken.isEmpty()) nextToken = settings.githubToken();
                String nextGemini = clearAssistantKeys.isChecked() ? "" : geminiKey.getText().toString();
                String nextNaverId = clearAssistantKeys.isChecked() ? "" : naverId.getText().toString();
                String nextNaverSecret = clearAssistantKeys.isChecked() ? "" : naverSecret.getText().toString();
                if (!clearAssistantKeys.isChecked()) {
                    if (nextGemini.isEmpty()) nextGemini = settings.geminiApiKey();
                    if (nextNaverId.isEmpty()) nextNaverId = settings.naverApiKeyId();
                    if (nextNaverSecret.isEmpty()) nextNaverSecret = settings.naverApiKey();
                }
                settings.saveAssistant(nextGemini, nextNaverId, nextNaverSecret);
                settings.save(repository.getText().toString(), nextToken, update.getText().toString());
                AppSettingsBackup.saveAutomatically(
                        getNoBackupFilesDir(), AppIdentity.APP_ID, settings.exportableSettings());
                MobileJobs.schedule(this);
                showLocalSyncState();
                runSync();
                runUpdateCheck();
                Toast.makeText(this, "설정 저장 완료", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "설정 저장 실패", Toast.LENGTH_SHORT).show();
            }
        }).setNegativeButton("취소", null).create();
        settingsDialog.show();
    }

    private EditText credentialInput() {
        EditText input = field("새 키 입력", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setVisibility(View.GONE);
        return input;
    }

    private Button credentialStatusButton(String label, String value) {
        boolean saved = value != null && !value.trim().isEmpty();
        Button button = actionButton(label + (saved ? " 입력완료" : " 입력"));
        button.setAllCaps(false);
        return button;
    }

    private void toggleCredentialInput(EditText input, EditText... otherInputs) {
        InputMethodManager keyboard = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        for (EditText other : otherInputs) {
            if (other.getVisibility() == View.VISIBLE) {
                if (keyboard != null && other.hasFocus()) {
                    keyboard.hideSoftInputFromWindow(other.getWindowToken(), 0);
                }
                other.setVisibility(View.GONE);
                other.clearFocus();
            }
        }
        if (input.getVisibility() == View.VISIBLE) {
            if (keyboard != null) keyboard.hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.setVisibility(View.GONE);
            input.clearFocus();
            return;
        }
        input.setVisibility(View.VISIBLE);
        input.requestFocus();
        input.post(() -> {
            InputMethodManager inputKeyboard = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (inputKeyboard != null) inputKeyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void openApiSettingsBackup() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        try {
            if (settingsDialog != null && settingsDialog.isShowing()) settingsDialog.dismiss();
            startActivityForResult(intent, REQUEST_IMPORT_API_BACKUP);
        } catch (Exception e) {
            Toast.makeText(this, "파일 선택 화면을 열지 못했습니다.", Toast.LENGTH_LONG).show();
            showSettings();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMPORT_API_BACKUP) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            showSettings();
            return;
        }
        Uri uri = data.getData();
        try {
            AppSettingsBackup.Settings backup;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                backup = AppSettingsBackup.decode(input, AppIdentity.APP_ID);
            }
            settings.restoreSettings(backup);
            AppSettingsBackup.saveAutomatically(getNoBackupFilesDir(), AppIdentity.APP_ID,
                    settings.exportableSettings());
            MobileJobs.schedule(this);
            showLocalSyncState();
            Toast.makeText(this, "설정 파일의 값을 적용하고 자동 저장했습니다.", Toast.LENGTH_LONG).show();
            runSync();
            runUpdateCheck();
        } catch (Exception e) {
            String message = "설정 파일을 적용하지 못했습니다. MA 백업 파일인지 확인하세요.";
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        } finally {
            showSettings();
        }
    }

    private void restoreAutomaticSettingsIfNeeded() {
        if (settings.hasSavedUserSettings()) return;
        try {
            AppSettingsBackup.Settings saved = AppSettingsBackup.loadAutomatically(
                    getNoBackupFilesDir(), AppIdentity.APP_ID);
            if (saved != null) settings.restoreSettings(saved);
        } catch (Exception ignored) {
            // Keep the app usable; a malformed automatic snapshot must not block startup.
        }
    }

    private void loadAutomaticSettings() {
        try {
            AppSettingsBackup.Settings saved = AppSettingsBackup.loadAutomatically(
                    getNoBackupFilesDir(), AppIdentity.APP_ID);
            if (saved == null) {
                Toast.makeText(this, "이 기기에 자동 저장된 설정 파일이 없습니다.", Toast.LENGTH_LONG).show();
                return;
            }
            settings.restoreSettings(saved);
            MobileJobs.schedule(this);
            showLocalSyncState();
            if (settingsDialog != null && settingsDialog.isShowing()) settingsDialog.dismiss();
            runSync();
            runUpdateCheck();
            Toast.makeText(this, "자동 저장된 설정을 불러와 적용했습니다.", Toast.LENGTH_LONG).show();
            showSettings();
        } catch (Exception e) {
            Toast.makeText(this, "저장된 설정 파일을 읽거나 적용하지 못했습니다.", Toast.LENGTH_LONG).show();
        }
    }

    private EditText field(String hint, String value, int inputType) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setText(value);
        input.setInputType(inputType);
        return input;
    }

    private void checkGeminiCredential(String key, boolean usingSavedValue, TextView status, Button button) {
        if (key == null || key.trim().isEmpty()) {
            status.setText("Gemini: 저장된 키가 없어요. 키를 입력한 뒤 저장하세요.");
            return;
        }
        status.setText(usingSavedValue ? "Gemini: 저장된 키 연결 확인 중…" : "Gemini: 입력한 키 연결 확인 중…");
        button.setEnabled(false);
        try {
            assistantWorker.execute(() -> {
                String result;
                try {
                    new GeminiAssistantClient(key).checkConnection();
                    result = "Gemini: " + (usingSavedValue ? "저장된 키" : "입력한 키") + " 인증 성공";
                } catch (Exception e) {
                    result = "Gemini: 인증 실패 · " + safeApiError(e);
                }
                String finalResult = result;
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    status.setText(finalResult);
                    button.setEnabled(true);
                });
            });
        } catch (RejectedExecutionException e) {
            status.setText("Gemini: 연결 확인을 시작하지 못했습니다.");
            button.setEnabled(true);
        }
    }

    private void checkNaverCredential(String id, String secret, boolean usingSavedValue,
                                      TextView idStatus, TextView secretStatus, Button button) {
        if (id == null || id.trim().isEmpty() || secret == null || secret.trim().isEmpty()) {
            idStatus.setText("NAVER Client ID와 Secret을 모두 입력한 뒤 확인하세요.");
            return;
        }
        idStatus.setText(usingSavedValue ? "NAVER: 저장된 ID·Secret 인증 확인 중…" : "NAVER: 입력한 ID·Secret 인증 확인 중…");
        secretStatus.setText("장소 검색 권한도 함께 확인합니다.");
        button.setEnabled(false);
        try {
            assistantWorker.execute(() -> {
                String result;
                try {
                    List<PlaceCandidate> candidates = new NaverPlaceSearchClient()
                            .search("부산 금정구 서동 피부과", id, secret);
                    result = "NAVER: " + (usingSavedValue ? "저장된 키" : "입력한 키")
                            + " 인증 성공 · 지역 검색 응답 " + candidates.size() + "건";
                } catch (Exception e) {
                    result = "NAVER: 인증/검색 실패 · " + safeApiError(e);
                }
                String finalResult = result;
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    idStatus.setText(finalResult);
                    secretStatus.setText("키 값은 화면에 표시하지 않습니다.");
                    button.setEnabled(true);
                });
            });
        } catch (RejectedExecutionException e) {
            idStatus.setText("NAVER: 연결 확인을 시작하지 못했습니다.");
            button.setEnabled(true);
        }
    }

    private String safeApiError(Exception error) {
        String message = error == null ? "알 수 없는 오류" : error.getMessage();
        if (message == null || message.trim().isEmpty()) return "네트워크 또는 서비스 응답을 확인하세요.";
        return message.replace('\n', ' ').replace('\r', ' ');
    }

    private String verifyModuleContract() {
        try (InputStream in = getAssets().open("app-modules.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            JSONObject manifest = new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
            if (!"autoupdate-app-modules-v1".equals(manifest.optString("contract"))
                    || !AppIdentity.APP_ID.equals(manifest.optString("app_id"))) {
                return "앱 설정 ID가 맞지 않습니다.";
            }
            JSONArray modules = manifest.getJSONArray("modules");
            boolean update = false;
            boolean sync = false;
            for (int i = 0; i < modules.length(); i++) {
                JSONObject item = modules.getJSONObject(i);
                String id = item.optString("module_id");
                int api = item.optInt("api_major");
                if ("AutoUpdate".equals(id) && api == AutoUpdateModule.API_MAJOR) update = true;
                if ("AutoSync".equals(id) && api == AutoSyncModule.API_MAJOR) sync = true;
            }
            return update && sync ? "" : "AutoUpdate/AutoSync API 1 설정이 필요합니다.";
        } catch (Exception e) {
            return "앱 모듈 manifest를 읽지 못했습니다.";
        }
    }

    private void showSync(String text) {
        if (syncStatus != null) syncStatus.setText(text);
        if (settingsSyncStatus != null) settingsSyncStatus.setText(text);
    }

    private void showUpdate(String text) {
        if (updateStatus != null) updateStatus.setText(text);
        if (settingsUpdateStatus != null) settingsUpdateStatus.setText(text);
    }

    private String installedVersionText() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            return installedVersionName(info) + " (versionCode " + code + ")";
        } catch (Exception e) {
            return "설치 버전을 확인할 수 없습니다.";
        }
    }

    private String installedVersionName() {
        try {
            return installedVersionName(getPackageManager().getPackageInfo(getPackageName(), 0));
        } catch (Exception e) {
            return "확인할 수 없음";
        }
    }

    private static String installedVersionName(PackageInfo info) {
        return info.versionName == null ? "unknown" : info.versionName;
    }

    private boolean isDebugBuild() {
        return (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
