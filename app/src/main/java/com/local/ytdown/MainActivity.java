package com.local.ytdown;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.util.Log;

import androidx.core.content.ContextCompat;

import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;
import com.yausername.youtubedl_android.mapper.VideoInfo;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

public final class MainActivity extends Activity {
    private static final String TAG = "YTDown";
    private static final int STORAGE_PERMISSION_REQUEST = 1001;
    private static final int LOGIN_REQUEST = 1002;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 1003;
    private static final int DOWNLOAD_NOTIFICATION_ID =
            DownloadKeepAliveService.FOREGROUND_NOTIFICATION_ID;
    private static final int DOWNLOAD_RESULT_NOTIFICATION_ID =
            DownloadKeepAliveService.RESULT_NOTIFICATION_ID;
    private static final String DOWNLOAD_CHANNEL_ID = DownloadKeepAliveService.CHANNEL_ID;
    private static final String PROCESS_ID = "ytdown-download";
    private static final String UI_PREFERENCES = "ui_preferences";
    private static final String PREF_IMMEDIATE_DOWNLOAD = "immediate_download";
    private static final String PREF_WIFI_ONLY = "wifi_only";
    private static final String PREF_AUDIO_ONLY = "audio_only";
    private static final long CANCEL_CONFIRM_WINDOW_MILLIS = 1_000;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final DownloadQueue downloadQueue = new DownloadQueue();
    private final Deque<String> bulkMediaUrls = new ArrayDeque<>();
    private EditText urlInput;
    private Spinner qualitySpinner;
    private Spinner loginPlatformSpinner;
    private Switch immediateDownloadSwitch;
    private Switch wifiOnlySwitch;
    private Spinner extensionSpinner;
    private static final String PREF_EXTENSION = "output_extension";
    private static final String[] EXTENSIONS = {"mp4", "webm", "mkv", "m4a"};

    private String selectedExtension() {
        return EXTENSIONS[Math.max(0, extensionSpinner.getSelectedItemPosition())];
    }

    private boolean audioSelected() {
        return "m4a".equals(selectedExtension());
    }
    private Switch saveCopySwitch;
    private Switch httpsAssistSwitch;
    private ProgressBar progressBar;
    private TextView videoTitleText;
    private TextView percentText;
    private TextView statusText;
    private TextView queueStatusText;
    private Button queueListButton;
    private DownloadQueueDialog queueDialog;
    private IncompleteFilesDialog incompleteFilesDialog;
    private DownloadLogsDialog downloadLogsDialog;
    private final ThreadLocal<String> workerLogUrl = new ThreadLocal<>();
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private TextView loginStatusText;
    private Button downloadButton;
    private Button bulkDownloadButton;
    private Button cancelButton;
    private volatile boolean downloading;
    private volatile boolean engineReady;
    private volatile int currentProgress;
    private volatile boolean currentProgressIndeterminate;
    private volatile long lastStreamNotificationAt;
    private volatile int lastNotificationProgress = -1;
    private volatile String currentVideoTitle;
    private volatile String activeUrl;
    private volatile long downloadGeneration;
    private volatile Future<?> activeDownloadFuture;
    private XAccountMediaDiscovery xAccountDiscovery;
    private InstagramAccountMediaDiscovery instagramAccountDiscovery;
    private boolean notificationPermissionRequested;
    private boolean pendingBulkPermission;
    private boolean bulkMode;
    private boolean bulkScanning;
    private DownloadQueue.Task accountTask;
    private int bulkTotal;
    private int bulkAttempted;
    private int bulkSucceeded;
    private int bulkFailed;
    private int bulkSkipped;
    private String bulkUsername;
    /** Task owning the current download generation; read only on the UI thread. */
    private DownloadQueue.Task activeTask;
    private String lastAutoStartedUrl;
    private String pendingSharedUrl;
    private boolean sharedIntentActive;
    private boolean keepAliveStarted;
    private boolean serviceReceiverRegistered;
    private long lastCancelButtonPressAt;
    private volatile boolean activityDestroyed;
    private String browserDefaultUserAgent;
    private final BroadcastReceiver downloadServiceReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!DownloadKeepAliveService.ACTION_TIMEOUT.equals(intent.getAction())
                    || (!downloading && !bulkMode)) {
                return;
            }
            cancelDownload();
            statusText.setText(R.string.status_background_timeout);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            browserDefaultUserAgent = WebSettings.getDefaultUserAgent(this);
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Browser headers unavailable; retaining downloader defaults");
        }
        createNotificationChannel();
        setContentView(createContentView());
        registerNetworkCallback();
        registerDownloadServiceReceiver();
        refreshLoginStatus();
        readSharedUrl(getIntent());
        showInitializationState();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readSharedUrl(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        maybeStartSharedDownload();
        if (!sharedIntentActive && TextUtils.isEmpty(pendingSharedUrl)) {
            maybeAutoStartFromClipboard();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            maybeStartSharedDownload();
            if (!sharedIntentActive && TextUtils.isEmpty(pendingSharedUrl)) {
                maybeAutoStartFromClipboard();
            }
        }
    }

    @Override
    protected void onPause() {
        sharedIntentActive = false;
        super.onPause();
    }

    private View createContentView() {
        int padding = dp(20);
        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(true);
        scrollView.setBackgroundColor(getColor(R.color.background));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padding, dp(24), padding, padding);
        scrollView.setOnApplyWindowInsetsListener((view, insets) -> {
            // Keep the scrolling viewport below system bars even at the bottom of the page.
            view.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        root.setBackgroundColor(getColor(R.color.background));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.screen_title);
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button infoButton = new Button(this);
        infoButton.setText(R.string.info);
        infoButton.setTextSize(16);
        infoButton.setAllCaps(false);
        infoButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        infoButton.setTextColor(getColor(R.color.text_primary));
        infoButton.setContentDescription(getString(R.string.usage));
        infoButton.setMinWidth(0);
        infoButton.setMinimumWidth(0);
        infoButton.setMinHeight(0);
        infoButton.setMinimumHeight(0);
        infoButton.setPadding(0, 0, 0, 0);
        infoButton.setBackground(rounded(
                Color.WHITE, getColor(R.color.border), 1, 20));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            infoButton.setTooltipText(getString(R.string.usage));
        }
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(
                dp(40), dp(40));
        infoParams.setMarginStart(dp(8));
        titleRow.addView(infoButton, infoParams);
        root.addView(titleRow, matchWrap(dp(10)));

        TextView location = new TextView(this);
        location.setText(R.string.save_location);
        location.setTextColor(getColor(R.color.text_secondary));
        location.setTextSize(14);
        root.addView(location, matchWrap(dp(24)));

        TextView loginLabel = new TextView(this);
        loginLabel.setText(R.string.login_label);
        loginLabel.setTextColor(getColor(R.color.text_primary));
        loginLabel.setTextSize(14);
        loginLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(loginLabel, matchWrap(dp(7)));

        LinearLayout loginRow = new LinearLayout(this);
        loginRow.setOrientation(LinearLayout.HORIZONTAL);
        loginRow.setGravity(Gravity.CENTER_VERTICAL);

        loginPlatformSpinner = new Spinner(this);
        ArrayAdapter<CharSequence> loginAdapter = ArrayAdapter.createFromResource(
                this, R.array.login_platforms, android.R.layout.simple_spinner_item);
        loginAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        loginPlatformSpinner.setAdapter(loginAdapter);
        loginPlatformSpinner.setPadding(dp(10), 0, dp(10), 0);
        loginPlatformSpinner.setBackground(rounded(
                Color.WHITE, getColor(R.color.border), 1, 6));
        Button loginButton = commandButton(R.string.login, true);
        Button clearLoginButton = commandButton(R.string.clear_login, false);
        loginButton.setTextSize(13);
        loginButton.setPadding(dp(4), 0, dp(4), 0);
        clearLoginButton.setTextSize(11);
        clearLoginButton.setPadding(dp(4), 0, dp(4), 0);
        loginRow.addView(loginPlatformSpinner, new LinearLayout.LayoutParams(
                0, dp(48), 1.2f));
        LinearLayout.LayoutParams loginButtonParams = new LinearLayout.LayoutParams(
                0, dp(48), 1f);
        loginButtonParams.setMarginStart(dp(6));
        loginRow.addView(loginButton, loginButtonParams);
        LinearLayout.LayoutParams clearLoginParams = new LinearLayout.LayoutParams(
                0, dp(48), 1f);
        clearLoginParams.setMarginStart(dp(6));
        loginRow.addView(clearLoginButton, clearLoginParams);
        root.addView(loginRow, matchWrap(dp(4)));

        loginStatusText = new TextView(this);
        loginStatusText.setTextColor(getColor(R.color.text_secondary));
        loginStatusText.setTextSize(13);
        root.addView(loginStatusText, matchWrap(dp(20)));
        loginButton.setOnClickListener(view -> openLogin());
        clearLoginButton.setOnClickListener(view -> clearSelectedLogin());

        LinearLayout urlHeaderRow = new LinearLayout(this);
        urlHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        urlHeaderRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView urlLabel = new TextView(this);
        urlLabel.setText(R.string.link_label);
        urlLabel.setTextColor(getColor(R.color.text_primary));
        urlLabel.setTextSize(14);
        urlLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        urlHeaderRow.addView(urlLabel, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        immediateDownloadSwitch = new Switch(this);
        immediateDownloadSwitch.setText(R.string.immediate_download);
        immediateDownloadSwitch.setTextColor(getColor(R.color.text_primary));
        immediateDownloadSwitch.setTextSize(13);
        immediateDownloadSwitch.setChecked(getSharedPreferences(
                UI_PREFERENCES, MODE_PRIVATE).getBoolean(PREF_IMMEDIATE_DOWNLOAD, true));
        immediateDownloadSwitch.setOnCheckedChangeListener((button, checked) -> {
            getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE)
                    .edit()
                    .putBoolean(PREF_IMMEDIATE_DOWNLOAD, checked)
                    .apply();
            if (!checked) {
                pendingSharedUrl = null;
            }
        });
        urlHeaderRow.addView(immediateDownloadSwitch, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(urlHeaderRow, matchWrap(dp(7)));

        urlInput = new EditText(this);
        urlInput.setHint(R.string.url_hint);
        urlInput.setSingleLine(true);
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setTextSize(15);

        Button webPageButton = commandButton(R.string.view_current_webpage, false);
        LinearLayout.LayoutParams webPageParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        webPageParams.bottomMargin = dp(12);
        root.addView(webPageButton, webPageParams);
        webPageButton.setOnClickListener(view -> openCurrentWebPage());

        wifiOnlySwitch = new Switch(this);
        wifiOnlySwitch.setText(R.string.wifi_only);
        wifiOnlySwitch.setTextColor(getColor(R.color.text_primary));
        wifiOnlySwitch.setChecked(getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE)
                .getBoolean(PREF_WIFI_ONLY, false));
        wifiOnlySwitch.setOnCheckedChangeListener((button, checked) -> {
            getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE).edit()
                    .putBoolean(PREF_WIFI_ONLY, checked).apply();
            updateQueueUi();
            if (!checked || isWifiConnected()) {
                maybeStartWaitingDownload();
            }
        });
        root.addView(wifiOnlySwitch, matchWrap(dp(12)));

        extensionSpinner = new Spinner(this, Spinner.MODE_DIALOG);
        extensionSpinner.setPrompt("저장 확장자");
        extensionSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                new String[]{"MP4 영상", "WebM 영상", "MKV 영상", "M4A 음원 추출"}));
        android.content.SharedPreferences prefs = getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE);
        String saved = prefs.getString(PREF_EXTENSION, prefs.getBoolean(PREF_AUDIO_ONLY, false) ? "m4a" : "mp4");
        extensionSpinner.setSelection(Math.max(0, java.util.Arrays.asList(EXTENSIONS).indexOf(saved)));

        httpsAssistSwitch = new Switch(this);
        httpsAssistSwitch.setText(R.string.https_assist);
        httpsAssistSwitch.setSingleLine(false);
        httpsAssistSwitch.setSwitchPadding(dp(12));
        httpsAssistSwitch.setTextColor(getColor(R.color.text_primary));
        httpsAssistSwitch.setChecked(HttpsConnectionAssist.enabled(this));
        httpsAssistSwitch.setOnCheckedChangeListener((button, checked) ->
                getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE).edit()
                        .putBoolean(HttpsConnectionAssist.PREFERENCE, checked).apply());
        root.addView(httpsAssistSwitch, matchWrap(dp(12)));

        TextView qualityLabel = new TextView(this);
        qualityLabel.setText(R.string.quality_label);
        qualityLabel.setTextColor(getColor(R.color.text_primary));
        qualityLabel.setTextSize(14);
        qualityLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(qualityLabel, matchWrap(dp(7)));

        qualitySpinner = new Spinner(this);
        ArrayAdapter<CharSequence> qualityAdapter = ArrayAdapter.createFromResource(
                this, R.array.quality_options, android.R.layout.simple_spinner_item);
        qualityAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        qualitySpinner.setAdapter(qualityAdapter);
        qualitySpinner.setEnabled(!audioSelected());
        qualitySpinner.setPadding(dp(10), 0, dp(10), 0);
        qualitySpinner.setBackground(rounded(Color.WHITE, getColor(R.color.border), 1, 6));
        root.addView(qualitySpinner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));

        TextView videoTitleLabel = new TextView(this);
        videoTitleLabel.setText(R.string.video_title_label);
        videoTitleLabel.setTextColor(getColor(R.color.text_primary));
        videoTitleLabel.setTextSize(14);
        videoTitleLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        LinearLayout.LayoutParams titleLabelParams = matchWrap(dp(7));
        titleLabelParams.topMargin = dp(24);
        root.addView(videoTitleLabel, titleLabelParams);

        videoTitleText = new TextView(this);
        videoTitleText.setText(R.string.video_title_empty);
        videoTitleText.setTextColor(getColor(R.color.text_secondary));
        videoTitleText.setTextSize(15);
        videoTitleText.setMaxLines(2);
        videoTitleText.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(videoTitleText, matchWrap(dp(4)));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(getColor(R.color.progress)));
        progressBar.setProgressBackgroundTintList(
                ColorStateList.valueOf(getColor(R.color.progress_track)));
        LinearLayout.LayoutParams progressParams = matchWrap(dp(8));
        progressParams.topMargin = dp(16);
        root.addView(progressBar, progressParams);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusText = new TextView(this);
        statusText.setText(R.string.status_ready);
        statusText.setTextColor(getColor(R.color.text_secondary));
        statusText.setTextSize(14);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, dp(48), 1f));
        percentText = new TextView(this);
        percentText.setText(getString(R.string.percent_format, 0));
        percentText.setTextColor(getColor(R.color.text_primary));
        percentText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        percentText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        statusRow.addView(percentText, new LinearLayout.LayoutParams(dp(64), dp(48)));
        root.addView(statusRow);

        queueStatusText = new TextView(this);
        queueStatusText.setText(getString(R.string.queue_status, 0, DownloadQueue.MAX_PENDING));
        queueStatusText.setTextColor(getColor(R.color.text_secondary));
        queueStatusText.setTextSize(13);
        LinearLayout queueRow = new LinearLayout(this);
        queueRow.setOrientation(LinearLayout.HORIZONTAL);
        queueRow.setGravity(Gravity.CENTER_VERTICAL);
        queueRow.addView(queueStatusText, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        queueListButton = commandButton(R.string.queue_list, false);
        queueListButton.setTextSize(12);
        queueListButton.setEnabled(false);
        queueRow.addView(queueListButton, new LinearLayout.LayoutParams(dp(116), dp(42)));
        root.addView(queueRow, matchWrap(dp(10)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button pasteButton = commandButton(R.string.paste, false);
        downloadButton = commandButton(R.string.download, true);
        bulkDownloadButton = commandButton(R.string.download_account_media, false);
        cancelButton = commandButton(R.string.cancel, false);
        Button logButton = commandButton(R.string.download_log, false);
        cancelButton.setEnabled(false);
        actions.addView(pasteButton, new LinearLayout.LayoutParams(0, dp(52), 1f));
        LinearLayout.LayoutParams downloadParams = new LinearLayout.LayoutParams(
                0, dp(52), 1f);
        downloadParams.setMarginStart(dp(8));
        actions.addView(downloadButton, downloadParams);
        root.addView(actions);

        LinearLayout.LayoutParams bulkParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        bulkParams.topMargin = dp(8);
        root.addView(bulkDownloadButton, bulkParams);

        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        cancelParams.topMargin = dp(8);
        root.addView(cancelButton, cancelParams);

        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        logParams.topMargin = dp(16);
        root.addView(logButton, logParams);

        Button incompleteButton = commandButton(R.string.incomplete_files, false);
        incompleteButton.setId(R.id.incomplete_files);
        root.addView(incompleteButton, matchWrap(dp(8)));
        incompleteButton.setOnClickListener(v -> {
            if (incompleteFilesDialog == null) incompleteFilesDialog = new IncompleteFilesDialog(
                    this, executor, () -> downloading || bulkMode || downloadQueue.size() > 0);
            incompleteFilesDialog.show();
        });

        TextView versionText = new TextView(this);
        String appVersion = getAppVersionName();
        versionText.setText(getString(appVersion.contains("-beta")
                ? R.string.beta_version_format : R.string.version_format, appVersion));
        versionText.setTextColor(getColor(R.color.text_secondary));
        versionText.setTextSize(12);
        versionText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams versionParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        versionParams.topMargin = dp(12);
        root.addView(versionText, versionParams);

        pasteButton.setOnClickListener(view -> pasteUrl());
        downloadButton.setOnClickListener(view -> beginDownload());
        bulkDownloadButton.setOnClickListener(view -> beginAccountDownload());
        cancelButton.setOnClickListener(view -> requestCancelDownload());
        infoButton.setOnClickListener(view -> showUsage());
        logButton.setOnClickListener(view -> showDownloadLog());
        queueListButton.setOnClickListener(view -> showQueueDialog());

        // Keep the original controls and listeners; only compose their presentation here.
        root.removeAllViews();
        root.setClipChildren(false);
        title.setText("YTDown");
        title.setTextSize(28);
        title.setLetterSpacing(-0.03f);
        TextView mark = dashboardText("↓", 30, Color.WHITE, true);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(rounded(getColor(R.color.accent), Color.TRANSPARENT, 0, 16));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        markParams.setMarginEnd(dp(12));
        titleRow.addView(mark, 0, markParams);
        infoButton.setText("?");
        infoButton.setTextColor(getColor(R.color.accent));
        infoButton.setBackground(rounded(Color.WHITE, getColor(R.color.border), 1, 24));
        infoButton.setStateListAnimator(null);
        infoButton.setElevation(0);
        infoButton.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        place(root, titleRow, 12);
        place(root, dashboardText("링크를 붙여넣고 간편하게 저장하세요.", 14,
                getColor(R.color.text_secondary), false), 22);

        LinearLayout composer = dashboardCard("무엇을 저장할까요?", "YouTube · X · Instagram");
        composer.setId(R.id.compose_card);
        urlLabel.setVisibility(View.GONE);
        urlInput.setMinHeight(dp(60));
        urlInput.setTextColor(getColor(R.color.text_primary));
        urlInput.setHintTextColor(getColor(R.color.text_secondary));
        urlInput.setBackground(rounded(getColor(R.color.input_surface), getColor(R.color.border), 1, 14));
        place(composer, urlField(), 12);

        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(dp(14), dp(8), dp(14), dp(8));
        options.setBackground(rounded(getColor(R.color.input_surface), Color.TRANSPARENT, 0, 16));
        options.setId(R.id.download_options_panel);
        options.setVisibility(View.GONE);
        TextView extensionLabel = new TextView(this);
        extensionLabel.setText("저장 확장자");
        extensionLabel.setTextColor(getColor(R.color.text_primary));
        extensionLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        extensionLabel.setTextSize(13);
        place(options, extensionLabel, 4);
        extensionSpinner.setMinimumHeight(dp(52));
        extensionSpinner.setBackground(rounded(Color.WHITE, getColor(R.color.border), 1, 12));
        place(options, extensionSpinner, 4);
        TextView fallbackHint = new TextView(this);
        fallbackHint.setText("선택한 영상 형식이 없으면 다른 형식으로 저장합니다.");
        fallbackHint.setTextColor(getColor(R.color.text_secondary));
        fallbackHint.setTextSize(12);
        place(options, fallbackHint, 4);
        qualityLabel.setTextSize(13);
        place(options, qualityLabel, 4);
        qualitySpinner.setMinimumHeight(dp(52));
        qualitySpinner.setBackground(rounded(Color.WHITE, getColor(R.color.border), 1, 12));
        place(options, qualitySpinner, 4);
        saveCopySwitch = new Switch(this);
        saveCopySwitch.setText(R.string.save_copy);
        saveCopySwitch.setTextColor(getColor(R.color.text_primary));
        saveCopySwitch.setSingleLine(false);
        saveCopySwitch.setSwitchPadding(dp(12));
        for (Switch toggle : new Switch[]{saveCopySwitch, immediateDownloadSwitch, wifiOnlySwitch, httpsAssistSwitch}) {
            toggle.setTextSize(13);
            toggle.setMinHeight(dp(52));
            toggle.setPadding(0, dp(6), 0, dp(6));
            place(options, toggle, 0);
        }
        Button optionsButton = commandButton(R.string.quality_label, false);
        optionsButton.setId(R.id.download_options_toggle);
        optionsButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        optionsButton.setTextSize(14);
        optionsButton.setMinHeight(dp(72));
        optionsButton.setMaxLines(Integer.MAX_VALUE);
        optionsButton.setEllipsize(null);
        optionsButton.setPadding(dp(16), dp(12), dp(16), dp(12));
        optionsButton.setTextColor(getColor(R.color.accent));
        optionsButton.setCompoundDrawablePadding(dp(12));
        optionsButton.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x183D5AF1),
                rounded(getColor(R.color.options_surface), getColor(R.color.accent), 1, 14),
                rounded(Color.WHITE, Color.TRANSPARENT, 0, 14)));
        Runnable optionSummary = () -> {
            boolean expanded = options.getVisibility() == View.VISIBLE;
            String selected = audioSelected() ? "M4A 음원" : extensionSpinner.getSelectedItem() + " · " + qualitySpinner.getSelectedItem();
            if (saveCopySwitch.isChecked()) selected += " · 한 번 더 저장";
            String action = getString(expanded ? R.string.collapse_download_options : R.string.expand_download_options);
            android.text.SpannableString label = new android.text.SpannableString(action + "\n" + selected);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.86f), action.length() + 1, label.length(), 0);
            label.setSpan(new android.text.style.ForegroundColorSpan(getColor(R.color.text_secondary)),
                    action.length() + 1, label.length(), 0);
            optionsButton.setText(label);
            optionsButton.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                    expanded ? R.drawable.ic_expand_less : R.drawable.ic_expand_more, 0);
            optionsButton.setContentDescription(action + ", " + selected);
            androidx.core.view.ViewCompat.setStateDescription(optionsButton,
                    getString(expanded ? R.string.options_expanded : R.string.options_collapsed));
        };
        optionsButton.setOnClickListener(v -> {
            options.setVisibility(options.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            optionSummary.run();
        });
        qualitySpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) { optionSummary.run(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { optionSummary.run(); }
        });
        extensionSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE).edit()
                        .putString(PREF_EXTENSION, selectedExtension()).apply();
                qualitySpinner.setEnabled(!audioSelected());
                optionSummary.run();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        optionSummary.run();
        saveCopySwitch.setOnCheckedChangeListener((button, checked) -> optionSummary.run());
        place(composer, optionsButton, 8);
        place(composer, options, 12);
        pasteButton.setTextSize(13);
        actions.removeAllViews();
        LinearLayout.LayoutParams pasteParams = new LinearLayout.LayoutParams(0, -2, 1f);
        actions.addView(pasteButton, pasteParams);
        LinearLayout.LayoutParams primaryParams = new LinearLayout.LayoutParams(0, -2, 1.65f);
        primaryParams.setMarginStart(dp(10));
        actions.addView(downloadButton, primaryParams);
        downloadButton.setMinHeight(dp(56));
        pasteButton.setMinHeight(dp(56));
        place(composer, actions, 8);
        bulkDownloadButton.setTextSize(13);
        bulkDownloadButton.setMaxLines(Integer.MAX_VALUE);
        bulkDownloadButton.setEllipsize(null);
        bulkDownloadButton.setMinHeight(dp(52));
        place(composer, bulkDownloadButton, 8);
        webPageButton.setTextSize(12);
        place(composer, webPageButton, 0);
        place(root, composer, 16);

        LinearLayout progress = dashboardCard("다운로드 현황", null);
        progress.setId(R.id.progress_card);
        videoTitleText.setTextSize(14);
        videoTitleText.setTextColor(getColor(R.color.text_primary));
        place(progress, videoTitleText, 10);
        place(progress, progressBar, 6);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(8)));
        statusText.setTextSize(12);
        statusText.setMaxLines(3);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        statusText.setMinHeight(dp(48));
        statusText.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        percentText.setTextSize(22);
        percentText.setTextColor(getColor(R.color.accent));
        percentText.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        percentText.setMinHeight(dp(48));
        percentText.setLayoutParams(new LinearLayout.LayoutParams(dp(90), -2));
        place(progress, statusRow, 6);
        queueListButton.setMinHeight(dp(48));
        queueListButton.setLayoutParams(new LinearLayout.LayoutParams(dp(112), -2));
        place(progress, queueRow, 8);
        place(progress, cancelButton, 0);
        place(root, progress, 16);

        LinearLayout connection = dashboardCard("계정 연결", "로그인이 필요한 사이트만 연결하세요.");
        connection.setId(R.id.connection_card);
        loginRow.removeAllViews();
        loginPlatformSpinner.setMinimumHeight(dp(52));
        loginPlatformSpinner.setBackground(rounded(getColor(R.color.input_surface), getColor(R.color.border), 1, 12));
        place(connection, loginPlatformSpinner, 10);
        loginButton.setTextSize(13);
        clearLoginButton.setTextSize(12);
        loginRow.addView(loginButton, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(0, -2, 1f);
        clearParams.setMarginStart(dp(10));
        loginRow.addView(clearLoginButton, clearParams);
        place(connection, loginRow, 8);
        place(connection, loginStatusText, 12);
        place(root, connection, 16);

        LinearLayout tools = dashboardCard("관리 및 안내", null);
        tools.setId(R.id.tools_card);
        Button appVpn = commandButton(R.string.app_vpn, false);
        appVpn.setTextColor(getColor(R.color.vpn_ink));
        appVpn.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x18415B91), getDrawable(R.drawable.vpn_pastel), null));
        appVpn.setEllipsize(null);
        appVpn.setMaxLines(Integer.MAX_VALUE);
        appVpn.setOnClickListener(v -> startActivity(new Intent(this, AppVpnActivity.class)));
        place(tools, appVpn, 8);
        place(tools, logButton, 8);
        place(tools, incompleteButton, 8);
        Button privacy = commandButton(R.string.usage, false);
        privacy.setText("개인정보·권한 안내");
        privacy.setOnClickListener(v -> StoreInfo.show(this));
        place(tools, privacy, 12);
        location.setTextSize(12);
        place(tools, location, 0);
        place(root, tools, 4);
        place(root, versionText, 8);
        scrollView.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        return scrollView;
    }

    private void showUsage() {
        String guide = getString(R.string.usage_guide, DownloadQueue.MAX_PENDING)
                + getString(R.string.usage_queue_addendum)
                + getString(R.string.usage_audio_addendum);
        new AlertDialog.Builder(this)
                .setTitle(R.string.usage)
                .setMessage(guide)
                .setPositiveButton(R.string.close, null)
                .show();
    }

    private void showDownloadLog() {
        if (downloadLogsDialog == null) downloadLogsDialog = new DownloadLogsDialog(this);
        downloadLogsDialog.show();
    }

    private void openLogin() {
        Intent intent = new Intent(this, LoginActivity.class);
        intent.putExtra(LoginActivity.EXTRA_PLATFORM, selectedLoginPlatform());
        String sessionUrl = urlInput.getText().toString().trim();
        if (AuthCookieStore.PORNHUB.equals(selectedLoginPlatform())
                && AuthCookieStore.isTrustedLoginPage(sessionUrl, AuthCookieStore.PORNHUB)) {
            intent.putExtra(LoginActivity.EXTRA_SESSION_URL, sessionUrl);
        }
        startActivityForResult(intent, LOGIN_REQUEST);
    }

    private void openCurrentWebPage() {
        String url = urlInput.getText().toString().trim();
        if (!WebPageUrlPolicy.isAllowed(url)
                || (getResources().getBoolean(R.bool.store_distribution)
                    && DownloadUrlPolicy.isRestrictedForStore(url))) {
            urlInput.setError(getString(R.string.webpage_invalid_url));
            urlInput.requestFocus();
            return;
        }
        Intent intent = new Intent(this, WebPageActivity.class);
        intent.putExtra(WebPageActivity.EXTRA_URL, url);
        startActivity(intent);
    }

    private void clearSelectedLogin() {
        AuthCookieStore.clearCookies(this, selectedLoginPlatform());
        refreshLoginStatus();
        toast(R.string.login_cleared);
    }

    private String selectedLoginPlatform() {
        switch (loginPlatformSpinner.getSelectedItemPosition()) {
            case 1:
                return AuthCookieStore.X;
            case 2:
                return AuthCookieStore.INSTAGRAM;
            case 3:
                return AuthCookieStore.PORNHUB;
            default:
                return AuthCookieStore.YOUTUBE;
        }
    }

    private void refreshLoginStatus() {
        StringBuilder names = new StringBuilder();
        for (String platform : new String[]{
                AuthCookieStore.YOUTUBE, AuthCookieStore.X, AuthCookieStore.INSTAGRAM,
                AuthCookieStore.PORNHUB}) {
            if (!AuthCookieStore.hasSavedCookies(this, platform)) {
                continue;
            }
            if (names.length() > 0) {
                names.append(", ");
            }
            names.append(AuthCookieStore.displayName(platform));
        }
        loginStatusText.setText(names.length() == 0
                ? getString(R.string.login_status_none)
                : getString(R.string.login_status_saved, names.toString()));
    }

    private void showInitializationState() {
        Throwable error = YTDownApplication.getInitializationError();
        if (error != null) {
            downloadButton.setEnabled(false);
            bulkDownloadButton.setEnabled(false);
            statusText.setText(getString(R.string.status_with_detail,
                    getString(R.string.status_failed), safeMessage(error)));
            return;
        }
        downloadButton.setEnabled(false);
        bulkDownloadButton.setEnabled(false);
        statusText.setText(R.string.status_updating);
        executor.execute(this::updateDownloadEngine);
    }

    private void updateDownloadEngine() {
        prepareDownloadEngine(new DownloadEngineStartup.Engine() {
            @Override public void update() throws Exception {
                DownloadLogStore.append(getApplicationContext(), "yt-dlp 업데이트 확인 시작");
                YoutubeDL.getInstance().updateYoutubeDL(
                        getApplicationContext(), YoutubeDL.UpdateChannel._STABLE);
            }

            @Override public String installedVersion() throws Exception {
                YoutubeDLRequest request = new YoutubeDLRequest(java.util.Collections.emptyList());
                request.addOption("--version");
                return YoutubeDL.getInstance().execute(request).getOut();
            }
        });
    }

    private void prepareDownloadEngine(DownloadEngineStartup.Engine engine) {
        try {
            DownloadEngineStartup.Ready ready = DownloadEngineStartup.prepare(engine);
            String version = ready.version;
            if (ready.updateFailure != null) {
                DownloadLogStore.append(getApplicationContext(), "yt-dlp 업데이트 확인 실패, 설치된 엔진 실행 확인: "
                        + safeMessage(ready.updateFailure));
                Log.w(TAG, "Update check failed; installed yt-dlp execution verified", ready.updateFailure);
            }
            engineReady = true;
            DownloadLogStore.append(getApplicationContext(), "Python 런타임: 3.14.8 · curl_cffi: 0.16.3 · Android 다운로드 라이브러리: 0.18.1");
            DownloadLogStore.append(getApplicationContext(), "yt-dlp 준비 완료: " + version);
            runOnUiThread(() -> {
                statusText.setText(getString(ready.updateFailure == null
                        ? R.string.status_engine_ready : R.string.status_engine_ready_update_failed, version));
                downloadButton.setEnabled(true);
                bulkDownloadButton.setEnabled(true);
                maybeStartSharedDownload();
                if (!sharedIntentActive && TextUtils.isEmpty(pendingSharedUrl)) {
                    maybeAutoStartFromClipboard();
                }
            });
        } catch (Throwable error) {
            engineReady = false;
            DownloadLogStore.append(getApplicationContext(), "yt-dlp 준비 실패: " + safeMessage(error));
            Log.e(TAG, "Failed to prepare yt-dlp", error);
            runOnUiThread(() -> {
                statusText.setText(getString(R.string.status_engine_failed,
                        safeMessage(error)));
                downloadButton.setEnabled(true);
                bulkDownloadButton.setEnabled(false);
            });
        }
    }

    private void beginDownload() {
        if (!engineReady) {
            toast(R.string.engine_not_ready);
            showInitializationState();
            return;
        }
        String url = urlInput.getText().toString().trim();
        if (!isSupportedUrl(url)) {
            urlInput.setError(getString(R.string.invalid_url));
            return;
        }
        if (!hasStoragePermission()) {
            pendingBulkPermission = false;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    STORAGE_PERMISSION_REQUEST);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()
                && !notificationPermissionRequested) {
            notificationPermissionRequested = true;
            pendingBulkPermission = false;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST);
            return;
        }

        enqueueOrStart(url, selectedFormat());
    }

    private void beginAccountDownload() {
        if (!engineReady) {
            toast(R.string.engine_not_ready);
            showInitializationState();
            return;
        }
        String url = urlInput.getText().toString().trim();
        String accountPlatform = SocialImageDownloader.accountPlatformForUrl(url);
        if (accountPlatform == null) {
            urlInput.setError(getString(R.string.invalid_account_url));
            return;
        }
        if (!hasStoragePermission()) {
            pendingBulkPermission = true;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    STORAGE_PERMISSION_REQUEST);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()
                && !notificationPermissionRequested) {
            notificationPermissionRequested = true;
            pendingBulkPermission = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST);
            return;
        }

        enqueueTask(new DownloadQueue.Task(url, selectedFormat(), true, audioSelected(),
                httpsAssistSwitch.isChecked()));
    }

    private void startAccountDownload(DownloadQueue.Task task) {
        String url = task.url;
        String accountPlatform = SocialImageDownloader.accountPlatformForUrl(url);
        String platformName = AuthCookieStore.displayName(accountPlatform);
        File accountCookieFile;
        try {
            accountCookieFile = AuthCookieStore.exportCookies(this, accountPlatform);
        } catch (Exception error) {
            Log.w(TAG, "Failed to export " + platformName + " login cookies", error);
            Toast.makeText(this, getString(R.string.account_login_required, platformName),
                    Toast.LENGTH_SHORT).show();
            startNextQueuedDownload();
            return;
        }
        if (accountCookieFile == null || !accountCookieFile.isFile()) {
            Toast.makeText(this, getString(R.string.account_login_required, platformName),
                    Toast.LENGTH_SHORT).show();
            startNextQueuedDownload();
            return;
        }

        bulkMode = true;
        bulkScanning = true;
        accountTask = task;
        DownloadLogStore.start(this, task.url, task.format);
        logDownload("계정 전체 미디어 검색 시작");
        lastCancelButtonPressAt = 0;
        bulkTotal = 0;
        bulkAttempted = 0;
        bulkSucceeded = 0;
        bulkFailed = 0;
        bulkSkipped = 0;
        bulkUsername = null;
        bulkMediaUrls.clear();
        String scanningStatus = getString(R.string.status_scanning_account, platformName);
        startKeepAlive(scanningStatus);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setDownloadingUi(false);
        cancelButton.setEnabled(true);
        updateQueueUi();
        statusText.setText(scanningStatus);
        videoTitleText.setText(R.string.video_title_loading);
        progressBar.setProgress(0);
        percentText.setText(getString(R.string.percent_format, 0));
        String format = task.format;

        if (AuthCookieStore.X.equals(accountPlatform)) {
            startXAccountDiscovery(url, platformName, format);
        } else {
            startInstagramAccountDiscovery(url, platformName, format, accountCookieFile);
        }
    }

    private void startXAccountDiscovery(String url, String platformName, String format) {
        DownloadQueue.Task owner = accountTask;
        xAccountDiscovery = new XAccountMediaDiscovery(this,
                new XAccountMediaDiscovery.Listener() {
                    @Override
                    public void onComplete(String username, List<String> mediaUrls) {
                        if (accountTask != owner || !bulkMode) return;
                        xAccountDiscovery = null;
                        onAccountMediaDiscovered(platformName, username, mediaUrls, format);
                    }

                    @Override
                    public void onError(String detail, String diagnosticLog) {
                        if (accountTask != owner || !bulkMode) return;
                        xAccountDiscovery = null;
                        finishBulkDiscovery(false, detail);
                        showAccountDiagnosticLog(platformName, diagnosticLog);
                    }
                });
        try {
            xAccountDiscovery.start(url);
        } catch (Throwable error) {
            // Keep the partially started discovery reachable for cancellation/cleanup.
            finishBulkDiscovery(false, safeMessage(error));
        }
    }

    private void startInstagramAccountDiscovery(String url, String platformName,
                                                String format, File cookieFile) {
        DownloadQueue.Task owner = accountTask;
        instagramAccountDiscovery = new InstagramAccountMediaDiscovery(this,
                new InstagramAccountMediaDiscovery.Listener() {
                    @Override
                    public void onComplete(String username, List<String> mediaUrls) {
                        if (accountTask != owner || !bulkMode) return;
                        instagramAccountDiscovery = null;
                        onAccountMediaDiscovered(platformName, username, mediaUrls, format);
                    }

                    @Override
                    public void onError(String detail, String diagnosticLog) {
                        if (accountTask != owner || !bulkMode) return;
                        instagramAccountDiscovery = null;
                        finishBulkDiscovery(false, detail);
                        showAccountDiagnosticLog(platformName, diagnosticLog);
                    }
                });
        try {
            instagramAccountDiscovery.start(url, cookieFile);
        } catch (Throwable error) {
            // Keep the partially started discovery reachable for cancellation/cleanup.
            finishBulkDiscovery(false, safeMessage(error));
        }
    }

    private void onAccountMediaDiscovered(String platformName, String username,
                                          List<String> urls, String format) {
        if (!bulkMode) {
            return;
        }
        bulkUsername = username;
        bulkScanning = false;
        if (urls.isEmpty()) {
            finishBulkDiscovery(false,
                    getString(R.string.no_account_media, platformName));
            return;
        }
        // Discovery can report one post through several links; keep the first, newest-first order.
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String mediaUrl : urls) {
            if (seen.add(DownloadedMediaHistory.normalizeUrl(mediaUrl))) bulkMediaUrls.add(mediaUrl);
        }
        if (bulkMediaUrls.size() < urls.size()) {
            logDownload("중복 미디어 링크 제외: " + (urls.size() - bulkMediaUrls.size()) + "개");
        }
        bulkTotal = bulkMediaUrls.size();
        videoTitleText.setText(getString(
                R.string.bulk_account_title, platformName, bulkUsername));
        updateQueueUi();
        statusText.setText(getString(R.string.bulk_found, bulkTotal));
        startNextBulkDownload(format);
    }

    private void showAccountDiagnosticLog(String platformName, String diagnosticLog) {
        String dialogTitle = getString(R.string.account_diagnostic_title, platformName);
        Log.e(TAG + "-" + platformName + "-Diagnostic", diagnosticLog);
        // Discovery callbacks can arrive after this Activity's window has gone away.
        if (activityDestroyed || isFinishing()) return;
        TextView logView = new TextView(this);
        logView.setText(diagnosticLog);
        logView.setTextColor(getColor(R.color.text_primary));
        logView.setTextSize(12);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(dp(16), dp(12), dp(16), dp(12));

        ScrollView scrollView = new ScrollView(this);
        scrollView.addView(logView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle(dialogTitle)
                .setView(scrollView)
                .setNeutralButton(R.string.copy_log, (dialog, which) -> {
                    ClipboardManager clipboard = (ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(ClipData.newPlainText(
                            dialogTitle, diagnosticLog));
                    toast(R.string.log_copied);
                })
                .setPositiveButton(R.string.close, null)
                .show();
    }

    private void startNextBulkDownload() {
        startNextBulkDownload(accountTask == null ? selectedFormat() : accountTask.format);
    }

    private void startNextBulkDownload(String format) {
        if (!bulkMode || bulkScanning || downloading) {
            return;
        }
        if (wifiOnlySwitch.isChecked() && !isWifiConnected()) {
            statusText.setText(getString(R.string.wifi_waiting, bulkMediaUrls.size()));
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            return;
        }
        boolean audioOnly = accountTask != null && accountTask.audioOnly;
        String url;
        int skippedBefore = bulkSkipped;
        // Skip only when the output still exists.
        while ((url = bulkMediaUrls.pollFirst()) != null
                && isBulkMediaAlreadyDownloaded(url, format, audioOnly)) {
            bulkSkipped++;
        }
        if (bulkSkipped > skippedBefore) {
            logDownload("이미 받은 미디어 건너뜀: " + (bulkSkipped - skippedBefore) + "개");
            updateQueueUi();
        }
        if (url == null) {
            finishBulkDiscovery(true, null);
            return;
        }
        statusText.setText(getString(R.string.bulk_attempting,
                bulkProcessed() + 1, bulkTotal));
        startDownload(new DownloadQueue.Task(url, format, false, audioOnly,
                accountTask != null && accountTask.httpsAssist));
    }

    private boolean isBulkMediaAlreadyDownloaded(String url, String format, boolean audioOnly) {
        // Social posts may have several files. Check each one after discovery.
        return ExistingDownloadLookup.findExistingMediaForUrl(
                this, publicDownloadDirectory(), url, audioOnly, false, DownloadFormatSelector.extension(format)) != null;
    }

    private File publicDownloadDirectory() {
        return new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "YTDown");
    }

    private String findAlreadyDownloadedReason(DownloadQueue.Task task) {
        if (task == null || task.account) return null;
        if (!task.copyPrefix.isEmpty()) return null;
        String existing = ExistingDownloadLookup.findExistingMediaForUrl(
                this, publicDownloadDirectory(), task.url, task.audioOnly, false, DownloadFormatSelector.extension(task.format));
        if (existing != null) {
            return "이미 저장된 파일 확인(" + existing + "): 중복 다운로드를 건너뛰었습니다.";
        }
        return null;
    }

    private int bulkProcessed() {
        return bulkAttempted + bulkSkipped;
    }

    private void finishBulkDiscovery(boolean success, String detail) {
        if (xAccountDiscovery != null) {
            xAccountDiscovery.cancel();
            xAccountDiscovery = null;
        }
        if (instagramAccountDiscovery != null) {
            instagramAccountDiscovery.cancel();
            instagramAccountDiscovery = null;
        }
        bulkMode = false;
        bulkScanning = false;
        lastCancelButtonPressAt = 0;
        bulkMediaUrls.clear();
        stopKeepAlive();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setDownloadingUi(false);
        updateQueueUi();
        if (success) {
            progressBar.setProgress(100);
            percentText.setText(getString(R.string.percent_format, 100));
            // A rescan with nothing new is a normal completion, not a failure.
            String completionText = bulkAttempted == 0 && bulkSkipped > 0
                    ? getString(R.string.bulk_all_skipped, bulkUsername, bulkSkipped)
                    : getString(R.string.bulk_complete, bulkUsername, bulkAttempted,
                            bulkSucceeded, bulkFailed);
            if (bulkAttempted > 0 && bulkSkipped > 0) {
                completionText += getString(R.string.bulk_skipped, bulkSkipped);
            }
            if (bulkFailed > 0) {
                completionText += getString(R.string.bulk_failures_hint);
            }
            statusText.setText(completionText);
            logDownload(completionText);
            clearDownloadNotifications();
        } else {
            statusText.setText(getString(R.string.status_with_detail,
                    getString(R.string.status_failed), detail));
            logDownload("계정 미디어 검색 실패: " + detail);
            clearDownloadNotifications();
        }
        accountTask = null;
        shutdownExecutorIfDestroyed();
        if (!activityDestroyed) startNextQueuedDownload();
    }

    private void enqueueOrStart(String url, String format) {
        enqueueTask(new DownloadQueue.Task(DownloadUrlPolicy.normalize(url), format,
                false, audioSelected(), httpsAssistSwitch.isChecked(), saveCopySwitch.isChecked()));
    }

    private void enqueueTask(DownloadQueue.Task task) {
        String url = task.url;
        if (!task.account) {
            String skipReason = findAlreadyDownloadedReason(task);
            if (skipReason != null) {
                DownloadLogStore.append(getApplicationContext(), task.url, skipReason);
                if (!downloading && !bulkMode) {
                    statusText.setText(R.string.already_downloaded_skipped);
                }
                toast(R.string.already_downloaded_skipped);
                return;
            }
        }
        if (bulkMode || downloading || downloadQueue.size() > 0
                || (wifiOnlySwitch.isChecked() && !isWifiConnected())) {
            // A running account scan only sees media found before it started, so one follow-up
            // scan of the same account may wait in the queue; already saved media are skipped
            // by the per-media download path. The pending check keeps it to a single rescan.
            boolean accountRescan = task.account && accountTask != null
                    && DownloadQueue.sameUrl(url, accountTask.url);
            if (downloadQueue.contains(url)) {
                toast(task.account ? R.string.account_rescan_already_queued
                        : R.string.already_downloading);
                return;
            }
            if (DownloadQueue.sameUrl(url, activeUrl)
                    || (accountTask != null && DownloadQueue.sameUrl(url, accountTask.url)
                    && !accountRescan)) {
                toast(R.string.already_downloading);
                return;
            }
            if (downloadQueue.isFull()) {
                Toast.makeText(this, getString(R.string.queue_full, DownloadQueue.MAX_PENDING),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            downloadQueue.offer(task, activeUrl);
            if (!task.copyPrefix.isEmpty()) saveCopySwitch.setChecked(false);
            updateQueueUi();
            Toast.makeText(this, getString(accountRescan ? R.string.account_rescan_queued
                            : R.string.queue_added, downloadQueue.size()),
                    Toast.LENGTH_SHORT).show();
            if (downloading) {
                showProgressNotification(currentProgress, false);
            } else {
                maybeStartWaitingDownload();
            }
            return;
        }
        lastCancelButtonPressAt = 0;
        startTask(task);
        // Mirror the queue-added toast for the first download, but only once it really started
        // (login/storage failures already show their own message).
        if (task.account ? accountTask == task : (downloading && activeTask == task)) {
            if (!task.copyPrefix.isEmpty()) saveCopySwitch.setChecked(false);
            toast(task.account ? R.string.account_download_started : R.string.download_started);
        }
    }

    private void startTask(DownloadQueue.Task task) {
        if (task.account) startAccountDownload(task);
        else startDownload(task);
    }

    private void startDownload(DownloadQueue.Task task) {
        boolean streamStaging = Build.VERSION.SDK_INT >= 29 && !task.audioOnly
                && AuthCookieStore.PORNHUB.equals(AuthCookieStore.platformForUrl(task.url));
        File outputDirectory = streamStaging ? new File(getCacheDir(), "stream-downloads") : new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "YTDown");
        if (!outputDirectory.exists() && !outputDirectory.mkdirs()) {
            statusText.setText(R.string.status_failed);
            if (bulkMode) {
                finishBulkDiscovery(false, getString(R.string.status_failed));
            } else {
                downloadQueue.clear();
                updateQueueUi();
                stopKeepAlive();
                clearDownloadNotifications();
            }
            return;
        }

        activeUrl = task.url;
        DownloadLogStore.start(this, task.url, task.format);
        logDownload("다운로드 작업 시작");
        logDownload(task.audioOnly ? "음원만 추출: M4A · 사진/동영상 저장 안 함"
                : "사진·동영상 다운로드 모드");
        downloading = true;
        long generation = ++downloadGeneration;
        activeUrl = task.url;
        activeTask = task;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setDownloadingUi(true);
        statusText.setText(R.string.status_starting);
        videoTitleText.setText(R.string.video_title_loading);
        videoTitleText.setTextColor(getColor(R.color.text_secondary));
        progressBar.setProgress(0);
        percentText.setText(getString(R.string.percent_format, 0));
        currentProgress = 0;
        currentProgressIndeterminate = false;
        progressBar.setIndeterminate(false);
        lastStreamNotificationAt = 0;
        lastNotificationProgress = -1;
        currentVideoTitle = getString(R.string.video_title_loading);
        startKeepAlive(currentVideoTitle);
        showProgressNotification(0, true);

        File cookieFile = null;
        String platform = AuthCookieStore.platformForUrl(task.url);
        if (platform != null) {
            try {
                cookieFile = AuthCookieStore.exportCookies(this, platform);
            } catch (Exception error) {
                Log.w(TAG, "Failed to export login cookies", error);
            }
            logDownload("로그인 쿠키: " + AuthCookieStore.displayName(platform) + " "
                    + (cookieFile != null && cookieFile.isFile() ? "적용됨" : "없음"));
        }
        File downloadCookieFile = cookieFile;
        activeDownloadFuture = executor.submit(() -> {
            workerLogUrl.set(task.url);
            try {
                synchronized (IncompleteFiles.IO_LOCK) {
                    executeDownload(task.url, outputDirectory, task.format, task.audioOnly, task.httpsAssist, task.copyPrefix,
                            downloadCookieFile, generation);
                }
            } finally { workerLogUrl.remove(); }
        });
    }

    private void startNextQueuedDownload() {
        if (activityDestroyed || downloading || bulkMode) return;
        if (wifiOnlySwitch.isChecked() && !isWifiConnected()) {
            updateQueueUi();
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            stopKeepAlive();
            clearDownloadNotifications();
            return;
        }
        boolean skippedAny = false;
        DownloadQueue.Task next;
        while ((next = downloadQueue.poll()) != null) {
            if (!next.account) {
                String skipReason = findAlreadyDownloadedReason(next);
                if (skipReason != null) {
                    DownloadLogStore.append(getApplicationContext(), next.url, skipReason);
                    skippedAny = true;
                    continue;
                }
            }
            break;
        }
        updateQueueUi();
        if (next != null) {
            startTask(next);
        } else if (skippedAny) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            stopKeepAlive();
            clearDownloadNotifications();
            statusText.setText(R.string.already_downloaded_skipped);
            toast(R.string.already_downloaded_skipped);
        }
    }

    private void updateQueueUi() {
        if (cancelButton != null) {
            cancelButton.setEnabled(downloading || bulkMode || downloadQueue.size() > 0);
        }
        if (queueStatusText != null) {
            queueStatusText.setText(!downloading && wifiOnlySwitch != null
                    && wifiOnlySwitch.isChecked() && !isWifiConnected()
                    && (downloadQueue.size() > 0 || bulkMode)
                    ? getString(R.string.wifi_waiting,
                            bulkMode ? bulkMediaUrls.size() : downloadQueue.size())
                    : bulkMode
                    ? (bulkScanning ? "계정 미디어 검색 중" : getString(R.string.bulk_progress, bulkProcessed(), bulkTotal))
                            + " · 대기 " + downloadQueue.size() + "개"
                    : getString(R.string.queue_status, downloadQueue.size(), DownloadQueue.MAX_PENDING));
        }
        if (queueListButton != null) {
            queueListButton.setEnabled(downloadQueue.size() > 0 || accountTask != null);
        }
        if (queueDialog != null) queueDialog.refresh();
    }

    private void showQueueDialog() {
        if (accountTask == null && downloadQueue.size() == 0) {
            toast(R.string.queue_empty);
            return;
        }
        if (queueDialog == null) {
            queueDialog = new DownloadQueueDialog(this, new DownloadQueueDialog.Host() {
                @Override
                public List<DownloadQueueDialog.Item> items() {
                    return queueDialogItems();
                }

                @Override
                public int pendingCount() {
                    return downloadQueue.size();
                }

                @Override
                public void cancel(DownloadQueue.Task task) {
                    if (task == accountTask) {
                        cancelDownload(false);
                        startNextQueuedDownload();
                    } else if (downloadQueue.remove(task.url)) {
                        updateQueueUi();
                        toast(R.string.queue_item_cancelled);
                    }
                }
            });
        }
        queueDialog.show();
    }

    private List<DownloadQueueDialog.Item> queueDialogItems() {
        List<DownloadQueueDialog.Item> items = new ArrayList<>();
        if (accountTask != null) {
            items.add(new DownloadQueueDialog.Item(accountTask, true, false, bulkScanning
                    ? getString(R.string.queue_state_scanning)
                    : getString(R.string.queue_state_bulk, bulkProcessed(), bulkTotal)));
        }
        List<DownloadQueue.Task> pending = downloadQueue.snapshot();
        for (int index = 0; index < pending.size(); index++) {
            DownloadQueue.Task task = pending.get(index);
            boolean rescan = task.account && accountTask != null
                    && DownloadQueue.sameUrl(task.url, accountTask.url);
            items.add(new DownloadQueueDialog.Item(task, false, rescan,
                    getString(R.string.queue_state_waiting, index + 1)));
        }
        return items;
    }

    private boolean isWifiConnected() {
        if (connectivityManager == null) {
            connectivityManager = getSystemService(ConnectivityManager.class);
        }
        for (Network network : connectivityManager.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);
            if (capabilities != null
                    && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return true;
            }
        }
        return false;
    }

    private void maybeStartWaitingDownload() {
        if (downloading) {
            return;
        }
        if (bulkMode) {
            startNextBulkDownload();
        } else if (downloadQueue.size() > 0) {
            startNextQueuedDownload();
        }
    }

    private void registerNetworkCallback() {
        connectivityManager = getSystemService(ConnectivityManager.class);
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                runOnUiThread(() -> {
                    if (!activityDestroyed) {
                        updateQueueUi();
                        if (isWifiConnected()) {
                            maybeStartWaitingDownload();
                        }
                    }
                });
            }

            @Override
            public void onLost(Network network) {
                runOnUiThread(() -> {
                    if (!activityDestroyed) {
                        updateQueueUi();
                    }
                });
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                runOnUiThread(() -> {
                    if (!activityDestroyed) {
                        updateQueueUi();
                        if (isWifiConnected()) {
                            maybeStartWaitingDownload();
                        }
                    }
                });
            }
        };
        connectivityManager.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), networkCallback);
    }

    private void executeDownload(String url, File outputDirectory, String format,
                                 boolean audioOnly, boolean httpsAssist, String copyPrefix, File cookieFile, long generation) {
        if (!isDownloadActive(generation)) return;
        HttpsConnectionAssist.Lease lease = null;
        try {
            boolean maskedPlatform = AuthCookieStore.PORNHUB.equals(AuthCookieStore.platformForUrl(url));
            if (maskedPlatform && (cookieFile == null || !cookieFile.isFile())) {
                String detail = getString(R.string.masked_login_required);
                logDownload(detail);
                runOnUiThread(() -> finishDownload(generation, false, detail));
                return;
            }
            if (httpsAssist && maskedPlatform) {
                lease = HttpsConnectionAssist.acquire();
                logDownload("*** HTTPS 연결 보조 ON · 인증서 검증 유지");
            }
            executeDownloadWithTransport(url, outputDirectory, format, audioOnly, copyPrefix,
                    cookieFile, generation, lease == null ? null : lease.proxyUrl());
        } catch (Exception error) {
            String detail = getString(R.string.https_assist_failed);
            logDownload(detail);
            runOnUiThread(() -> finishDownload(generation, false, detail));
        } finally {
            if (lease != null) {
                logDownload("HTTPS 연결 보조 종료: TLS 분할=" + lease.fragmentedCount()
                        + ", 연결 오류=" + lease.failureCount());
                lease.close();
            }
        }
    }

    private void executeDownloadWithTransport(String url, File outputDirectory, String format,
                                 boolean audioOnly, String copyPrefix, File cookieFile, long generation, String proxyUrl) {
        if (!isDownloadActive(generation)) {
            return;
        }
        // Audio-only must never take the image/direct-video shortcut or photo fallback.
        boolean socialUrl = !audioOnly && SocialImageDownloader.supports(url);
        logDownload(socialUrl
                ? "소셜 게시물 감지: 구조화된 전체 미디어를 먼저 실행"
                : "일반 동영상 주소 감지");

        int imageCount = 0;
        int directVideoCount = 0;
        boolean structuredHasVideo = false;
        boolean structuredUnresolvedVideo = false;
        boolean socialAllSkipped = false;
        Throwable photoError = null;
        if (socialUrl) {
            try {
                logDownload("구조화된 전체 사진·동영상 항목 우선 검사");
                SocialImageDownloader.Result result = downloadSocialMedia(
                        url, outputDirectory, cookieFile, false, true, copyPrefix, generation);
                imageCount = result.imageCount;
                directVideoCount = result.videoCount;
                structuredHasVideo = result.hasVideo;
                structuredUnresolvedVideo = result.unresolvedVideo;
                socialAllSkipped = result.allSkipped();
                logDownload("구조화된 미디어 결과: 사진 " + imageCount
                        + "개, 직접 영상 " + directVideoCount
                        + "개, 건너뜀 " + (result.skippedImageCount + result.skippedVideoCount)
                        + "개, 영상 표시=" + structuredHasVideo
                        + ", 미해결 영상=" + structuredUnresolvedVideo);
                if (!structuredUnresolvedVideo
                        && (directVideoCount > 0 || (imageCount > 0 && !structuredHasVideo))) {
                    if (!socialAllSkipped) {
                        MediaScannerConnection.scanFile(this,
                                new String[]{outputDirectory.getAbsolutePath()}, null, null);
                    }
                    logDownload(socialAllSkipped
                            ? "구조화된 전체 미디어가 이미 저장되어 건너뜀"
                            : "구조화된 전체 미디어 다운로드 완료");
                    final boolean skippedOnly = socialAllSkipped;
                    runOnUiThread(() -> finishDownload(generation, true, null, skippedOnly));
                    return;
                }
            } catch (InterruptedException cancelled) {
                return;
            } catch (SocialImageDownloader.InstagramLoginRequiredException loginRequired) {
                logDownload("Instagram 로그인·보안 확인 필요");
                runOnUiThread(() -> finishDownload(generation, false, loginRequired.getMessage()));
                return;
            } catch (SocialImageDownloader.InstagramMediaException incomplete) {
                logDownload(incomplete.getMessage());
                runOnUiThread(() -> finishDownload(generation, false, incomplete.getMessage()));
                return;
            } catch (Throwable error) {
                photoError = error;
                logDownload("구조화된 미디어 검사 실패: " + safeMessage(error));
            }
        }

        if (copyPrefix.isEmpty() && imageCount == 0 && directVideoCount == 0) {
            String existingMedia = ExistingDownloadLookup.findExistingMediaForUrl(
                    this, publicDownloadDirectory(), url, audioOnly, true, DownloadFormatSelector.extension(format));
            if (existingMedia != null) {
                logDownload("이미 저장된 파일 확인(" + existingMedia + "): yt-dlp 다운로드 건너뜀");
                runOnUiThread(() -> finishDownload(generation, true, null, true));
                return;
            }
        }

        // This site uses short-lived session/media tokens. Extract once inside the
        // cancellable download process instead of requesting the page twice.
        boolean singlePass = AuthCookieStore.PORNHUB.equals(AuthCookieStore.platformForUrl(url));
        if (singlePass) {
            logDownload("*** 세션 유지 · 제목 확인과 다운로드를 한 번의 추출로 실행");
        } else try {
            YoutubeDLRequest infoRequest = new YoutubeDLRequest(url);
            if (BrowserRequestHeaders.apply(url, browserDefaultUserAgent, infoRequest::addOption)) {
                logDownload("*** Chrome 호환 헤더 적용 · 로그인 쿠키 유지");
            }
            if (proxyUrl != null) infoRequest.addOption("--proxy", proxyUrl);
            if (cookieFile != null && cookieFile.isFile()) {
                infoRequest.addOption("--cookies", cookieFile.getAbsolutePath());
            }
            VideoInfo info = YoutubeDL.getInstance().getInfo(infoRequest);
            String title = info == null ? null : info.getTitle();
            if (info != null) {
                logDownload("메타데이터 확인: extractor=" + info.getExtractor()
                        + ", duration=" + info.getDuration() + "초, ext=" + info.getExt());
            }
            if (!TextUtils.isEmpty(title)) {
                currentVideoTitle = title;
                runOnUiThread(() -> {
                    if (!isDownloadActive(generation)) {
                        return;
                    }
                    videoTitleText.setText(title);
                    videoTitleText.setTextColor(getColor(R.color.text_primary));
                    statusText.setText(R.string.status_starting);
                });
                if (isDownloadActive(generation)) {
                    showProgressNotification(currentProgress, false);
                }
            }
        } catch (Throwable error) {
            if (!isDownloadActive(generation)) {
                return;
            }
            Log.w(TAG, "Failed to read video title", error);
            logDownload("메타데이터 확인 실패: " + safeMessage(error));
            runOnUiThread(() -> {
                if (isDownloadActive(generation)) {
                    videoTitleText.setText(R.string.video_title_unavailable);
                }
            });
        }

        if (!isDownloadActive(generation)) {
            return;
        }
        YoutubeDLRequest request = new YoutubeDLRequest(url);
        BrowserRequestHeaders.apply(url, browserDefaultUserAgent, request::addOption);
        if (singlePass) {
            request.addOption("--no-simulate");
            request.addOption("--no-quiet");
            request.addOption("--progress");
            request.addOption("--print", "before_dl:" + DownloadTitleParser.MARKER + "%(title)j");
            if (!audioOnly) {
                request.addOption("--print", FfmpegProgressTracker.DURATION_TEMPLATE);
            }
        }
        if (proxyUrl != null) request.addOption("--proxy", proxyUrl);
        try {
            if (FfmpegStreamDownloadOptions.apply(singlePass, audioOnly,
                    new File(getApplicationInfo().nativeLibraryDir, "libffmpeg.so"),
                    new File(getNoBackupFilesDir(),
                            "youtubedl-android/packages/python/usr/etc/tls/cert.pem"),
                    request::addOption)) {
                logDownload("*** FFmpeg 직접 스트리밍 저장 · HTTPS 인증서 검증 유지");
            }
        } catch (java.io.IOException dependencyError) {
            runOnUiThread(() -> finishDownload(generation, false,
                    "FFmpeg 또는 HTTPS 인증서 파일을 확인할 수 없습니다. 앱을 다시 실행해 주세요."));
            return;
        }
        request.addOption("--yes-playlist");
        request.addOption("--no-mtime");
        request.addOption("--no-overwrites");
        // A persistent archive cannot tell whether the user deleted the output.
        if (audioOnly) {
            request.addOption("--extract-audio");
            request.addOption("--audio-format", "m4a");
            request.addOption("--no-keep-video");
            request.addOption("--no-simulate");
            request.addOption("--progress");
            request.addOption("--print", "after_move:"
                    + DownloadArtifactTracker.AUDIO_PATH_MARKER + "%(filepath)j");
        } else {
            if ("mkv".equals(DownloadFormatSelector.extension(format))) {
                request.addOption("--merge-output-format", "mkv");
            }
            if (singlePass) {
                request.addOption("--print", "after_move:"
                        + DownloadArtifactTracker.VIDEO_PATH_MARKER + "%(filepath)j");
            }
        }
        if (cookieFile != null && cookieFile.isFile()) {
            request.addOption("--cookies", cookieFile.getAbsolutePath());
        }
        request.addOption("-f", singlePass && !audioOnly
                ? DownloadFormatSelector.forStreamVideo(format) : format);
        // Do not mistake a saved stream of another quality for the selected format.
        request.addOption("-o", DownloadFormatSelector.outputTemplate(
                outputDirectory, audioOnly, singlePass && !audioOnly, copyPrefix));

        Map<String, String> filesBeforeVideoDownload =
                DownloadArtifactTracker.snapshot(outputDirectory);
        AtomicBoolean alreadyDownloaded = new AtomicBoolean(false);
        AtomicBoolean titleReceived = new AtomicBoolean(false);
        FfmpegProgressTracker streamProgress = new FfmpegProgressTracker();
        Function3<Float, Long, String, Unit> callback = (progress, eta, line) -> {
            if (!isDownloadActive(generation)) {
                try {
                    YoutubeDL.getInstance().destroyProcessById(PROCESS_ID);
                } catch (Throwable ignored) {
                    // Cancellation may have already removed the process.
                }
                return Unit.INSTANCE;
            }
            String extractedTitle = singlePass ? DownloadTitleParser.parse(line) : null;
            if (extractedTitle != null) {
                titleReceived.set(true);
                currentVideoTitle = extractedTitle;
                runOnUiThread(() -> {
                    if (isDownloadActive(generation)) {
                        videoTitleText.setText(extractedTitle);
                        videoTitleText.setTextColor(getColor(R.color.text_primary));
                    }
                });
                showProgressNotification(currentProgress, false);
                return Unit.INSTANCE;
            }
            if (ExistingDownloadLookup.isAlreadyDownloadedOutput(line)) {
                alreadyDownloaded.set(true);
            }
            if (singlePass && !audioOnly) {
                if (FfmpegProgressTracker.isProtocolLine(line)) {
                    FfmpegProgressTracker.Snapshot snapshot = streamProgress.accept(line);
                    if (snapshot != null) updateStreamDownloadProgress(snapshot, generation);
                }
                // The library returns its last yt-dlp percentage (-1 for external FFmpeg).
                // Do not let unrelated title/path/status lines overwrite the stream timeline.
                return Unit.INSTANCE;
            }
            int value = Math.max(0, Math.min(100, Math.round(progress)));
            updateDownloadProgress(value, line, generation);
            return Unit.INSTANCE;
        };

        boolean videoDownloaded = false;
        boolean ytDlpSkippedOnly = false;
        int ytDlpVideoCount = 0;
        Throwable videoError = null;
        try {
            logDownload(audioOnly ? "yt-dlp 음원 추출 실행 · M4A"
                    : "yt-dlp 전체 동영상 항목 다운로드 실행");
            YoutubeDLResponse response = YoutubeDL.getInstance().execute(request, PROCESS_ID, callback);
            if (!isDownloadActive(generation)) {
                return;
            }
            if (audioOnly) {
                logDownload("최종 음원 경로 보고: "
                        + (response.getOut().contains(DownloadArtifactTracker.AUDIO_PATH_MARKER) ? "있음" : "없음"));
                List<File> audioFiles = DownloadArtifactTracker.completedAudioFiles(
                        outputDirectory, response.getOut());
                if (audioFiles.isEmpty()) {
                    if (alreadyDownloaded.get()) {
                        logDownload("이미 추출된 음원이라 중복 다운로드를 건너뛰었습니다.");
                        runOnUiThread(() -> finishDownload(generation, true, null, true));
                        return;
                    }
                    throw new IllegalStateException("실제 M4A 음원 파일이 없습니다. 사진 전용 게시물이나 음원 없는 영상은 추출할 수 없습니다.");
                }
                String[] paths = new String[audioFiles.size()];
                for (int index = 0; index < audioFiles.size(); index++) {
                    File audio = audioFiles.get(index);
                    paths[index] = audio.getAbsolutePath();
                    logDownload("실제 음원 확인: " + audio.getName() + " (" + audio.length() + " bytes)");
                }
                MediaScannerConnection.scanFile(this, paths, null, null);
                logDownload("음원 추출 완료: " + audioFiles.size() + "개 · M4A");
                runOnUiThread(() -> finishDownload(generation, true, null));
                return;
            }
            List<File> videoFiles = DownloadArtifactTracker.changedVideos(
                    outputDirectory, filesBeforeVideoDownload);
            if (singlePass) {
                List<File> completedFiles = DownloadArtifactTracker.completedVideoFiles(
                        outputDirectory, response.getOut());
                logDownload("최종 영상 경로 확인: " + completedFiles.size() + "개");
                videoFiles = new java.util.ArrayList<>(videoFiles);
                for (File completed : completedFiles) {
                    boolean included = false;
                    for (File changed : videoFiles) {
                        if (changed.getAbsolutePath().equals(completed.getAbsolutePath())) included = true;
                    }
                    if (!included) videoFiles.add(completed);
                }
            }
            if (videoFiles.isEmpty() && !alreadyDownloaded.get()) {
                throw new IllegalStateException(
                        "yt-dlp가 실제 동영상 파일을 만들지 않았습니다.");
            }
            for (File videoFile : videoFiles) {
                if (singlePass && Build.VERSION.SDK_INT >= 29) {
                    StreamVideoPublisher.publish(getApplicationContext(), videoFile,
                            () -> !isDownloadActive(generation));
                    logDownload("다운로드 폴더 저장·SHA-256 검증 완료: " + videoFile.length() + " bytes");
                }
                logDownload("실제 동영상 확인: " + videoFile.getName()
                        + " (" + videoFile.length() + " bytes)");
            }
            videoDownloaded = true;
            ytDlpSkippedOnly = videoFiles.isEmpty() && alreadyDownloaded.get();
            ytDlpVideoCount = Math.max(videoFiles.size(), alreadyDownloaded.get() ? 1 : 0);
            logDownload(ytDlpSkippedOnly
                    ? "이미 저장된 동영상이라 중복 다운로드를 건너뛰었습니다."
                    : "yt-dlp 전체 동영상 항목 다운로드 완료: " + ytDlpVideoCount + "개");
        } catch (Throwable error) {
            if (!isDownloadActive(generation)) {
                return;
            }
            if (singlePass && !audioOnly) {
                String diagnostics = FfmpegFailureDetails.summarize(safeMessage(error));
                for (String line : diagnostics.split("\n")) {
                    logDownload("FFmpeg 상세: " + line);
                }
                videoError = new java.io.IOException(diagnostics);
            } else {
                videoError = error;
            }
            if (singlePass && !titleReceived.get()) {
                runOnUiThread(() -> {
                    if (isDownloadActive(generation)) {
                        videoTitleText.setText(R.string.video_title_unavailable);
                    }
                });
            }
            logDownload((audioOnly ? "음원 추출 실패: " : "yt-dlp 동영상 다운로드 실패: ") + safeMessage(videoError));
        }

        if (socialUrl && !videoDownloaded && imageCount == 0
                && directVideoCount == 0 && isDownloadActive(generation)) {
            try {
                logDownload("동영상 실패 후 민감 게시물 사진 폴백 검사");
                SocialImageDownloader.Result result = downloadSocialMedia(
                        url, outputDirectory, cookieFile, true, true, copyPrefix, generation);
                imageCount = result.imageCount;
                directVideoCount = result.videoCount;
                structuredHasVideo = result.hasVideo;
                structuredUnresolvedVideo = result.unresolvedVideo;
                socialAllSkipped = result.allSkipped();
                logDownload("소셜 미디어 처리 결과: 사진 " + result.imageCount
                        + "개, 직접 영상 " + result.videoCount
                        + "개, 건너뜀 " + (result.skippedImageCount + result.skippedVideoCount)
                        + "개, 영상 표시=" + result.hasVideo);
            } catch (InterruptedException cancelled) {
                return;
            } catch (Throwable error) {
                photoError = error;
                logDownload("사진 다운로드 실패: " + safeMessage(error));
            }
        }

        if (!isDownloadActive(generation)) {
            return;
        }
        boolean unresolvedVideo = structuredUnresolvedVideo && !videoDownloaded;
        boolean success = !unresolvedVideo
                && (videoDownloaded || directVideoCount > 0 || imageCount > 0);
        boolean skippedDuplicate = success
                && ((ytDlpSkippedOnly && directVideoCount == 0 && imageCount == 0)
                || (!videoDownloaded && socialAllSkipped));
        String failureDetail = photoError instanceof SocialImageDownloader.LoginRequiredException
                ? safeMessage(photoError)
                : videoError != null ? safeMessage(videoError)
                : photoError != null ? safeMessage(photoError) : getString(R.string.status_failed);
        if (unresolvedVideo) {
            failureDetail = "게시물의 영상 항목을 실제 동영상 파일로 저장하지 못했습니다.";
        }
        if (!success) {
            String advice = DownloadFailureAdvice.forError(failureDetail);
            if (advice != null) {
                logDownload("실패 원인 안내: " + advice);
                failureDetail = advice + "\n\n" + failureDetail;
            }
        }
        if (success) {
            if (!skippedDuplicate && (!singlePass || Build.VERSION.SDK_INT < 29)) {
                MediaScannerConnection.scanFile(this,
                        new String[]{outputDirectory.getAbsolutePath()}, null, null);
            }
            logDownload(skippedDuplicate
                    ? "이미 저장된 미디어라 중복 다운로드를 건너뛰었습니다."
                    : "전체 미디어 완료: 영상="
                            + (ytDlpVideoCount + directVideoCount) + "개, 사진=" + imageCount + "개");
        }
        final String finalFailureDetail = failureDetail;
        runOnUiThread(() -> finishDownload(
                generation, success, success ? null : finalFailureDetail, skippedDuplicate));
    }

    private SocialImageDownloader.Result downloadSocialMedia(
            String url, File outputDirectory, File cookieFile,
            boolean allowAmbiguousFallback, boolean downloadDirectVideos, String copyPrefix,
            long generation) throws Exception {
        return SocialImageDownloader.download(
                MainActivity.this, url, outputDirectory, cookieFile,
                allowAmbiguousFallback, downloadDirectVideos,
                new SocialImageDownloader.Listener() {
                    @Override public String copyPrefix() { return copyPrefix; }

                    @Override
                    public void onTitle(String title) {
                        if (!isDownloadActive(generation)) {
                            return;
                        }
                        currentVideoTitle = title;
                        runOnUiThread(() -> {
                            if (isDownloadActive(generation)) {
                                videoTitleText.setText(title);
                                videoTitleText.setTextColor(getColor(R.color.text_primary));
                            }
                        });
                    }

                    @Override
                    public void onProgress(int progress) {
                        updateDownloadProgress(progress, null, generation);
                    }

                    @Override
                    public void onLog(String message) {
                        logDownload(message);
                    }

                    @Override
                    public boolean isCancelled() {
                        return !isDownloadActive(generation);
                    }
                });
    }

    private void logDownload(String message) {
        String url = workerLogUrl.get();
        if (url == null) url = activeUrl;
        if (url == null && accountTask != null) url = accountTask.url;
        DownloadLogStore.append(getApplicationContext(), url, message);
    }

    private boolean isDownloadActive(long generation) {
        return downloading && downloadGeneration == generation
                && !Thread.currentThread().isInterrupted();
    }

    private void updateDownloadProgress(int value, String detail, long generation) {
        if (!isDownloadActive(generation)) {
            return;
        }
        currentProgress = value;
        currentProgressIndeterminate = false;
        if (value != lastNotificationProgress) {
            lastNotificationProgress = value;
            showProgressNotification(value, false);
        }
        runOnUiThread(() -> {
            if (!isDownloadActive(generation)) {
                return;
            }
            progressBar.setIndeterminate(false);
            progressBar.setProgress(value);
            percentText.setText(getString(R.string.percent_format, value));
            if (!TextUtils.isEmpty(detail)) {
                statusText.setText(shortStatus(detail));
            }
        });
    }

    private void updateStreamDownloadProgress(FfmpegProgressTracker.Snapshot snapshot,
                                               long generation) {
        if (!isDownloadActive(generation)) return;
        boolean indeterminate = snapshot.percent < 0;
        boolean changed = currentProgressIndeterminate != indeterminate
                || currentProgress != Math.max(0, snapshot.percent);
        currentProgressIndeterminate = indeterminate;
        currentProgress = Math.max(0, snapshot.percent);
        String elapsed = android.text.format.DateUtils.formatElapsedTime(snapshot.elapsedSeconds);
        String size = android.text.format.Formatter.formatShortFileSize(this, snapshot.bytes);
        String detail = indeterminate
                ? getString(R.string.stream_progress_unknown, elapsed, size)
                : getString(R.string.stream_progress_known, elapsed,
                        android.text.format.DateUtils.formatElapsedTime(snapshot.durationSeconds), size);
        long now = SystemClock.elapsedRealtime();
        if (changed || now - lastStreamNotificationAt >= 1000) {
            lastStreamNotificationAt = now;
            lastNotificationProgress = currentProgress;
            showProgressNotification(currentProgress, indeterminate);
        }
        runOnUiThread(() -> {
            if (!isDownloadActive(generation)) return;
            progressBar.setIndeterminate(indeterminate);
            if (!indeterminate) progressBar.setProgress(snapshot.percent);
            percentText.setText(indeterminate ? getString(R.string.stream_progress_no_duration)
                    : getString(R.string.percent_format, snapshot.percent));
            statusText.setText(detail);
        });
    }

    private void requestCancelDownload() {
        if (!downloading && !bulkMode && downloadQueue.size() == 0) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastCancelButtonPressAt > 0
                && now - lastCancelButtonPressAt <= CANCEL_CONFIRM_WINDOW_MILLIS) {
            lastCancelButtonPressAt = 0;
            cancelDownload();
            return;
        }
        lastCancelButtonPressAt = now;
        toast(R.string.cancel_press_again);
    }

    private void cancelDownload() {
        cancelDownload(true);
    }

    private void cancelDownload(boolean clearPending) {
        if (!downloading && !bulkMode && downloadQueue.size() == 0) {
            return;
        }
        logDownload("사용자가 다운로드 취소");
        lastCancelButtonPressAt = 0;
        downloadGeneration++;
        accountTask = null;
        bulkScanning = false;
        if (xAccountDiscovery != null) {
            xAccountDiscovery.cancel();
            xAccountDiscovery = null;
        }
        if (instagramAccountDiscovery != null) {
            instagramAccountDiscovery.cancel();
            instagramAccountDiscovery = null;
        }
        Future<?> future = activeDownloadFuture;
        activeDownloadFuture = null;
        if (future != null) {
            future.cancel(true);
        }
        try {
            YoutubeDL.getInstance().destroyProcessById(PROCESS_ID);
        } catch (Throwable ignored) {
            // The process may already have exited.
        }
        downloading = false;
        activeUrl = null;
        activeTask = null;
        bulkMode = false;
        bulkMediaUrls.clear();
        if (clearPending) downloadQueue.clear();
        stopKeepAlive();
        updateQueueUi();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setDownloadingUi(false);
        statusText.setText(R.string.queue_cleared);
        clearDownloadNotifications();
        shutdownExecutorIfDestroyed();
    }

    private void finishDownload(long generation, boolean success, String detail) {
        finishDownload(generation, success, detail, false);
    }

    private void finishDownload(long generation, boolean success, String detail,
                                boolean skippedDuplicate) {
        if (!isDownloadActive(generation)) {
            return;
        }
        logDownload(skippedDuplicate ? "중복 파일 건너뜀"
                : (success ? "작업 성공" : "작업 실패: " + detail));
        downloading = false;
        activeDownloadFuture = null;
        activeUrl = null;
        activeTask = null;
        boolean sessionContinues = bulkMode || downloadQueue.size() > 0;
        if (!sessionContinues) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        setDownloadingUi(false);
        if (success) {
            progressBar.setIndeterminate(false);
            progressBar.setProgress(100);
            percentText.setText(getString(R.string.percent_format, 100));
            int statusMessage = skippedDuplicate
                    ? R.string.already_downloaded_skipped : R.string.status_complete;
            statusText.setText(statusMessage);
            if (!sessionContinues) {
                stopKeepAlive();
                clearDownloadNotifications();
                toast(statusMessage);
            }
        } else {
            statusText.setText(getString(R.string.status_with_detail,
                    getString(R.string.status_failed), detail));
            if (!sessionContinues) {
                stopKeepAlive();
                clearDownloadNotifications();
                toast(R.string.status_failed);
            }
        }
        if (bulkMode) {
            if (skippedDuplicate) {
                bulkSkipped++;
            } else {
                bulkAttempted++;
                if (success) {
                    bulkSucceeded++;
                } else {
                    bulkFailed++;
                }
            }
            updateQueueUi();
            if (bulkMediaUrls.isEmpty()) {
                finishBulkDiscovery(true, null);
            } else {
                statusText.setText(getString(R.string.bulk_waiting,
                        bulkProcessed(), bulkTotal));
                setDownloadingUi(false);
                cancelButton.setEnabled(true);
                startNextBulkDownload();
            }
            return;
        }
        if (sessionContinues) {
            startNextQueuedDownload();
        } else {
            lastCancelButtonPressAt = 0;
            shutdownExecutorIfDestroyed();
        }
    }

    private void setDownloadingUi(boolean active) {
        if (!active) {
            currentProgressIndeterminate = false;
            progressBar.setIndeterminate(false);
        }
        downloadButton.setEnabled(engineReady);
        bulkDownloadButton.setEnabled(engineReady);
        cancelButton.setEnabled(active || bulkMode || downloadQueue.size() > 0);
        urlInput.setEnabled(true);
        qualitySpinner.setEnabled(!audioSelected());
    }

    private void pasteUrl() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            toast(R.string.clipboard_empty);
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (TextUtils.isEmpty(text)) {
            toast(R.string.clipboard_empty);
            return;
        }
        urlInput.setText(text.toString().trim());
        urlInput.setSelection(urlInput.length());
    }

    private void maybeAutoStartFromClipboard() {
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (TextUtils.isEmpty(text)) {
            return;
        }
        String url = extractFirstUrl(text.toString());
        if (!isSupportedUrl(url)) {
            return;
        }

        urlInput.setText(url);
        urlInput.setSelection(urlInput.length());
        if (!isImmediateDownloadEnabled()
                || !engineReady
                || url.equals(lastAutoStartedUrl)) {
            return;
        }
        lastAutoStartedUrl = url;
        beginDownload();
    }

    private void readSharedUrl(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) {
            return;
        }
        sharedIntentActive = true;
        String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (!TextUtils.isEmpty(shared)) {
            String url = extractFirstUrl(shared);
            if (!isSupportedUrl(url)) {
                urlInput.setText(url);
                urlInput.setError(getString(R.string.invalid_url));
                return;
            }
            urlInput.setText(url);
            urlInput.setSelection(urlInput.length());
            pendingSharedUrl = isImmediateDownloadEnabled() ? url : null;
            maybeStartSharedDownload();
        }
    }

    private void maybeStartSharedDownload() {
        if (!isImmediateDownloadEnabled()) {
            pendingSharedUrl = null;
            return;
        }
        if (!engineReady || TextUtils.isEmpty(pendingSharedUrl)) {
            return;
        }
        String url = pendingSharedUrl;
        pendingSharedUrl = null;
        lastAutoStartedUrl = url;
        urlInput.setText(url);
        urlInput.setSelection(urlInput.length());
        beginDownload();
    }

    private boolean isImmediateDownloadEnabled() {
        return immediateDownloadSwitch == null || immediateDownloadSwitch.isChecked();
    }

    private static String extractFirstUrl(String text) {
        for (String part : text.split("\\s+")) {
            if (part.startsWith("https://") || part.startsWith("http://")) {
                return part;
            }
        }
        return text.trim();
    }

    private boolean hasStoragePermission() {
        return Build.VERSION.SDK_INT >= 29
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasNotificationPermission() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void registerDownloadServiceReceiver() {
        IntentFilter filter = new IntentFilter(DownloadKeepAliveService.ACTION_TIMEOUT);
        ContextCompat.registerReceiver(this, downloadServiceReceiver, filter,
                ContextCompat.RECEIVER_NOT_EXPORTED);
        serviceReceiverRegistered = true;
    }

    private void startKeepAlive(String title) {
        if (keepAliveStarted) {
            return;
        }
        getSystemService(NotificationManager.class).cancel(DOWNLOAD_RESULT_NOTIFICATION_ID);
        keepAliveStarted = DownloadKeepAliveService.start(this, title);
        if (!keepAliveStarted) {
            Log.w(TAG, "Download foreground protection could not be started");
        }
    }

    private void stopKeepAlive() {
        DownloadKeepAliveService.stop(this);
        keepAliveStarted = false;
    }

    private void clearDownloadNotifications() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.cancel(DOWNLOAD_NOTIFICATION_ID);
        manager.cancel(DOWNLOAD_RESULT_NOTIFICATION_ID);
    }

    private void shutdownExecutorIfDestroyed() {
        if (activityDestroyed && !downloading && !bulkMode) {
            executor.shutdownNow();
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notification_channel_description));
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    private Notification.Builder notificationBuilder() {
        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, intent, flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, DOWNLOAD_CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(contentIntent)
                .setColor(getColor(R.color.progress))
                .setOnlyAlertOnce(true);
    }

    private void showProgressNotification(int progress, boolean indeterminate) {
        if (!hasNotificationPermission()) {
            return;
        }
        Notification notification = notificationBuilder()
                .setContentTitle(downloadQueue.size() == 0
                        ? getString(R.string.notification_downloading)
                        : getString(R.string.notification_downloading_queued,
                                downloadQueue.size()))
                .setContentText(currentVideoTitle + " · "
                        + (indeterminate || currentProgressIndeterminate
                        ? getString(R.string.notification_downloading)
                        : getString(R.string.percent_format, progress)))
                .setProgress(100, progress, indeterminate || currentProgressIndeterminate)
                .setOngoing(true)
                .build();
        getSystemService(NotificationManager.class)
                .notify(DOWNLOAD_NOTIFICATION_ID, notification);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == STORAGE_PERMISSION_REQUEST) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (pendingBulkPermission) {
                    pendingBulkPermission = false;
                    beginAccountDownload();
                } else {
                    beginDownload();
                }
            } else {
                pendingBulkPermission = false;
                toast(R.string.permission_required);
            }
        } else if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            if (pendingBulkPermission) {
                pendingBulkPermission = false;
                beginAccountDownload();
            } else {
                beginDownload();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == LOGIN_REQUEST) {
            refreshLoginStatus();
            if (resultCode == RESULT_OK) {
                toast(R.string.login_saved);
            }
        }
    }

    private boolean isSupportedUrl(String value) {
        return DownloadUrlPolicy.isSupported(value)
                && !(getResources().getBoolean(R.bool.store_distribution)
                    && DownloadUrlPolicy.isRestrictedForStore(value));
    }

    private String selectedFormat() {
        return audioSelected() ? DownloadFormatSelector.forMode(0, true)
                : DownloadFormatSelector.video(qualitySpinner.getSelectedItemPosition(), selectedExtension(), false);
    }

    private String getAppVersionName() {
        try {
            String versionName = getPackageManager()
                    .getPackageInfo(getPackageName(), 0)
                    .versionName;
            return TextUtils.isEmpty(versionName) ? "-" : versionName;
        } catch (PackageManager.NameNotFoundException error) {
            Log.w(TAG, "Unable to read app version", error);
            return "-";
        }
    }

    private Button commandButton(int textResource, boolean primary) {
        Button button = new Button(this);
        button.setText(textResource);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setMaxLines(2);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setPadding(dp(12), dp(10), dp(12), dp(10));
        button.setStateListAnimator(null);
        button.setElevation(0);
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{getColor(R.color.disabled_text), primary ? Color.WHITE : getColor(R.color.text_primary)}));
        android.graphics.drawable.StateListDrawable faces = new android.graphics.drawable.StateListDrawable();
        faces.addState(new int[]{-android.R.attr.state_enabled}, rounded(getColor(R.color.input_surface), getColor(R.color.border), 1, 14));
        faces.addState(new int[]{}, rounded(
                primary ? getColor(R.color.accent) : Color.WHITE,
                primary ? getColor(R.color.accent) : getColor(R.color.border), 1, 14));
        button.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x183D5AF1), faces,
                rounded(Color.WHITE, Color.TRANSPARENT, 0, 14)));
        return button;
    }

    private TextView dashboardText(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value); text.setTextSize(size); text.setTextColor(color);
        text.setIncludeFontPadding(false);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private LinearLayout dashboardCard(String title, String subtitle) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(20), dp(18), dp(18));
        card.setBackground(rounded(Color.WHITE, getColor(R.color.border), 1, 22));
        place(card, dashboardText(title, 18, getColor(R.color.text_primary), true), subtitle == null ? 16 : 8);
        if (subtitle != null) place(card, dashboardText(subtitle, 12, getColor(R.color.text_secondary), false), 18);
        return card;
    }

    private FrameLayout urlField() {
        FrameLayout field = new FrameLayout(this);
        urlInput.setPadding(dp(14), 0, dp(56), 0);
        field.addView(urlInput, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);

        ImageButton clear = new ImageButton(this);
        clear.setImageResource(R.drawable.ic_clear_url);
        clear.setColorFilter(getColor(R.color.text_secondary));
        clear.setContentDescription(getString(R.string.clear_url));
        clear.setBackgroundResource(android.R.drawable.list_selector_background);
        clear.setPadding(0, 0, 0, 0);
        clear.setOnClickListener(v -> {
            urlInput.getText().clear();
            urlInput.setError(null);
            urlInput.requestFocus();
        });
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                dp(48), dp(48), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        params.rightMargin = dp(4);
        field.addView(clear, params);
        clear.setVisibility(urlInput.length() == 0 ? View.GONE : View.VISIBLE);
        urlInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        return field;
    }

    private void place(LinearLayout parent, View child, int bottomDp) {
        if (child.getParent() instanceof android.view.ViewGroup)
            ((android.view.ViewGroup) child.getParent()).removeView(child);
        parent.addView(child, matchWrap(dp(bottomDp)));
    }

    private GradientDrawable rounded(int fill, int stroke, int strokeDp, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        drawable.setStroke(dp(strokeDp), stroke);
        return drawable;
    }

    private LinearLayout.LayoutParams matchWrap(int bottomMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = bottomMargin;
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(int resource) {
        Toast.makeText(this, resource, Toast.LENGTH_SHORT).show();
    }

    private static String shortStatus(String line) {
        String clean = line.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= 100 ? clean : clean.substring(0, 97) + "...";
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return TextUtils.isEmpty(message) ? error.getClass().getSimpleName() : message;
    }

    @Override
    protected void onDestroy() {
        activityDestroyed = true;
        if (incompleteFilesDialog != null) incompleteFilesDialog.dismiss();
        if (downloadLogsDialog != null) downloadLogsDialog.dismiss();
        if (queueDialog != null) queueDialog.dismiss();
        if (serviceReceiverRegistered) {
            unregisterReceiver(downloadServiceReceiver);
            serviceReceiverRegistered = false;
        }
        if (connectivityManager != null && networkCallback != null) {
            connectivityManager.unregisterNetworkCallback(networkCallback);
            networkCallback = null;
        }
        if (isFinishing() && (downloading || bulkMode)) {
            cancelDownload();
        }
        if (!downloading && !bulkMode) {
            executor.shutdownNow();
        }
        super.onDestroy();
    }
}
