package com.webmcp.browser.browser

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns the tab list, the single WebView container and the active tab.
 *
 * Exactly one WebView is attached to [container] at a time; other tabs keep their
 * WebView detached but alive so session state survives tab switching (via stays
 * "logged in" across tabs, like every mobile browser).
 *
 * All mutating methods must be called on the main thread; the MCP host marshals
 * through [runOnMain].
 */
class TabManager(
    private val context: Context,
    private val settingsStore: SettingsStore,
) {

    private val counter = AtomicInteger(0)
    private val tabs = LinkedHashMap<Int, BrowserTab>()
    private var activeId: Int = -1

    lateinit var container: FrameLayout
        private set

    var incognito: Boolean = false
        private set

    var onChanged: (() -> Unit)? = null

    /** Forwarded from tabs when a page finishes loading. */
    var onVisited: ((BrowserTab) -> Unit)? = null

    fun attach(container: FrameLayout) {
        this.container = container
        if (tabs.isEmpty()) {
            newTab(settingsStore.value.homePage.ifBlank { "about:blank" }, select = true)
        } else {
            active()?.let { attachView(it) }
        }
    }

    // ------------------------------------------------------------------- tabs

    fun open(url: String, background: Boolean, incognito: Boolean = this.incognito): BrowserTab {
        val tab = newTab(url, select = !background, incognito = incognito)
        return tab
    }

    private fun newTab(url: String, select: Boolean, incognito: Boolean = this.incognito): BrowserTab {
        val id = counter.incrementAndGet()
        val tab = BrowserTab(id, context, settingsStore.value, incognito)
        tab.onStateChanged = { _ -> notifyChanged() }
        tab.onVisited = { visited -> onVisited?.invoke(visited) }
        tab.onNewWindow = { opener ->
            // window.open: pop a sibling tab and let the page load there.
            val child = newTab("about:blank", select = true, incognito = opener.incognito)
            child.loadResolved("about:blank")
            true
        }
        tabs[id] = tab
        if (select || activeId < 0) {
            switchTo(id)
        } else {
            notifyChanged()
        }
        if (url != "about:blank") tab.loadUrl(url)
        return tab
    }

    fun close(id: Int): Boolean {
        val tab = tabs.remove(id) ?: return false
        if (activeId == id) {
            detachView(tab)
            val next = tabs.keys.lastOrNull()
            if (next != null) {
                switchTo(next)
            } else {
                activeId = -1
                newTab(settingsStore.value.homePage.ifBlank { "about:blank" }, select = true)
                notifyChanged()
                return true
            }
        } else {
            detachView(tab)
        }
        // Destroy off the UI thread: WebView.destroy must run on the main thread but
        // the surrounding cleanup does not.
        mainPost { tab.destroy() }
        notifyChanged()
        return true
    }

    fun closeAll() {
        val ids = tabs.keys.toList()
        ids.forEach { close(it) }
    }

    fun switchTo(id: Int): Boolean {
        val tab = tabs[id] ?: return false
        active()?.let { detachView(it) }
        activeId = id
        attachView(tab)
        notifyChanged()
        return true
    }

    fun move(id: Int, index: Int): Boolean {
        val tab = tabs[id] ?: return false
        val order = tabs.keys.toMutableList()
        val from = order.indexOf(id)
        if (from < 0) return false
        order.removeAt(from)
        val to = index.coerceIn(0, order.size)
        order.add(to, id)
        val reordered = LinkedHashMap<Int, BrowserTab>()
        order.forEach { key -> tabs[key]?.let { reordered[key] = it } }
        tabs.clear()
        tabs.putAll(reordered)
        notifyChanged()
        return tabs.containsKey(tab.id)
    }

    fun duplicate(id: Int): BrowserTab? {
        val tab = tabs[id] ?: return null
        return newTab(tab.url, select = true, incognito = tab.incognito)
    }

    fun active(): BrowserTab? = tabs[activeId]

    fun activeId(): Int = activeId

    fun requireActive(): BrowserTab = active()
        ?: throw IllegalStateException("no active tab")

    fun all(): List<BrowserTab> = tabs.values.toList()

    fun setIncognito(enabled: Boolean) {
        incognito = enabled
        // Private mode is a property of the session, so switch to a fresh tab list
        // rather than mutating live tabs (which would leave their cookies behind).
        closeAll()
        incognito = enabled
        newTab(settingsStore.value.homePage.ifBlank { "about:blank" }, select = true, incognito = enabled)
    }

    // ------------------------------------------------------------------ views

    private fun attachView(tab: BrowserTab) {
        val parent = tab.webView.parent as? ViewGroup
        if (parent != null && parent !== container) parent.removeView(tab.webView)
        if (tab.webView.parent == null) {
            container.addView(
                tab.webView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        tab.webView.requestFocus()
    }

    private fun detachView(tab: BrowserTab) {
        (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
    }

    private fun mainPost(block: () -> Unit) {
        container.post(block)
    }

    private fun notifyChanged() {
        onChanged?.invoke()
    }

    // --------------------------------------------------------------- navigation

    fun navigate(url: String): BrowserTab {
        val tab = active() ?: open(url, background = false)
        if (tab.url != url || tab.title.isEmpty()) tab.loadUrl(url)
        return tab
    }

    fun back(): Boolean = active()?.back() ?: false

    fun forward(): Boolean = active()?.forward() ?: false

    fun reload(bypassCache: Boolean) = active()?.reload(bypassCache)

    fun stop() = active()?.stopLoading()

    fun home(): BrowserTab {
        val tab = active() ?: open("about:blank", background = false)
        tab.loadUrl(settingsStore.value.homePage.ifBlank { "about:blank" })
        return tab
    }

    fun applySettings() {
        val s = settingsStore.value
        tabs.values.forEach { it.applySettings(s) }
        notifyChanged()
    }

    fun tabsJson(): JSONArray {
        val arr = JSONArray()
        tabs.values.forEach { tab ->
            arr.put(
                tab.stateJson().apply {
                    put("active", tab.id == activeId)
                    put("index", tabs.keys.indexOf(tab.id))
                },
            )
        }
        return arr
    }

    fun summaryJson(): JSONObject = JSONObject().apply {
        put("activeTabId", activeId)
        put("count", tabs.size)
        put("incognito", incognito)
    }
}
