package com.webmcp.browser.mcp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.net.Uri
import com.webmcp.browser.browser.BrowserStore
import com.webmcp.browser.browser.BrowserTab
import com.webmcp.browser.browser.SettingsStore
import com.webmcp.browser.browser.TabManager
import com.webmcp.browser.browser.UrlResolver
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Everything a [ToolHandler] is allowed to touch.
 *
 * Deliberately not a bag of callbacks: it exposes the browser objects plus the
 * few app-level services (storage, downloads, sharing) that tools need, so the
 * handler table reads like a feature list rather than a wiring diagram.
 */
class ToolContext(
    val appContext: Context,
    val tabs: TabManager,
    val settings: SettingsStore,
    val store: BrowserStore,
    val downloads: DownloadService,
    val serverStatus: () -> JSONObject,
) {

    /**
     * Runs [block] on the main thread and returns its value.
     *
     * Tool handlers always run on the MCP host thread, so this is a real hop; the
     * timeout exists because a wedged main thread must surface as a tool error
     * rather than a silently hung client.
     */
    fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val holder = AtomicReference<Result<T>>()
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            holder.set(runCatching(block))
            latch.countDown()
        }
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw ToolFailure("UI thread did not answer within 15s")
        }
        return holder.get()?.getOrThrow() ?: throw ToolFailure("UI task produced no result")
    }

    fun activeTab(): BrowserTab? = onMain { tabs.active() }

    fun requireTab(tabId: Int?): BrowserTab {
        return onMain {
            if (tabId == null) {
                tabs.active() ?: throw ToolFailure("no active tab")
            } else {
                tabs.all().firstOrNull { it.id == tabId }
                    ?: throw ToolFailure("no tab with id $tabId")
            }
        }
    }

    fun openTab(url: String, background: Boolean, incognito: Boolean): BrowserTab =
        onMain { tabs.open(url, background, incognito) }

    fun resolve(input: String): String =
        UrlResolver.resolve(input, settings.value.searchTemplate())

    /** Waits for the active tab to settle: load finished, or the deadline passes. */
    fun awaitLoad(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val tab = activeTab() ?: return false
            if (!tab.isLoading) {
                // Give the page a moment past onPageFinished for its own scripts.
                Thread.sleep(120)
                if (!tab.isLoading) return true
            }
            Thread.sleep(80)
        }
        return false
    }

    fun share(text: String, url: String?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, if (url.isNullOrBlank()) text else "$text\n$url")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(
            Intent.createChooser(intent, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun openExternal(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(intent)
    }

    /** App-private directory for screenshots and saved pages. */
    fun storageDir(name: String): File {
        val dir = File(appContext.filesDir, name)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }
}

/** Thrown by handlers for expected, user-facing failures. */
class ToolFailure(message: String) : Exception(message)
