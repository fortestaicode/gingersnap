package io.frankheat.gingersnap;

import android.Manifest;
import android.content.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.*;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigationrail.NavigationRailView;
import com.google.android.material.snackbar.Snackbar;
import java.io.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ToolLayout.Tool;
import static io.frankheat.gingersnap.ProxyEngine.*;

/** Native Material 3 UI; the WebView stays attached while switching tools. */
public final class MainActivity extends AppCompatActivity {
    private Session session;
    private AppSettings preferences;
    private ScreenWidgets widgets;
    private HistoryScreen historyScreen;
    private SettingsView settingsView;
    private ProjectsView projectsView;
    private ProjectHomeController projectHome;
    private SitemapView sitemapView;
    private NotesView notesView;
    private RulesView rulesView;
    private String restoreConsoleTab = "";
    private ProjectWorkspaceController workspaceUi;
    private boolean activityResumed;
    private ProxyForegroundController proxyForeground;
    private int currentDestination = R.id.nav_browser, previousDestination = R.id.nav_browser;
    private LinearLayout root, browser, tools, historyPage, interceptPage, repeaterPage;
    private FrameLayout toolBody;
    private BrowserScreen browserScreen;
    private BottomNavigationView navigation;
    private NavigationSurface navigationSurface;
    private StorageNotice storageNotice;
    private NavigationRailView navigationRail;
    private FrameLayout screens;
    private boolean syncingNavigation;
    private ToolSelector toolSelector;
    private QuickToolsController quickTools;
    private IntruderView intruderView;
    private ActivityResultLauncher<String[]> intruderImport;
    BrowserTabs browserTabs;

    private record RetainedBrowser(long version, BrowserTabs.Recreation state) {}

    private RetainedBrowser retainedBrowser;
    private BrowserHub browserHub;
    BrowserFindBar browserFind;
    private RepeaterScreen repeaterScreen;
    private InterceptScreen interceptScreen;
    private ExchangeDetailsController exchangeDetails;
    private ScopeEditor scopeEditor;
    private MatchReplaceEditor matchReplaceEditor;
    private BrowserProxyRoute browserRoute;
    private boolean browserVisible = true;
    private String lastError = "";
    private final Runnable observer = this::refresh;
    private ActivityResultLauncher<Intent> exportDownload;
    private String pendingDownloadExport = "";
    private CertificateSetupController certificates;
    private ActivityResultLauncher<String> notifications;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(FontSizing.uiContext(base));
    }

    @Override
    protected void onApplyThemeResource(
            android.content.res.Resources.Theme theme, int resource, boolean first) {
        super.onApplyThemeResource(theme, resource, first);
        theme.applyStyle(new AppSettings(this).uiFont().overlay, true);
    }

    private AppLock appLock;
    private ActivityResultLauncher<Intent> unlockApp;
    private final Runnable lockObserver =
            () -> {
                if (appLock != null) {
                    ensureAppLock();
                    if (settingsView != null && activityResumed) settingsView.refreshAppLock();
                }
            };

    private boolean ensureAppLock() {
        if (isFinishing() || isDestroyed()) return false;
        if (appLock == null) return true;
        if (appLock.locked()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            getWindow().getDecorView().setVisibility(View.INVISIBLE);
            if (activityResumed && getSystemService(PowerManager.class).isInteractive())
                requestAuthentication(UnlockActivity.UNLOCK);
            return false;
        }
        if (activityResumed) {
            getWindow().getDecorView().setVisibility(View.VISIBLE);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        return true;
    }

    private void requestAuthentication(String operation) {
        if (isFinishing() || isDestroyed()) return;
        if (!appLock.reserveAuthentication()) return;
        try {
            unlockApp.launch(UnlockActivity.intent(this, operation));
        } catch (RuntimeException error) {
            appLock.authenticationLaunchFailed();
            throw error;
        }
    }

    private void changeAppLock(boolean enabled) {
        requestAuthentication(enabled ? UnlockActivity.ENABLE : UnlockActivity.DISABLE);
    }

    @Override
    public void onCreate(Bundle state) {
        setTheme(R.style.Theme_Gingersnap);
        preferences = new AppSettings(this);
        widgets = new ScreenWidgets(this);
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags("en"));
        super.onCreate(state);
        if (android.webkit.WebView.getCurrentWebViewPackage() == null) {
            showMissingWebView();
            return;
        }
        if (getLastCustomNonConfigurationInstance() instanceof RetainedBrowser retained)
            retainedBrowser = retained;
        appLock = AppLock.get(this);
        unlockApp =
                registerForActivityResult(
                        new ActivityResultContracts.StartActivityForResult(),
                        result -> {
                            if (settingsView != null) settingsView.refreshAppLock();
                            if (ensureAppLock()) {
                                if (activityResumed && root != null) refresh();
                                openDownloadsIntent(getIntent());
                            }
                        });
        appLock.observe(lockObserver);
        ensureAppLock();
        session = Session.get(this);
        workspaceUi =
                new ProjectWorkspaceController(
                        session,
                        () -> repeaterScreen.capture(),
                        () ->
                                repeaterScreen.snapshot(
                                        browserScreen.addressBar.text(), browserTabs.snapshot()));
        browserRoute = new BrowserProxyRoute(this, session, this::refresh, this::message);
        if (state != null
                && !session.projectId().isEmpty()
                && session.projectId().equals(state.getString("console_project")))
            restoreConsoleTab = state.getString("console_tab", "");
        intruderImport =
                registerForActivityResult(
                        new ActivityResultContracts.OpenDocument(),
                        uri -> {
                            if (intruderView != null) intruderView.imported(uri);
                        });
        notifications =
                registerForActivityResult(
                        new ActivityResultContracts.RequestPermission(), granted -> {});
        proxyForeground =
                new ProxyForegroundController(
                        this,
                        session,
                        () -> notifications.launch(Manifest.permission.POST_NOTIFICATIONS),
                        this::message);
        if (state != null) pendingDownloadExport = state.getString("download_export", "");
        exportDownload =
                registerForActivityResult(
                        new ActivityResultContracts.StartActivityForResult(),
                        result -> {
                            String id = pendingDownloadExport;
                            pendingDownloadExport = "";
                            if (result.getResultCode() != RESULT_OK
                                    || result.getData() == null
                                    || result.getData().getData() == null
                                    || id.isEmpty()) return;
                            android.net.Uri destination = result.getData().getData();
                            session.io.execute(
                                    () -> {
                                        try (OutputStream output =
                                                getContentResolver()
                                                        .openOutputStream(destination, "wt")) {
                                            if (output == null)
                                                throw new IOException(
                                                        "Cannot open the selected destination");
                                            DownloadController.get(this).copy(id, output);
                                            runOnUiThread(
                                                    () -> {
                                                        if (browserHub != null)
                                                            browserHub.downloadMessage(
                                                                    "Download copy saved");
                                                        else message("Download copy saved");
                                                    });
                                        } catch (Exception e) {
                                            runOnUiThread(
                                                    () -> {
                                                        if (browserHub != null)
                                                            browserHub.downloadMessage(
                                                                    "Save failed: "
                                                                            + e.getMessage());
                                                        else
                                                            message(
                                                                    "Save failed: "
                                                                            + e.getMessage());
                                                    });
                                        }
                                    });
                        });
        exchangeDetails =
                new ExchangeDetailsController(
                        this, session, workspaceUi::owner, this::sendHandlers, this::message);
        buildUi();
        historyScreen.restoreState(state);
        long restoredProjectVersion = session.projectVersion();
        intruderView.restoreUi(state);
        sitemapView.restoreUi(state);
        if (state != null
                && state.getBoolean("intercept_filters_open")
                && session.projectId().equals(state.getString("intercept_filters_owner")))
            root.post(
                    () -> {
                        if (!isDestroyed() && restoredProjectVersion == session.projectVersion())
                            interceptScreen.showSettings(state);
                    });
        if (state != null
                && state.getBoolean("mr_open")
                && session.projectId().equals(state.getString("mr_owner")))
            root.post(
                    () -> {
                        if (!isDestroyed() && restoredProjectVersion == session.projectVersion()) {
                            matchReplaceEditor = new MatchReplaceEditor(this, session, state);
                            matchReplaceEditor.show();
                        }
                    });
        if (state != null
                && state.getBoolean("scope_open")
                && session.projectId().equals(state.getString("scope_owner")))
            root.post(
                    () -> {
                        if (!isDestroyed() && restoredProjectVersion == session.projectVersion()) {
                            scopeEditor = new ScopeEditor(this, session, state);
                            scopeEditor.show();
                        }
                    });
        if (state != null) {
            browserScreen.addressBar.text(state.getString("address", Workspace.DEFAULT_ADDRESS));
            navigation.setSelectedItemId(
                    state.getInt(
                            "destination",
                            state.getBoolean("browser", true) ? R.id.nav_browser : R.id.nav_tools));
            previousDestination = state.getInt("previous_destination", R.id.nav_browser);
            if (state.getBoolean("settings_project_info", false)
                    && !session.projectId().isEmpty()) {
                settingsView.showProjectInfo();
            } else if (state.getBoolean("settings_tool_tabs", false)) {
                settingsView.showToolTabs();
            } else if (state.getBoolean("settings_appearance", false)) {
                settingsView.showAppearance();
            } else settingsView.restoreCategory(state.getString("settings_category", "HOME"));
            settingsView.restoreBehaviorUi(state);
            settingsView.restoreScroll(state.getInt("settings_scroll", 0));
            Tool restored = Tool.HISTORY;
            try {
                restored =
                        Tool.valueOf(
                                state.getString(
                                        "tool_id",
                                        Tool.values()[
                                                Math.max(
                                                        0,
                                                        Math.min(
                                                                Tool.values().length - 1,
                                                                state.getInt("tool", 0)))]
                                                .name()));
            } catch (IllegalArgumentException ignored) {
            }
            toolSelector.rebuild(restored, true);
        }
        browserScreen.addressBar.observeDrafts();
        configureProxy();
        getOnBackPressedDispatcher()
                .addCallback(
                        this,
                        new OnBackPressedCallback(true) {
                            @Override
                            public void handleOnBackPressed() {
                                if (quickTools != null && quickTools.dismissGesture()) {
                                } else if (session.projectId().isEmpty()) {
                                    setEnabled(false);
                                    getOnBackPressedDispatcher().onBackPressed();
                                    setEnabled(true);
                                } else if (browserVisible && browserFind.active()) {
                                    browserFind.close();
                                } else if (browserVisible && browserScreen.addressBar.searching()) {
                                    browserScreen.addressBar.cancel();
                                } else if (currentDestination == R.id.nav_tools
                                        && selectedTool() == Tool.HISTORY
                                        && historyScreen.hasSelection()) {
                                    historyScreen.clearSelection();
                                } else if (currentDestination == R.id.nav_tools
                                        && selectedTool() == Tool.INTERCEPT
                                        && interceptScreen.editing())
                                    interceptScreen.finishEditing();
                                else if (currentDestination == R.id.nav_tools
                                        && selectedTool() == Tool.REPEATER
                                        && repeaterScreen.editing()) repeaterScreen.finishEditing();
                                else if (currentDestination == R.id.nav_tools
                                        && selectedTool() == Tool.INTRUDER
                                        && intruderView.editing()) intruderView.finishEditing();
                                else if (currentDestination == R.id.nav_tools
                                        && selectedTool() == Tool.SITEMAP
                                        && sitemapView.back()) {
                                } else if (currentDestination == R.id.nav_tools
                                        && selectedTool() == Tool.NOTES
                                        && notesView.back()) {
                                } else if (currentDestination == R.id.nav_settings) {
                                    if (!settingsView.goBack())
                                        navigation.setSelectedItemId(previousDestination);
                                } else if (browserVisible && browserCanGoBack()) {
                                    if (canBrowse()) browserTabs.back();
                                } else if (!browserVisible)
                                    navigation.setSelectedItemId(R.id.nav_browser);
                                else {
                                    setEnabled(false);
                                    getOnBackPressedDispatcher().onBackPressed();
                                    setEnabled(true);
                                }
                            }
                        });
        interceptScreen.restoreState(state);
        session.observe(observer);
        refresh();
        openDownloadsIntent(getIntent());
    }

    private void showMissingWebView() {
        var content = widgets.column(24);
        content.addView(widgets.text(getString(R.string.webview_required), 24, true));
        widgets.gap(content, 12);
        content.addView(widgets.text(getString(R.string.webview_missing_help), 16, false));
        widgets.gap(content, 20);
        content.addView(widgets.button(getString(R.string.webview_retry), false, this::recreate));
        content.addView(widgets.button(getString(R.string.ui_close), true, this::finish));
        var scroll = widgets.scroll(content);
        WindowInsetsLayout.install(getWindow(), scroll);
        setContentView(scroll);
    }

    private void openDownloadsIntent(Intent intent) {
        if (intent != null
                && intent.getBooleanExtra("open_downloads", false)
                && appLock != null
                && !appLock.locked()) {
            root.post(
                    () -> {
                        if (!isDestroyed() && !appLock.locked()) {
                            intent.removeExtra("open_downloads");
                            browserHub.show(BrowserHub.Screen.DOWNLOADS);
                        }
                    });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openDownloadsIntent(intent);
    }

    private void buildUi() {
        root = widgets.column(0);
        root.setFocusableInTouchMode(true);
        navigationSurface =
                new NavigationSurface(
                        root,
                        color(com.google.android.material.R.attr.colorSurface),
                        color(com.google.android.material.R.attr.colorSurfaceContainer));
        root.setBackground(navigationSurface);
        storageNotice =
                new StorageNotice(
                        this,
                        () -> {
                            session.checkStorage();
                            if (session.storagePaused())
                                message(getString(R.string.storage_still_low));
                        });
        root.addView(storageNotice, new LinearLayout.LayoutParams(-1, -2));
        WindowInsetsLayout.install(getWindow(), root);
        root.getViewTreeObserver()
                .addOnGlobalLayoutListener(
                        () -> {
                            if (quickTools != null) {
                                quickTools.bind(navigation, R.id.nav_tools);
                                quickTools.bind(navigationRail, R.id.rail_tools);
                            }
                            if (repeaterScreen != null
                                    && crampedRepeaterKeyboard != crampedRepeaterKeyboard())
                                applySearchMode();
                            if (scrollChrome != null) scrollChrome.sync();
                            if (navigationSurface != null)
                                navigationSurface.sync(
                                        navigation != null
                                                        && navigation.isShown()
                                                        && bottomChrome != null
                                                ? 1 - bottomChrome.hidden()
                                                : 0);
                        });
        setContentView(root);
        getWindow().setStatusBarColor(color(com.google.android.material.R.attr.colorSurface));
        getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if (android.os.Build.VERSION.SDK_INT >= 29)
            getWindow().setNavigationBarContrastEnforced(false);
        boolean light =
                (getResources().getConfiguration().uiMode
                                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        != android.content.res.Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsControllerCompat systemBars =
                WindowCompat.getInsetsController(getWindow(), root);
        systemBars.setAppearanceLightStatusBars(light);
        systemBars.setAppearanceLightNavigationBars(light);
        LinearLayout mainRow = widgets.row();
        mainRow.setGravity(Gravity.TOP);
        root.addView(mainRow, new LinearLayout.LayoutParams(-1, 0, 1));
        screens = new FrameLayout(this);
        mainRow.addView(screens, new LinearLayout.LayoutParams(0, -1, 1));
        screens.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (r - l != or - ol) screens.post(this::sizeAdaptiveContent);
                });
        browser = buildBrowser();
        tools = buildTools();
        settingsView =
                new SettingsView(
                        this,
                        preferences,
                        new SettingsView.Actions() {
                            @Override
                            public void appLockChanged(boolean enabled) {
                                changeAppLock(enabled);
                            }

                            @Override
                            public void themeModeChanged(int mode) {
                                preferences.setThemeMode(mode);
                                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(mode);
                            }

                            @Override
                            public void messageThemeChanged(AppSettings.MessageTheme theme) {
                                preferences.setMessageTheme(theme);
                                recreate();
                            }

                            @Override
                            public void uiFontChanged(AppSettings.UiFont font) {
                                preferences.setUiFont(font);
                                recreate();
                            }

                            @Override
                            public void editorFontChanged(AppSettings.EditorFont font) {
                                preferences.setEditorFont(font);
                                recreate();
                            }

                            @Override
                            public void editorBehaviorChanged() {
                                recreate();
                            }

                            @Override
                            public void editorWeightChanged(AppSettings.EditorWeight weight) {
                                preferences.setEditorWeight(weight);
                                recreate();
                            }

                            @Override
                            public void fontSizesChanged(int uiPercent, int editorSize) {
                                preferences.setFontSizes(uiPercent, editorSize);
                                recreate();
                            }

                            @Override
                            public java.util.concurrent.CompletableFuture<Void> proxyPortChanged(
                                    int port) {
                                return session.changeProxyPort(port)
                                        .whenComplete(
                                                (unused, error) ->
                                                        runOnUiThread(
                                                                () -> {
                                                                    if (isDestroyed()) return;
                                                                    if (error == null) {
                                                                        configureProxy();
                                                                        proxyForeground
                                                                                .refreshNotification(
                                                                                        activityResumed
                                                                                                && !appLock
                                                                                                        .locked());
                                                                    }
                                                                    refresh();
                                                                }));
                            }

                            @Override
                            public java.util.concurrent.CompletableFuture<Void> proxyEnabledChanged(
                                    boolean enabled) {
                                browserTabs.stopAll();
                                proxyForeground.resetAttempt();
                                var change = session.changeProxyEnabled(enabled);
                                if (enabled) proxyForeground.startService();
                                else proxyForeground.stopService();
                                configureProxy();
                                return change.whenComplete(
                                        (unused, error) ->
                                                runOnUiThread(
                                                        () -> {
                                                            if (isDestroyed()) return;
                                                            if (error != null)
                                                                message(
                                                                        ProjectHomeController
                                                                                .errorMessage(
                                                                                        error));
                                                            refresh();
                                                        }));
                            }

                            @Override
                            public String activeProxyListenAddress() {
                                return session.engine != null && session.engine.running()
                                        ? session.engine.listenAddress()
                                        : null;
                            }

                            @Override
                            public java.util.concurrent.CompletableFuture<Void>
                                    proxyListenAddressChanged(String address) {
                                return session.changeProxyListenAddress(address)
                                        .whenComplete(
                                                (unused, error) ->
                                                        runOnUiThread(
                                                                () -> {
                                                                    if (isDestroyed()) return;
                                                                    if (error == null)
                                                                        proxyForeground
                                                                                .refreshNotification(
                                                                                        activityResumed
                                                                                                && !appLock
                                                                                                        .locked());
                                                                    refresh();
                                                                }));
                            }

                            @Override
                            public void toolLayoutChanged(ToolLayout layout) {
                                Tool selected = selectedTool();
                                preferences.setToolLayout(layout);
                                toolSelector.rebuild(selected, false);
                            }

                            @Override
                            public java.util.concurrent.CompletableFuture<ProjectInfo>
                                    projectInfo() {
                                return session.projectInfo();
                            }

                            @Override
                            public void openHttpsSetup() {
                                certificates.showSetup();
                            }

                            @Override
                            public void closeProject() {
                                closeCurrentProject();
                            }
                        });
        settingsView.projectChanged(session.projectId());
        projectHome =
                new ProjectHomeController(
                        this,
                        session,
                        widgets,
                        new ProjectHomeController.Actions() {
                            public boolean confirmSwitch() {
                                return session.engine != null
                                        && (session.engine.running() || repeaterScreen.sending());
                            }

                            public void beforeSwitch() {
                                persistWorkspace();
                                interceptScreen.saveDrafts();
                                browserTabs.stopAll();
                            }

                            public void beforeDeleteActive() {
                                workspaceUi.cancelSave();
                                browserTabs.stopAll();
                            }

                            public void opened() {
                                refresh();
                                navigation.setSelectedItemId(R.id.nav_browser);
                            }

                            public void refresh() {
                                MainActivity.this.refresh();
                            }

                            public void error(String value) {
                                message(value);
                            }
                        });
        projectsView = new ProjectsView(this, projectHome);
        screens.addView(projectsView, new FrameLayout.LayoutParams(-1, -1));
        projectsView.setVisibility(View.GONE);
        screens.addView(browser, new FrameLayout.LayoutParams(-1, -1));
        screens.addView(tools, new FrameLayout.LayoutParams(-1, -1));
        screens.addView(settingsView, new FrameLayout.LayoutParams(-1, -1));
        tools.setVisibility(View.GONE);
        settingsView.setVisibility(View.GONE);
        navigation = new BottomNavigationView(this);
        navigation.setId(R.id.navigation);
        navigation.setItemGravity(
                com.google.android.material.navigation.NavigationBarView.ITEM_GRAVITY_CENTER);
        // The root already reserves system/gesture insets; Material must not reserve them twice.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
                navigation,
                (view, insets) -> {
                    view.setPadding(0, 0, 0, 0);
                    return androidx.core.view.WindowInsetsCompat.CONSUMED;
                });
        navigation
                .getMenu()
                .add(0, R.id.nav_browser, 0, getString(R.string.ui_browser))
                .setIcon(R.drawable.ic_browser);
        navigation
                .getMenu()
                .add(0, R.id.nav_tools, 1, getString(R.string.ui_tools))
                .setIcon(R.drawable.ic_tools);
        navigation
                .getMenu()
                .add(0, R.id.nav_settings, 3, getString(R.string.settings_title))
                .setIcon(R.drawable.ic_settings);
        navigation.setItemActiveIndicatorColor(
                android.content.res.ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorPrimaryContainer)));
        navigation.setBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainer));
        var navigationColors =
                new android.content.res.ColorStateList(
                        new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
                        new int[] {
                            color(com.google.android.material.R.attr.colorOnPrimaryContainer),
                            color(com.google.android.material.R.attr.colorOnSurfaceVariant)
                        });
        navigation.setItemIconTintList(navigationColors);
        navigation.setItemTextColor(navigationColors);
        navigation.setLabelVisibilityMode(
                com.google.android.material.navigation.NavigationBarView.LABEL_VISIBILITY_LABELED);
        navigation.setOnItemSelectedListener(
                item -> {
                    if (item.getItemId() == R.id.nav_settings
                            && currentDestination != R.id.nav_settings) {
                        previousDestination = currentDestination;
                        settingsView.showHome();
                    }
                    boolean destinationChanged = currentDestination != item.getItemId();
                    if (destinationChanged && scrollChrome != null) scrollChrome.reset();
                    currentDestination = item.getItemId();
                    browserVisible = currentDestination == R.id.nav_browser;
                    if (!browserVisible) {
                        browserFind.close();
                        browserScreen.addressBar.cancel();
                    }
                    browser.setVisibility(browserVisible ? View.VISIBLE : View.GONE);
                    tools.setVisibility(
                            currentDestination == R.id.nav_tools ? View.VISIBLE : View.GONE);
                    settingsView.setVisibility(
                            currentDestination == R.id.nav_settings ? View.VISIBLE : View.GONE);
                    updateProjectVisibility();
                    if (destinationChanged)
                        ExpressiveUi.enter(
                                browserVisible
                                        ? browser
                                        : currentDestination == R.id.nav_tools
                                                ? tools
                                                : settingsView,
                                true);
                    renderHistory();
                    if (sitemapView != null) sitemapView.refresh();
                    hideKeyboard();
                    return true;
                });
        navigation.setOnItemReselectedListener(
                item -> {
                    if (item.getItemId() == R.id.nav_settings) settingsView.showHome();
                    else if (item.getItemId() == R.id.nav_tools && selectedTool() == Tool.HISTORY)
                        scrollSelectedToolToTop();
                });
        bottomChrome =
                new ScrollChromeBar(this, navigation, false, new FrameLayout.LayoutParams(-1, -2));
        bottomChrome.setId(R.id.navigation_scroll_chrome);
        root.addView(bottomChrome, new LinearLayout.LayoutParams(-1, -2));
        navigationRail = new NavigationRailView(this);
        navigationRail.setId(R.id.navigation_rail);
        navigationRail.setBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainer));
        navigationRail
                .getMenu()
                .add(0, R.id.rail_browser, 0, R.string.ui_browser)
                .setIcon(R.drawable.ic_browser);
        navigationRail
                .getMenu()
                .add(0, R.id.rail_tools, 1, R.string.ui_tools)
                .setIcon(R.drawable.ic_tools);
        navigationRail
                .getMenu()
                .add(0, R.id.rail_settings, 2, R.string.settings_title)
                .setIcon(R.drawable.ic_settings);
        navigationRail.setItemIconTintList(navigationColors);
        navigationRail.setItemTextColor(navigationColors);
        navigationRail.setItemActiveIndicatorColor(
                ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorPrimaryContainer)));
        navigationRail.setLabelVisibilityMode(
                com.google.android.material.navigation.NavigationBarView.LABEL_VISIBILITY_LABELED);
        navigationRail.setOnItemSelectedListener(
                item -> {
                    if (!syncingNavigation)
                        navigation.setSelectedItemId(
                                item.getItemId() == R.id.rail_browser
                                        ? R.id.nav_browser
                                        : item.getItemId() == R.id.rail_tools
                                                ? R.id.nav_tools
                                                : R.id.nav_settings);
                    return true;
                });
        navigationRail.setOnItemReselectedListener(
                item -> {
                    if (syncingNavigation) return;
                    if (item.getItemId() == R.id.rail_settings) settingsView.showHome();
                    else if (item.getItemId() == R.id.rail_tools && selectedTool() == Tool.HISTORY)
                        scrollSelectedToolToTop();
                });
        mainRow.addView(navigationRail, 0, new LinearLayout.LayoutParams(dp(96), -1));
        quickTools =
                new QuickToolsController(
                        this, session, preferences, this::selectedTool, this::showTool);
        quickTools.install(navigation, R.id.nav_tools);
        quickTools.install(navigationRail, R.id.rail_tools);
        scrollChrome =
                new ScrollChrome(root, toolSelector.bar, bottomChrome, this::scrollingToolsScope);
        applySearchMode();
    }

    private LinearLayout buildBrowser() {
        browserScreen =
                new BrowserScreen(
                        this,
                        widgets,
                        session,
                        workspaceUi,
                        browserRoute,
                        new BrowserScreen.Host() {
                            public boolean visible() {
                                return currentDestination == R.id.nav_browser;
                            }

                            public void releaseFocus() {
                                hideKeyboard();
                                root.requestFocus();
                            }

                            public void layoutChanged() {
                                applySearchMode();
                            }

                            public void saveDraft() {
                                scheduleWorkspaceSave();
                            }

                            public void toggleInterception() {
                                interceptScreen.toggleInterception();
                                renderBrowserIntercept();
                            }

                            public void openIntercept() {
                                showTool(Tool.INTERCEPT);
                            }

                            public void tlsError() {
                                certificates.showTlsError();
                            }

                            public void message(String text) {
                                MainActivity.this.message(text);
                            }

                            public void saveDownload(DownloadStore.Item item) {
                                pendingDownloadExport = item.id();
                                try {
                                    exportDownload.launch(
                                            new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                                    .addCategory(Intent.CATEGORY_OPENABLE)
                                                    .setType(item.mime())
                                                    .putExtra(Intent.EXTRA_TITLE, item.name()));
                                } catch (Exception e) {
                                    pendingDownloadExport = "";
                                    message("Cannot select a destination: " + e.getMessage());
                                }
                            }
                        });
        browserTabs = browserScreen.tabs;
        browserFind = browserScreen.find;
        browserHub = browserScreen.hub;
        certificates =
                new CertificateSetupController(
                        this,
                        session,
                        browserTabs,
                        widgets,
                        () -> activityResumed && !appLock.locked(),
                        this::message);
        browserTabs.restore(BrowserState.blank());
        return browserScreen.root;
    }

    private LinearLayout buildTools() {
        LinearLayout screen = widgets.column(0);
        toolSelector =
                new ToolSelector(
                        this,
                        widgets,
                        preferences,
                        this::displayTool,
                        this::scrollSelectedToolToTop);
        screen.addView(toolSelector.bar, new LinearLayout.LayoutParams(-1, -2));
        toolBody = new FrameLayout(this);
        screen.addView(toolBody, new LinearLayout.LayoutParams(-1, 0, 1));
        historyPage = buildHistory();
        interceptPage = buildIntercept();
        repeaterPage = buildRepeater();
        intruderView =
                new IntruderView(
                        this,
                        session,
                        new IntruderView.Actions() {
                            public void error(String text) {
                                message(text);
                            }

                            public void importWordlist() {
                                intruderImport.launch(
                                        new String[] {"text/*", "application/octet-stream"});
                            }

                            public void exchange(Exchange exchange) {
                                showExchange(exchange);
                            }

                            public void editingChanged() {
                                applySearchMode();
                            }
                        });
        sitemapView =
                new SitemapView(
                        this,
                        session,
                        new SitemapView.Actions() {
                            public void error(String text) {
                                runOnUiThread(
                                        () -> {
                                            if (!isDestroyed()) message(text);
                                        });
                            }

                            public void exchange(Exchange exchange) {
                                showExchange(exchange);
                            }
                        });
        notesView = new NotesView(this, session, this::message);
        notesView.setVisibility(View.GONE);
        rulesView = new RulesView(this, this::showScope, this::showMatchReplace);
        toolBody.addView(rulesView);
        rulesView.setVisibility(View.GONE);
        toolBody.addView(sitemapView);
        sitemapView.setVisibility(View.GONE);
        toolBody.addView(historyPage);
        toolBody.addView(interceptPage);
        toolBody.addView(repeaterPage);
        toolBody.addView(intruderView);
        toolBody.addView(notesView);
        interceptPage.setVisibility(View.GONE);
        repeaterPage.setVisibility(View.GONE);
        intruderView.setVisibility(View.GONE);
        toolSelector.rebuild(Tool.HISTORY, false);
        return screen;
    }

    private Tool selectedTool() {
        return toolSelector == null ? Tool.HISTORY : toolSelector.selected();
    }

    private void scrollSelectedToolToTop() {
        if (scrollChrome != null) scrollChrome.reset();
        switch (selectedTool()) {
            case HISTORY -> historyScreen.scrollToTop();
            case INTERCEPT -> interceptScreen.scrollToTop();
            case REPEATER -> repeaterScreen.scrollToTop();
            case INTRUDER -> intruderView.scrollToTop();
            case SITEMAP -> sitemapView.scrollToTop();
            case RULES -> rulesView.smoothScrollTo(0, 0);
            case NOTES -> notesView.scrollToTop();
        }
    }

    private void displayTool(Tool tool, boolean animate) {
        if (notesView != null && tool != Tool.NOTES) notesView.flush();
        if (tool != Tool.HISTORY) historyScreen.clearSelection();
        if (scrollChrome != null) scrollChrome.reset();
        historyPage.setVisibility(tool == Tool.HISTORY ? View.VISIBLE : View.GONE);
        interceptPage.setVisibility(tool == Tool.INTERCEPT ? View.VISIBLE : View.GONE);
        repeaterPage.setVisibility(tool == Tool.REPEATER ? View.VISIBLE : View.GONE);
        intruderView.setVisibility(tool == Tool.INTRUDER ? View.VISIBLE : View.GONE);
        if (tool == Tool.INTRUDER) intruderView.refresh();
        notesView.setVisibility(tool == Tool.NOTES ? View.VISIBLE : View.GONE);
        notesView.refresh();
        rulesView.setVisibility(tool == Tool.RULES ? View.VISIBLE : View.GONE);
        sitemapView.setVisibility(tool == Tool.SITEMAP ? View.VISIBLE : View.GONE);
        sitemapView.refresh();
        if (animate)
            ExpressiveUi.enter(
                    tool == Tool.HISTORY
                            ? historyPage
                            : tool == Tool.INTERCEPT
                                    ? interceptPage
                                    : tool == Tool.REPEATER
                                            ? repeaterPage
                                            : tool == Tool.SITEMAP
                                                    ? sitemapView
                                                    : tool == Tool.RULES
                                                            ? rulesView
                                                            : tool == Tool.NOTES
                                                                    ? notesView
                                                                    : intruderView,
                    true);
        if (currentDestination == R.id.nav_tools) hideKeyboard();
        applySearchMode();
        renderHistory();
    }

    private void renderHistory() {
        if (historyScreen != null) historyScreen.render();
    }

    private LinearLayout buildHistory() {
        historyScreen =
                new HistoryScreen(
                        this,
                        session,
                        preferences,
                        new HistoryScreen.Actions() {
                            public boolean active() {
                                return currentDestination == R.id.nav_tools
                                        && selectedTool() == Tool.HISTORY;
                            }

                            public void dismissInput() {
                                hideKeyboard();
                                root.requestFocus();
                            }

                            public void resetChrome() {
                                if (scrollChrome != null) scrollChrome.reset();
                            }

                            public int contentHeight() {
                                return root.getHeight();
                            }

                            public void scope() {
                                showScope();
                            }

                            public void browser() {
                                navigation.setSelectedItemId(R.id.nav_browser);
                            }

                            public void proxySettings() {
                                navigation.setSelectedItemId(R.id.nav_settings);
                                settingsView.showProxySettings();
                            }

                            public void error(String value) {
                                message(value);
                            }

                            public void open(Exchange exchange) {
                                openHistoryExchange(exchange);
                            }

                            public void send(Exchange exchange) {
                                sendHistoryToRepeater(exchange);
                            }
                        });
        return historyScreen.view;
    }

    private LinearLayout buildIntercept() {
        interceptScreen =
                new InterceptScreen(
                        this,
                        session,
                        preferences,
                        new InterceptScreen.Actions() {
                            public void error(String value) {
                                message(value);
                            }

                            public void editingChanged() {
                                applySearchMode();
                            }

                            public void stateChanged() {
                                renderBrowserIntercept();
                            }

                            public void resetChrome() {
                                if (scrollChrome != null) scrollChrome.reset();
                            }

                            public void scope() {
                                showScope();
                            }

                            public Map<RequestSendMenu.Target, java.util.function.Consumer<Request>>
                                    destinations() {
                                return sendHandlers();
                            }
                        });
        return interceptScreen.view;
    }

    private void showMatchReplace() {
        if (matchReplaceEditor == null || !matchReplaceEditor.showing()) {
            matchReplaceEditor = new MatchReplaceEditor(this, session, null);
            matchReplaceEditor.show();
        }
    }

    private void showScope() {
        if (scopeEditor == null || !scopeEditor.showing()) {
            scopeEditor = new ScopeEditor(this, session, null);
            scopeEditor.show();
        }
    }

    private LinearLayout buildRepeater() {
        repeaterScreen =
                new RepeaterScreen(
                        this,
                        session,
                        preferences,
                        new RepeaterScreen.Actions() {
                            public void error(String value) {
                                message(value);
                            }

                            public void editingChanged() {
                                applySearchMode();
                            }

                            public void hideKeyboard() {
                                MainActivity.this.hideKeyboard();
                            }

                            public void resetChrome() {
                                if (scrollChrome != null) scrollChrome.reset();
                            }

                            public void persistWorkspace() {
                                MainActivity.this.persistWorkspace();
                            }

                            public void scheduleWorkspaceSave() {
                                MainActivity.this.scheduleWorkspaceSave();
                            }

                            public void refresh() {
                                MainActivity.this.refresh();
                            }

                            public void openIntruder(Request request) {
                                MainActivity.this.openIntruder(request);
                            }

                            public void notice(String value, Runnable undo) {
                                var notice = Snackbar.make(root, value, Snackbar.LENGTH_LONG);
                                if (navigation.isShown()) notice.setAnchorView(navigation);
                                notice.setAction(R.string.shortcut_undo, v -> undo.run()).show();
                            }
                        });
        return repeaterScreen.view;
    }

    RepeaterTabs repeaterModel() {
        return repeaterScreen.model();
    }

    private void configureProxy() {
        browserRoute.configure();
    }

    private boolean canBrowse() {
        return browserRoute.canBrowse();
    }

    BrowserProxyRouteState.Status browserRouteStatus() {
        return browserRoute.status();
    }

    private void refresh() {
        if (isDestroyed()) return;
        if (quickTools != null) quickTools.projectChanged();
        if (session.changingProject) {
            projectsView.render(session.projects(), workspaceUi.owner(), true);
            return;
        }
        if (storageNotice != null)
            storageNotice.setVisibility(session.storagePaused() ? View.VISIBLE : View.GONE);
        browserRoute.configureIfChanged();
        settingsView.refreshProxyPort();
        settingsView.projectChanged(session.projectId());
        ProxyEngine engine = session.engine;
        HistoryStore.Project project = session.project();
        if (project != null
                && (!workspaceUi.current() || repeaterScreen.model() != session.repeaterTabs()))
            restoreWorkspace();
        if (project == null && session.projectId().isEmpty() && !workspaceUi.owner().isEmpty()) {
            if (browserHub != null) browserHub.dismiss();
            if (browserScreen != null) browserScreen.overview.dismiss();
            browserFind.close();
            browserScreen.addressBar.cancel();
            restoreWorkspace();
        }
        intruderView.refresh();
        sitemapView.refresh();
        notesView.refresh();
        updateProjectVisibility();
        if (project == null) {
            proxyForeground.resetAttempt();
            projectsView.render(session.projects(), session.projectId(), session.changingProject);
            return;
        }
        proxyForeground.ensureStarted(activityResumed && !appLock.locked());
        browserTabs.ensureActiveLoaded();
        browserScreen.renderBrowser();
        if (!restoreConsoleTab.isEmpty()) {
            String tab = restoreConsoleTab;
            restoreConsoleTab = "";
            if (browserTabs.active() != null && tab.equals(browserTabs.active().id))
                browserHub.show(BrowserHub.Screen.CONSOLE);
        }
        renderHistory();
        List<Pending> pending = engine == null ? List.of() : engine.pending();
        int count = pending.size();
        if (count > 0) {
            navigation.getOrCreateBadge(R.id.nav_tools).setNumber(count);
            navigationRail.getOrCreateBadge(R.id.rail_tools).setNumber(count);
        } else {
            navigation.removeBadge(R.id.nav_tools);
            navigationRail.removeBadge(R.id.rail_tools);
        }
        interceptScreen.refresh();
        browserScreen.renderInterception(engine != null && engine.intercepting(), count);
        repeaterScreen.refresh();
        if (!session.error.isEmpty() && !session.error.equals(lastError)) {
            lastError = session.error;
            message(lastError);
        }
    }

    private java.util.Map<RequestSendMenu.Target, java.util.function.Consumer<Request>>
            sendHandlers() {
        return Map.of(
                RequestSendMenu.Target.REPEATER,
                this::openRepeater,
                RequestSendMenu.Target.INTRUDER,
                this::openIntruder);
    }

    private void openIntruder(Request request) {
        try {
            CapturePolicy.requireComplete(request);
        } catch (IOException e) {
            message(e.getMessage());
            return;
        }
        String owner = session.projectId();
        session.intruder
                .create(owner, request)
                .whenComplete(
                        (tab, error) ->
                                runOnUiThread(
                                        () -> {
                                            if (isDestroyed() || !owner.equals(session.projectId()))
                                                return;
                                            if (error != null) {
                                                message(ProjectHomeController.errorMessage(error));
                                                return;
                                            }
                                            showTool(Tool.INTRUDER);
                                            intruderView.open(tab.id());
                                        }));
    }

    private void openRepeater(Request request) {
        try {
            CapturePolicy.requireComplete(request);
        } catch (IOException e) {
            message(e.getMessage());
            return;
        }
        repeaterScreen.add(request);
        showTool(Tool.REPEATER);
    }

    private void showTool(Tool tool) {
        navigation.setSelectedItemId(R.id.nav_tools);
        toolSelector.show(tool);
    }

    private void sendHistoryToRepeater(Exchange row) {
        repeaterScreen.importHistory(row);
    }

    private void openHistoryExchange(Exchange row) {
        exchangeDetails.open(row);
    }

    private void showExchange(Exchange item) {
        exchangeDetails.show(item);
    }

    ExchangeDetailsDialog exchangeDetails() {
        return exchangeDetails.current();
    }

    private void renderBrowserIntercept() {
        if (browserScreen == null) return;
        ProxyEngine engine = session.engine;
        browserScreen.renderInterception(
                engine != null && engine.intercepting(),
                engine == null ? 0 : engine.pending().size());
    }

    private ScrollChrome scrollChrome;
    private ScrollChromeBar bottomChrome;

    private View scrollingToolsScope() {
        if (currentDestination != R.id.nav_tools || session.projectId().isEmpty()) return null;
        return switch (selectedTool()) {
            case HISTORY -> historyScreen.scrollTarget();
            case INTERCEPT -> interceptScreen.scrollTarget();
            case REPEATER -> repeaterScreen.scrollTarget();
            case INTRUDER -> intruderView.findViewById(R.id.intruder_raw);
            default -> null;
        };
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (quickTools != null && quickTools.beforeTouch(event)) return true;
        if (scrollChrome != null) scrollChrome.beforeTouch(event);
        try {
            return super.dispatchTouchEvent(event);
        } finally {
            if (scrollChrome != null) scrollChrome.afterTouch(event);
            if (quickTools != null) quickTools.afterTouch(event);
        }
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        boolean handled = super.dispatchGenericMotionEvent(event);
        boolean chromeHandled = scrollChrome != null && scrollChrome.genericMotion(event);
        return handled || chromeHandled;
    }

    private boolean crampedRepeaterKeyboard;

    private boolean crampedRepeaterKeyboard() {
        if (currentDestination != R.id.nav_tools
                || repeaterScreen == null
                || selectedTool() != Tool.REPEATER && selectedTool() != Tool.INTERCEPT)
            return false;
        var insets = androidx.core.view.ViewCompat.getRootWindowInsets(root);
        return insets != null
                && insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
                && root.getHeight() - root.getPaddingTop() - root.getPaddingBottom() < dp(300);
    }

    private void applySearchMode() {
        if (navigation == null || browserScreen == null) return;
        boolean finding = browserFind != null && browserFind.active();
        boolean hideNavigation =
                browserScreen.addressBar.searching() || finding || session.projectId().isEmpty();
        crampedRepeaterKeyboard = crampedRepeaterKeyboard();
        if (repeaterScreen != null)
            repeaterScreen.compactKeyboard(
                    crampedRepeaterKeyboard && selectedTool() == Tool.REPEATER);
        if (interceptScreen != null)
            interceptScreen.compactKeyboard(
                    crampedRepeaterKeyboard && selectedTool() == Tool.INTERCEPT);
        if (toolSelector != null) toolSelector.updateGeometry(crampedRepeaterKeyboard);
        boolean expanded = AdaptiveLayout.useRail(this);
        navigation.setLabelMaxLines(1);
        if (navigationRail != null) navigationRail.setLabelMaxLines(1);
        navigation.setItemIconGravity(
                getResources().getConfiguration().fontScale > 1.15f
                        ? com.google.android.material.navigation.NavigationBarView
                                .ITEM_ICON_GRAVITY_TOP
                        : com.google.android.material.navigation.NavigationBarView
                                .ITEM_ICON_GRAVITY_START);
        int railWidth = dp(getResources().getConfiguration().fontScale > 1.15f ? 112 : 96);
        if (navigationRail != null
                && navigationRail.getLayoutParams() != null
                && navigationRail.getLayoutParams().width != railWidth) {
            var p = navigationRail.getLayoutParams();
            p.width = railWidth;
            navigationRail.setLayoutParams(p);
        }
        navigation.setVisibility(hideNavigation || expanded ? View.GONE : View.VISIBLE);
        if (navigationRail != null) {
            navigationRail.setVisibility(!hideNavigation && expanded ? View.VISIBLE : View.GONE);
            syncingNavigation = true;
            navigationRail.setSelectedItemId(
                    currentDestination == R.id.nav_browser
                            ? R.id.rail_browser
                            : currentDestination == R.id.nav_tools
                                    ? R.id.rail_tools
                                    : R.id.rail_settings);
            syncingNavigation = false;
        }
        browserScreen.updateVisibility();
    }

    private boolean browserCanGoBack() {
        BrowserTabs.Tab tab = browserTabs.active();
        return tab != null && tab.view != null && tab.view.canGoBack();
    }

    androidx.appcompat.app.AppCompatDialog tabOverviewDialog() {
        return browserScreen == null ? null : browserScreen.overview.dialog();
    }

    private void scheduleWorkspaceSave() {
        if (!repeaterScreen.loading()) workspaceUi.schedule();
    }

    private void persistWorkspace() {
        if (intruderView != null) intruderView.persist();
        workspaceUi.persist();
    }

    private void restoreWorkspace() {
        boolean switching = !workspaceUi.owner().isEmpty();
        workspaceUi.bind(
                draft -> {
                    browserScreen.overview.projectChanged();
                    historyScreen.projectChanged();
                    exchangeDetails.projectChanged();
                    browserScreen.reset();
                    if (switching) {
                        browserHub.dismiss();
                        browserFind.close();
                        if (scopeEditor != null) scopeEditor.dismiss();
                        if (matchReplaceEditor != null) matchReplaceEditor.dismiss();
                        browserTabs.stopAll();
                        historyScreen.clearSearch();
                    }
                    if (workspaceUi.owner().isEmpty()) browserTabs.destroy();
                    else
                        browserTabs.restore(
                                draft.browser(),
                                retainedBrowser != null
                                                && retainedBrowser.version()
                                                        == workspaceUi.version()
                                        ? retainedBrowser.state()
                                        : null);
                    retainedBrowser = null;
                    browserScreen.addressBar.text(draft.address());
                    repeaterScreen.projectChanged();
                    interceptScreen.projectChanged();
                });
    }

    private void updateProjectVisibility() {
        boolean home = session.projectId().isEmpty();
        projectsView.setVisibility(home ? View.VISIBLE : View.GONE);
        navigation.setVisibility(
                home || browserScreen.addressBar.searching() ? View.GONE : View.VISIBLE);
        browser.setVisibility(
                !home && currentDestination == R.id.nav_browser ? View.VISIBLE : View.GONE);
        tools.setVisibility(
                !home && currentDestination == R.id.nav_tools ? View.VISIBLE : View.GONE);
        settingsView.setVisibility(
                !home && currentDestination == R.id.nav_settings ? View.VISIBLE : View.GONE);
        applySearchMode();
    }

    private void closeCurrentProject() {
        if (session.changingProject || session.projectId().isEmpty()) return;
        if (browserScreen != null) browserScreen.reset();
        browserFind.close();
        browserScreen.addressBar.cancel();
        persistWorkspace();
        interceptScreen.saveDrafts();
        browserTabs.stopAll();
        proxyForeground.stopService();
        session.closeProject()
                .whenComplete(
                        (unused, error) ->
                                runOnUiThread(
                                        () -> {
                                            if (isDestroyed()) return;
                                            if (error != null) {
                                                message(ProjectHomeController.errorMessage(error));
                                                return;
                                            }
                                            proxyForeground.resetAttempt();
                                            navigation.setSelectedItemId(R.id.nav_browser);
                                            refresh();
                                        }));
    }

    private int color(int attr) {
        return widgets.color(attr);
    }

    private int dp(int size) {
        return widgets.dp(size);
    }

    private void message(String message) {
        if (root != null && !isDestroyed()) {
            Snackbar notice =
                    Snackbar.make(root, message == null ? "Error" : message, Snackbar.LENGTH_LONG);
            if (navigation.isShown()) notice.setAnchorView(navigation);
            notice.show();
        }
    }

    private void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(root.getWindowToken(), 0);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (root == null) return;
        proxyForeground.enteringForeground();
        ensureAppLock();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (root == null) return;
        activityResumed = true;
        proxyForeground.resetAttempt();
        if (!ensureAppLock()) return;
        if (settingsView != null) settingsView.refreshAppLock();
        if (browserTabs != null) browserTabs.resume();
        certificates.refresh();
        if (session != null && root != null) refresh();
        openDownloadsIntent(getIntent());
    }

    @Override
    public void onConfigurationChanged(@NonNull android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (quickTools != null) quickTools.dismiss();
        if (root == null) return;
        if (browserScreen != null) browserScreen.cancelGestures();
        applySearchMode();
        sizeAdaptiveContent();
        for (BrowserTabs.Tab tab : browserTabs.tabs()) if (tab.view != null) tab.view.invalidate();
        if (browserScreen != null) browserScreen.overview.configurationChanged();
        ViewCompat.requestApplyInsets(root);
        root.requestLayout();
        browserScreen.renderBrowser();
    }

    @Override
    protected void onPause() {
        if (root == null) {
            super.onPause();
            return;
        }
        if (appLock.enabled()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (quickTools != null) quickTools.dismiss();
        if (notesView != null) notesView.flush();
        activityResumed = false;
        if (browserScreen != null) browserScreen.cancelGestures();
        interceptScreen.captureDraft();
        persistWorkspace();
        if (browserTabs != null) browserTabs.pause();
        super.onPause();
    }

    private void sizeAdaptiveContent() {
        if (screens == null
                || settingsView == null
                || projectsView == null
                || screens.getWidth() == 0) return;
        if (historyScreen != null) historyScreen.resize(screens.getWidth() - dp(32));
        for (View view : new View[] {settingsView, projectsView}) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
            int width = Math.min(screens.getWidth(), dp(840));
            if (params.width != width) {
                params.width = width;
                params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                view.setLayoutParams(params);
            }
        }
    }

    @Override
    public Object onRetainCustomNonConfigurationInstance() {
        return browserTabs != null
                        && session != null
                        && !session.changingProject
                        && !workspaceUi.owner().isEmpty()
                        && workspaceUi.current()
                ? new RetainedBrowser(
                        workspaceUi.version(), browserTabs.recreationState(workspaceUi.owner()))
                : null;
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        if (root == null) {
            super.onSaveInstanceState(state);
            return;
        }
        interceptScreen.saveState(state);
        if (scopeEditor != null) scopeEditor.saveUi(state);
        if (matchReplaceEditor != null) matchReplaceEditor.saveUi(state);
        persistWorkspace();
        if (notesView != null) notesView.flush();
        intruderView.saveUi(state);
        sitemapView.saveUi(state);
        settingsView.saveBehaviorUi(state);
        state.putString("settings_category", settingsView.categoryName());
        state.putBoolean("settings_appearance", settingsView.appearanceOpen());
        state.putBoolean("settings_project_info", settingsView.projectInfoOpen());
        state.putBoolean("settings_tool_tabs", settingsView.toolTabsOpen());
        state.putInt("settings_scroll", settingsView.getScrollY());
        super.onSaveInstanceState(state);
        state.putString("console_project", session.projectId());
        state.putString("console_tab", browserHub.consoleTab());
        state.putString("download_export", pendingDownloadExport);
        historyScreen.saveState(state);
        state.putString("address", browserScreen.addressBar.text());
        state.putBoolean("browser", browserVisible);
        state.putInt("destination", currentDestination);
        state.putInt("previous_destination", previousDestination);
        state.putInt("tool", selectedTool().ordinal());
        state.putString("tool_id", selectedTool().name());
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (browserTabs != null
                && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            browserTabs.trim(true);
            session.previews.trimMemory();
        }
    }

    @Override
    protected void onDestroy() {
        if (root == null) {
            super.onDestroy();
            return;
        }
        certificates.dismiss();
        if (browserRoute != null) browserRoute.dispose();
        if (appLock != null) appLock.remove(lockObserver);
        if (quickTools != null) quickTools.dispose();
        if (scrollChrome != null) scrollChrome.dispose();
        if (browserScreen != null) browserScreen.reset();
        workspaceUi.dispose();
        if (projectHome != null) projectHome.dispose();
        if (browserScreen != null) browserScreen.addressBar.dispose();
        session.remove(observer);
        if (historyScreen != null) historyScreen.dispose();
        if (scopeEditor != null) scopeEditor.dismiss();
        if (matchReplaceEditor != null) matchReplaceEditor.dismiss();
        if (exchangeDetails != null) exchangeDetails.dispose();
        if (interceptScreen != null) interceptScreen.dispose();
        if (repeaterScreen != null) repeaterScreen.dispose();
        if (notesView != null) notesView.dispose();
        if (sitemapView != null) sitemapView.dispose();
        if (intruderView != null) intruderView.dispose();
        if (browserFind != null) browserFind.close();
        if (browserHub != null) browserHub.dismiss();
        if (browserScreen != null) browserScreen.overview.dispose();
        browserTabs.destroy();
        super.onDestroy();
    }
}
