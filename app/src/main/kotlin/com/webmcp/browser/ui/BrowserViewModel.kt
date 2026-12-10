package com.webmcp.browser.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.widget.FrameLayout
import com.webmcp.browser.browser.BrowserSettings
import com.webmcp.browser.browser.BrowserStore
import com.webmcp.browser.browser.BrowserTab
import com.webmcp.browser.browser.TabManager
import com.webmcp.browser.browser.SettingsStore
import com.webmcp.browser.browser.UrlResolver
import com.webmcp.browser.mcp.DownloadService
import com.webmcp.browser.mcp.McpConfig
import com.webmcp.browser.mcp.McpServer
import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Single source of UI state and the owner of the browser/MCP wiring.
 *
 * Lives in the Activity's scope (not a Service): the browser and its WebViews are
 * inherently foreground objects, and keeping the MCP server inside the same
 * lifecycle means its lifetime and the tabs' lifetime cannot diverge.
 */
class BrowserViewModel(private val app: Application) : AndroidViewModel(app) {

    data class UiState(
        val tabs: List<TabInfo> = emptyList(),
        val activeTabId: Int = -1,
        val omnibox: String = "",
        val editingOmnibox: Boolean = false,
        val progress: Int = 0,
        val isLoading: Boolean = false,
        val title: String = "",
        val url: String = "",
        val canGoBack: Boolean = false,
        val canGoForward: Boolean = false,
        val isBookmarked: Boolean = false,
        val incognito: Boolean = false,
        val serverRunning: Boolean = false,
        val serverState: String = "STOPPED",
        val serverPort: Int = 0,
        val serverError: String = "",
        val toolCount: Int = 0,
        val requestCount: Long = 0,
        val callCount: Long = 0,
        val errorCount: Long = 0,
        val settings: BrowserSettings = BrowserSettings(),
        val toolbarExpanded: Boolean = true,
    )

    data class TabInfo(
        val id: Int,
        val title: String,
        val url: String,
        val active: Boolean,
        val loading: Boolean,
    )

    val settingsStore = SettingsStore(app)
    val store = BrowserStore(app)
    val tabs = TabManager(app, settingsStore)
    val mcpConfig = McpConfig(app)
    val downloads = DownloadService(app)

    /** Set by the Activity so `ui_screen` can describe the visible chrome. */
    var screenDescriber: (() -> JSONObject) = { JSONObject().put("screen", "unknown") }

    val registry: ToolRegistry = ToolRegistry { screenDescriber() }

    private val toolContext: ToolContext = ToolContext(
        appContext = app,
        tabs = tabs,
        settings = settingsStore,
        store = store,
        downloads = downloads,
        serverStatus = { server.status() },
    )

    val server: McpServer = McpServer(
        config = mcpConfig,
        registry = registry,
        contextProvider = { toolContext },
    )

    private val _state: MutableStateFlow<UiState> = MutableStateFlow(
        UiState(
            settings = settingsStore.value,
            toolCount = registry.names().size,
            serverState = if (server.state == McpServer.State.RUNNING) "RUNNING" else "STOPPED",
            serverRunning = server.state == McpServer.State.RUNNING,
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Tab events arrive from WebView callbacks on the main thread. */
    var onTabsChanged: (() -> Unit)? = null

    init {
        tabs.onChanged = { publishTabs() }
        tabs.onVisited = { tab ->
            // Skipped for private tabs and when the user turned history off.
            if (settingsStore.value.saveHistory && !tab.incognito) {
                store.recordHistory(tab.url, tab.title)
            }
        }
        settingsStore.listeners = {
            _state.value = _state.value.copy(settings = settingsStore.value)
            tabs.applySettings()
        }
        viewModelScope.launch { startServerIfConfigured() }
    }

    // ------------------------------------------------------------------ server

    private suspend fun startServerIfConfigured() {
        if (!mcpConfig.autoStart) return
        withContext(Dispatchers.IO) { server.start() }
        refreshServerStatus()
    }

    fun toggleServer() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (server.state == McpServer.State.RUNNING) server.stop() else server.start()
            }
            refreshServerStatus()
        }
    }

    fun restartServer() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { server.restart() }
            refreshServerStatus()
        }
    }

    fun refreshServerStatus() {
        val status = server.status()
        _state.value = _state.value.copy(
            serverRunning = status.optBoolean("running", false),
            serverState = status.optString("state", "STOPPED"),
            serverPort = status.optInt("port", 0),
            serverError = status.optString("lastError", ""),
            toolCount = status.optInt("toolCount", registry.names().size),
            requestCount = status.optLong("requests", 0),
            callCount = status.optLong("toolCalls", 0),
            errorCount = status.optLong("errors", 0),
        )
    }

    fun setAuthEnabled(enabled: Boolean) {
        mcpConfig.authEnabled = enabled
        viewModelScope.launch {
            withContext(Dispatchers.IO) { server.restart() }
            refreshServerStatus()
        }
    }

    fun rotateToken(): String {
        val token = mcpConfig.rotateToken()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { server.restart() }
            refreshServerStatus()
        }
        return token
    }

    fun setPreferredPort(port: Int) {
        mcpConfig.preferredPort = port
        viewModelScope.launch {
            withContext(Dispatchers.IO) { server.restart() }
            refreshServerStatus()
        }
    }

    fun endpoint(): String = server.endpoint()

    fun token(): String = server.currentToken()

    // -------------------------------------------------------------------- tabs

    fun attachTabs(container: FrameLayout) {
        tabs.attach(container)
        publishTabs()
        syncActive()
    }

    private fun publishTabs() {
        val list = tabs.all().map {
            TabInfo(it.id, it.title, it.url, it.id == tabs.activeId(), it.isLoading)
        }
        _state.value = _state.value.copy(tabs = list, activeTabId = tabs.activeId())
        syncActive()
        onTabsChanged?.invoke()
    }

    private fun syncActive() {
        val tab = tabs.active()
        if (tab != null) {
            _state.value = _state.value.copy(
                title = tab.title,
                url = tab.url,
                isLoading = tab.isLoading,
                progress = tab.progress,
                canGoBack = tab.canGoBack(),
                canGoForward = tab.canGoForward(),
                incognito = tab.incognito,
                isBookmarked = runCatching { store.isBookmarked(tab.url) }.getOrDefault(false),
            )
        }
        _state.value = _state.value.copy(incognito = tabs.incognito)
    }

    fun newTab(url: String = settingsStore.value.homePage.ifBlank { "about:blank" }) {
        tabs.open(url, background = false)
        publishTabs()
    }

    fun closeTab(id: Int) {
        tabs.close(id)
        publishTabs()
    }

    fun selectTab(id: Int) {
        tabs.switchTo(id)
        publishTabs()
    }

    fun selectActive(): BrowserTab? = tabs.active()

    // --------------------------------------------------------------- navigation

    fun navigate(input: String) {
        val resolved = UrlResolver.resolve(input, settingsStore.value.searchTemplate())
        val tab = tabs.active()
        if (tab == null) {
            tabs.open(resolved, background = false)
        } else {
            tab.loadResolved(resolved)
        }
        _state.value = _state.value.copy(omnibox = resolved, editingOmnibox = false)
        publishTabs()
    }

    fun onOmniboxChange(text: String) {
        _state.value = _state.value.copy(omnibox = text, editingOmnibox = true)
    }

    /** Entering edit mode seeds the field with the real url, not the stripped host. */
    fun onOmniboxFocus(editing: Boolean) {
        _state.value = if (editing) {
            _state.value.copy(editingOmnibox = true, omnibox = _state.value.url)
        } else {
            _state.value.copy(editingOmnibox = false)
        }
    }

    fun back() {
        tabs.back()
        publishTabs()
    }

    fun forward() {
        tabs.forward()
        publishTabs()
    }

    fun reload() {
        tabs.reload(false)
        publishTabs()
    }

    fun stop() {
        tabs.stop()
        publishTabs()
    }

    fun home() {
        tabs.home()
        publishTabs()
    }

    fun toggleBookmark() {
        val tab = tabs.active() ?: return
        if (store.isBookmarked(tab.url)) {
            store.removeBookmark(null, tab.url)
        } else {
            store.addBookmark(tab.url, tab.title.ifBlank { tab.url }, "")
        }
        syncActive()
    }

    // ----------------------------------------------------------------- settings

    fun updateSettings(patch: Map<String, Any?>) {
        runCatching { settingsStore.update(patch) }
        _state.value = _state.value.copy(settings = settingsStore.value)
        tabs.applySettings()
    }

    fun setIncognito(enabled: Boolean) {
        tabs.setIncognito(enabled)
        updateSettings(mapOf("incognito" to enabled))
        publishTabs()
    }

    fun setToolbarExpanded(expanded: Boolean) {
        _state.value = _state.value.copy(toolbarExpanded = expanded)
    }

    fun historySuggestions(prefix: String): List<String> =
        runCatching { store.historySuggestions(prefix, 6) }.getOrDefault(emptyList())

    fun historyJson(query: String = "", limit: Int = 200): JSONArray = store.queryHistory(query, limit)

    fun bookmarksJson(): JSONArray = store.bookmarks()

    fun downloadsJson(): JSONArray = store.downloads()

    fun clearHistory(range: String) {
        store.deleteHistory(range)
        syncActive()
    }

    fun addBookmark(url: String, title: String, folder: String) {
        store.addBookmark(url, title, folder)
        syncActive()
    }

    fun removeBookmark(id: Long?, url: String?) {
        store.removeBookmark(id, url)
        syncActive()
    }

    /** Highlights matches in the active page through the page agent. */
    fun findInPage(text: String): Int {
        val tab = tabs.active() ?: return 0
        val result = tab.callAgent("find", JSONObject().put("text", text), timeoutMs = 5000)
        return result.optInt("matches", 0)
    }

    fun clearFindInPage() {
        tabs.active()?.callAgent("clearFind", JSONObject(), timeoutMs = 3000)
    }

    /** Keeps counters fresh while the MCP panel is visible. */
    fun startStatusPolling() {
        viewModelScope.launch {
            while (true) {
                refreshServerStatus()
                delay(2000)
            }
        }
    }

    override fun onCleared() {
        server.shutdown()
        tabs.closeAll()
        store.close()
        super.onCleared()
    }
}
