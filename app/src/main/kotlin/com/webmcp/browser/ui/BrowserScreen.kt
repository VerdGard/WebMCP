package com.webmcp.browser.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * The whole browser screen: chrome on top, WebView container in the middle, the
 * MCP panel and sheets as modal bottom sheets.
 *
 * The WebView container is an [AndroidView] wrapping a plain FrameLayout that
 * [com.webmcp.browser.browser.TabManager] owns; tabs swap views inside it.
 */
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onRequestPermissions: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    var showTabs by remember { mutableStateOf(false) }
    var showDrawer by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showMcp by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }

    // Describe the visible chrome so `ui_screen` can report it.
    viewModel.screenDescriber = {
        JSONObject().apply {
            put("screen", "browser")
            put("toolbar", if (state.toolbarExpanded) "expanded" else "collapsed")
            put(
                "visiblePanels",
                org.json.JSONArray().apply {
                    if (showTabs) put("tabs")
                    if (showDrawer) put("menu")
                    if (showHistory) put("history")
                    if (showBookmarks) put("bookmarks")
                    if (showDownloads) put("downloads")
                    if (showSettings) put("settings")
                    if (showMcp) put("mcp")
                    if (showFind) put("find")
                },
            )
            put("activeTabId", state.activeTabId)
            put("url", state.url)
            put("title", state.title)
            put("loading", state.isLoading)
            put("mcpServerRunning", state.serverRunning)
        }
    }

    LaunchedEffect(Unit) { onRequestPermissions() }
    LaunchedEffect(Unit) { viewModel.startStatusPolling() }

    val darkTheme = if (state.settings.nightModeFollowSystem) {
        androidx.compose.foundation.isSystemInDarkTheme()
    } else {
        state.settings.nightMode
    }

    com.webmcp.browser.ui.theme.WebMcpTheme(darkTheme = darkTheme) {
        BrowserDrawer(
            open = showDrawer,
            onDismiss = { showDrawer = false },
            onAction = { action ->
                when (action) {
                    MenuAction.NewTab -> viewModel.newTab()
                    MenuAction.History -> showHistory = true
                    MenuAction.Bookmarks -> showBookmarks = true
                    MenuAction.Downloads -> showDownloads = true
                    MenuAction.Settings -> showSettings = true
                    MenuAction.McpPanel -> showMcp = true
                    MenuAction.AddBookmark -> viewModel.toggleBookmark()
                    MenuAction.Share -> {
                        viewModel.selectActive()?.let { tab ->
                            sharePage(context, tab.title, tab.url)
                        }
                    }
                    MenuAction.DesktopSite -> viewModel.updateSettings(
                        mapOf("desktopMode" to !state.settings.desktopMode),
                    )
                    MenuAction.FindInPage -> showFind = true
                }
            },
        ) {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    Column(Modifier.statusBarsPadding()) {
                        BrowserToolbar(
                            state = state,
                            onOmniboxChange = viewModel::onOmniboxChange,
                            onNavigate = {
                                viewModel.navigate(it)
                            },
                            onBack = viewModel::back,
                            onForward = viewModel::forward,
                            onReload = viewModel::reload,
                            onOpenTabs = { showTabs = true },
                            onOpenMenu = { showDrawer = true },
                        )
                    }
                },
                bottomBar = {
                    Box(Modifier.navigationBarsPadding()) {
                        BrowserBottomBar(
                            state = state,
                            onForward = viewModel::forward,
                            onHome = viewModel::home,
                            onToggleBookmark = viewModel::toggleBookmark,
                            onOpenMcp = { showMcp = true },
                        )
                    }
                },
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                    WebViewContainer(viewModel = viewModel)
                    if (state.tabs.isEmpty()) {
                        EmptyState(
                            text = "No tabs yet. Type a URL above, or start the MCP server " +
                                "and let a client open one.",
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }

        if (showTabs) {
            TabSwitcher(
                state = state,
                onSelect = {
                    viewModel.selectTab(it)
                    showTabs = false
                },
                onClose = viewModel::closeTab,
                onNewTab = {
                    viewModel.newTab()
                    showTabs = false
                },
                onDismiss = { showTabs = false },
            )
        }
        if (showHistory) {
            HistorySheet(
                loadHistory = { query -> viewModel.historyJson(query) },
                onOpen = {
                    viewModel.navigate(it)
                    showHistory = false
                },
                onClear = viewModel::clearHistory,
                onDismiss = { showHistory = false },
            )
        }
        if (showBookmarks) {
            BookmarksSheet(
                load = viewModel::bookmarksJson,
                onOpen = {
                    viewModel.navigate(it)
                    showBookmarks = false
                },
                onDelete = viewModel::removeBookmark,
                onDismiss = { showBookmarks = false },
            )
        }
        if (showDownloads) {
            DownloadsSheet(load = viewModel::downloadsJson, onDismiss = { showDownloads = false })
        }
        if (showSettings) {
            SettingsSheet(
                settings = state.settings,
                onUpdate = viewModel::updateSettings,
                onDismiss = { showSettings = false },
            )
        }
        if (showMcp) {
            McpPanel(
                state = state,
                endpoint = viewModel.endpoint(),
                token = viewModel.token(),
                coreVersion = viewModel.server.coreVersion,
                nativeAvailable = viewModel.server.nativeAvailable,
                toolNames = viewModel.registry.names().toList(),
                onToggleServer = viewModel::toggleServer,
                onRestart = viewModel::restartServer,
                onRotateToken = { viewModel.rotateToken() },
                onSetAuth = viewModel::setAuthEnabled,
                onDismiss = { showMcp = false },
            )
        }
        if (showFind) {
            FindSheet(
                onFind = { text -> viewModel.findInPage(text) },
                onClose = {
                    viewModel.clearFindInPage()
                    showFind = false
                },
                onDismiss = {
                    viewModel.clearFindInPage()
                    showFind = false
                },
            )
        }
    }
}

/** Hosts the TabManager's FrameLayout; created once per Activity. */
@Composable
private fun WebViewContainer(viewModel: BrowserViewModel) {
    AndroidView(
        factory = { ctx ->
            FrameLayout(ctx).also { viewModel.attachTabs(it) }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

private fun sharePage(context: android.content.Context, title: String, url: String) {
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_SUBJECT, title)
        putExtra(android.content.Intent.EXTRA_TEXT, "$title\n$url")
    }
    context.startActivity(android.content.Intent.createChooser(intent, "Share page"))
}
