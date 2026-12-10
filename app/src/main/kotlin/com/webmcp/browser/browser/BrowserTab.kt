package com.webmcp.browser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * One tab: the WebView plus everything needed to drive and inspect it.
 *
 * Threading: every WebView call is marshalled to the main thread. MCP tool
 * handlers run on the host thread and block on a [CompletableDeferred].
 *
 * Page access goes through the agent script in `assets/mcp/agent.js`, injected
 * at document start when the installed WebView supports it (otherwise on page
 * start/finish plus a lazy probe). No `addJavascriptInterface` is used, so pages
 * never see a native bridge object.
 */
@SuppressLint("SetJavaScriptEnabled")
class BrowserTab(
    val id: Int,
    private val context: Context,
    private val settings: BrowserSettings,
    val incognito: Boolean,
) {

    companion object {
        private val nextToken = AtomicLong(1)

        /** Caps stitched screenshots so a long page cannot exhaust the heap. */
        private const val MAX_CAPTURE_HEIGHT = 15_000

        val PAGE_SCHEMES = setOf("http", "https", "about", "data", "blob", "file", "javascript")

        @Volatile
        private var agentSource: String = ""

        private val sourceLock = Any()

        /** Loads the agent script once; every tab shares the same text. */
        fun bindAgentSource(ctx: Context) {
            synchronized(sourceLock) {
                if (agentSource.isNotEmpty()) return
                agentSource = ctx.assets.open("mcp/agent.js").bufferedReader().use { it.readText() }
            }
        }

        private fun source(): String = synchronized(sourceLock) { agentSource }
    }

    val webView: WebView = WebView(context)

    private val main = Handler(Looper.getMainLooper())

    /** token -> pending evaluation callback */
    private val waits = ConcurrentHashMap<Long, CompletableDeferred<String>>()

    var title: String = ""
        private set
    var url: String = "about:blank"
        private set
    var isLoading: Boolean = false
        private set
    var lastError: String = ""
        private set
    var progress: Int = 0
        private set

    var onStateChanged: ((BrowserTab) -> Unit)? = null

    /** Fired once per finished page load, for history recording. */
    var onVisited: ((BrowserTab) -> Unit)? = null

    /** Handles `window.open`; returning true means a new tab was created. */
    var onNewWindow: ((BrowserTab) -> Boolean)? = null

    private val documentStartSupported: Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    private val defaultUserAgent: String by lazy {
        runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault("Mozilla/5.0")
    }

    init {
        bindAgentSource(context)
        installClients()
        applySettings(settings)
        registerDocumentStartAgent()
    }

    // ------------------------------------------------------------------ clients

    private fun installClients() {
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, pageUrl: String?, favicon: Bitmap?) {
                isLoading = true
                lastError = ""
                progress = 0
                url = pageUrl ?: url
                if (!documentStartSupported) injectAgent()
                notifyChanged()
            }

            override fun onPageFinished(view: WebView, pageUrl: String?) {
                isLoading = false
                url = pageUrl ?: url
                title = view.title.orEmpty()
                if (!documentStartSupported) injectAgent()
                applyPagePreferences()
                onVisited?.invoke(this@BrowserTab)
                notifyChanged()
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (!request.isForMainFrame) return
                lastError = error.description?.toString().orEmpty()
                isLoading = false
                notifyChanged()
            }

            override fun doUpdateVisitedHistory(view: WebView, pageUrl: String?, isReload: Boolean) {
                url = pageUrl ?: url
                notifyChanged()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                if (!request.isForMainFrame) return false
                // Anything that is not a page load belongs to another app.
                return request.url.scheme.orEmpty() !in PAGE_SCHEMES
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress = newProgress
            }

            override fun onReceivedTitle(view: WebView, pageTitle: String?) {
                title = pageTitle.orEmpty()
                notifyChanged()
            }

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message,
            ): Boolean = onNewWindow?.invoke(this@BrowserTab) ?: false
        }
    }

    private fun registerDocumentStartAgent() {
        if (!documentStartSupported || !settings.javascript || source().isEmpty()) return
        runCatching {
            WebViewCompat.addDocumentStartJavaScript(webView, source(), setOf("*"))
        }
    }

    private fun injectAgent() {
        if (!settings.javascript) return
        val src = source()
        if (src.isEmpty()) return
        // Async on purpose: this runs from page callbacks on the main thread, and
        // blocking there would deadlock the callback we are waiting for.
        evaluateAsync(src)
    }

    /** Fire-and-forget evaluation. Safe on the main thread. */
    private fun evaluateAsync(script: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            webView.evaluateJavascript(script, null)
        } else {
            main.post { webView.evaluateJavascript(script, null) }
        }
    }

    /** Re-asserts desktop mode and ad blocking after each load. */
    private fun applyPagePreferences() {
        if (!settings.javascript) return
        if (settings.desktopMode) evaluateAsync("window.__webmcp && window.__webmcp.desktop(true)")
        if (settings.adblock) evaluateAsync("window.__webmcp && window.__webmcp.adblock()")
    }

    private fun notifyChanged() {
        onStateChanged?.invoke(this)
    }

    private fun post(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun <T> onMainAwait(timeoutMs: Long, block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val holder = AtomicReference<T?>()
        val latch = CountDownLatch(1)
        main.post {
            try {
                holder.set(block())
            } finally {
                latch.countDown()
            }
        }
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) holder.get() else null
    }

    // ------------------------------------------------------------------ loading

    fun loadUrl(raw: String) = loadResolved(UrlResolver.resolve(raw, settings.searchTemplate()))

    fun loadResolved(target: String) {
        post { webView.loadUrl(target) }
    }

    fun back(): Boolean = onMainAwait(5000) {
        val can = webView.canGoBack()
        if (can) webView.goBack()
        can
    } ?: false

    fun forward(): Boolean = onMainAwait(5000) {
        val can = webView.canGoForward()
        if (can) webView.goForward()
        can
    } ?: false

    fun reload(bypassCache: Boolean) {
        if (bypassCache) post { webView.clearCache(true) }
        post { webView.reload() }
    }

    fun stopLoading() = post { webView.stopLoading() }

    fun canGoBack(): Boolean = onMainAwait(3000) { webView.canGoBack() } ?: false

    fun canGoForward(): Boolean = onMainAwait(3000) { webView.canGoForward() } ?: false

    fun destroy() {
        waits.values.forEach { it.cancel() }
        waits.clear()
        runCatching {
            onMainAwait(3000) {
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.stopLoading()
                webView.webChromeClient = null
                webView.webViewClient = WebViewClient()
                webView.destroy()
                true
            }
        }
    }

    fun applySettings(s: BrowserSettings) {
        post {
            val ws = webView.settings
            ws.javaScriptEnabled = s.javascript
            ws.domStorageEnabled = true
            ws.databaseEnabled = true
            ws.loadsImagesAutomatically = s.images
            ws.blockNetworkImage = !s.images
            ws.setSupportZoom(true)
            ws.builtInZoomControls = true
            ws.displayZoomControls = false
            ws.useWideViewPort = s.desktopMode
            ws.loadWithOverviewMode = s.desktopMode
            ws.textZoom = s.textZoom
            ws.mediaPlaybackRequiresUserGesture = true
            ws.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            ws.userAgentString = s.userAgent.ifBlank { userAgentFor(s.desktopMode) }
            if (s.doNotTrack) ws.setGeolocationEnabled(false)
            CookieManager.getInstance().setAcceptCookie(!incognito)
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, !incognito)
        }
        registerDocumentStartAgent()
    }

    private fun userAgentFor(desktop: Boolean): String {
        val base = defaultUserAgent.replace("; wv", "").replace(" Version/4.0", "")
        if (!desktop) return base
        return base
            .replace(Regex("""\(Linux;[^)]*\)"""), "(X11; Linux x86_64)")
            .replace("Mobile Safari", "Safari")
    }

    // --------------------------------------------------------------- evaluation

    /**
     * Evaluate `script` and return the callback value exactly as WebView encodes
     * it (JSON). Returns null on timeout or when the WebView is gone.
     */
    private fun evaluate(script: String, timeoutMs: Long = 5000): String? {
        val token = nextToken.getAndIncrement()
        val deferred = CompletableDeferred<String>()
        waits[token] = deferred
        val dispatched = onMainAwait(5000) {
            webView.evaluateJavascript(script) { value ->
                waits.remove(token)?.complete(value ?: "null")
            }
            true
        }
        if (dispatched != true) {
            waits.remove(token)
            return null
        }
        val raw = runBlocking {
            runCatching { withTimeout(timeoutMs) { deferred.await() } }.getOrNull()
        }
        waits.remove(token)
        return raw
    }

    /** Decoded value of a script position, or null. */
    private fun evaluateValue(script: String, timeoutMs: Long = 5000): Any? {
        val raw = evaluate(script, timeoutMs) ?: return null
        if (raw == "null" || raw.isBlank()) return null
        return runCatching { JSONTokener(raw).nextValue() }.getOrNull()
    }

    /**
     * Evaluate an expression and return it as a JSONObject. Objects pass through,
     * scalars are wrapped as `{"value": ...}`, and a failure becomes `{"error": ...}`.
     */
    fun evaluateJson(script: String, timeoutMs: Long = 5000): JSONObject {
        val value = evaluateValue(script, timeoutMs)
            ?: return JSONObject().put("error", "evaluation timed out or returned null")
        return when (value) {
            is JSONObject -> value
            is String -> runCatching { JSONObject(value) }
                .getOrElse { JSONObject().put("error", "not JSON: ${value.take(160)}") }
            else -> JSONObject().put("value", value)
        }
    }

    /** True once the agent answers the version handshake; injects if missing. */
    fun agentReady(timeoutMs: Long = 2500): Boolean {
        if (!settings.javascript) return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val probe = evaluateValue("(window.__webmcp && window.__webmcp.version) || 0", 1500)
            if ((probe as? Number)?.toInt()?.let { it >= 1 } == true) return true
            injectAgent()
            Thread.sleep(150)
        }
        return false
    }

    /**
     * Call `window.__webmcp.<fn>(args)`.
     *
     * The agent always returns a JSON string envelope `{"ok":true,"value":...}`
     * or `{"ok":false,"error":"..."}`; this unwraps it to the payload or an
     * `{"error": ...}` object.
     */
    fun callAgent(fn: String, args: JSONObject = JSONObject(), timeoutMs: Long = 8000): JSONObject {
        if (!settings.javascript) {
            return JSONObject().put("error", "JavaScript is disabled in browser settings")
        }
        val script = "(function(){try{var r=window.__webmcp.$fn($args);" +
            "return typeof r==='string'?r:JSON.stringify({ok:true,value:r});" +
            "}catch(e){return JSON.stringify({ok:false,error:String(e&&e.message||e)});}})()"
        var envelope = evaluateValue(script, timeoutMs)
        if (envelope == null && agentReady()) {
            envelope = evaluateValue(script, timeoutMs)
        }
        val text = envelope as? String
            ?: return JSONObject().put("error", "page agent unavailable; reload the page")
        val obj = runCatching { JSONObject(text) }.getOrNull()
            ?: return JSONObject().put("error", "agent envelope is not JSON: ${text.take(160)}")
        if (!obj.optBoolean("ok", false)) {
            return JSONObject().put("error", obj.optString("error", "agent error"))
        }
        return when (val value = obj.opt("value")) {
            null, JSONObject.NULL -> JSONObject()
            is JSONObject -> value
            else -> JSONObject().put("value", value)
        }
    }

    /**
     * Runs model-authored JavaScript verbatim.
     *
     * The snippet is wrapped so a thrown error or a returned promise becomes a JSON
     * envelope instead of an unhandled exception in the page. Promises are reported
     * as `<promise>` rather than awaited: `evaluateJavascript` has no await hook, and
     * silently resolving one would make the tool appear to hang.
     */
    fun executeJs(script: String, timeoutMs: Long): JSONObject {
        if (!settings.javascript) {
            return JSONObject().put("error", "JavaScript is disabled in browser settings")
        }
        val source = JSONObject.quote(script)
        val wrapped = "(function(){try{" +
            "var r=eval($source);" +
            "if(r&&typeof r.then==='function'){return '{\"ok\":true,\"value\":\"<promise>\"}';}" +
            "return JSON.stringify({ok:true,value:r===undefined?null:r});" +
            "}catch(e){return JSON.stringify({ok:false,error:String((e&&e.message)||e)});}})()"
        val raw = evaluateValue(wrapped, timeoutMs)
            ?: return JSONObject().put("error", "evaluation timed out after ${timeoutMs}ms")
        val obj = when (raw) {
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            is JSONObject -> raw
            else -> null
        } ?: return JSONObject().put("error", "unexpected evaluation result")
        if (!obj.optBoolean("ok", false)) {
            return JSONObject().put("error", obj.optString("error", "script threw"))
        }
        val value = obj.opt("value")
        return if (value == null || value == JSONObject.NULL) JSONObject() else JSONObject().put("value", value)
    }

    // ------------------------------------------------------------------ capture

    /**
     * Renders the WebView to a PNG.
     *
     * Full-page capture scrolls the page in viewport-sized slices and stitches
     * them, so the WebView renders real pixels instead of one stretched screenful.
     * Scrolling happens through [evaluateValue] from the caller's thread, never
     * inside the main-thread draw block: that would deadlock waiting on a callback
     * only the main thread can deliver.
     */
    fun capturePng(fullPage: Boolean): Bitmap? {
        val size = onMainAwait(5000) { webView.width to webView.height } ?: return null
        val width = size.first.coerceAtLeast(1)
        val viewportHeight = size.second.coerceAtLeast(1)

        var targetHeight = viewportHeight
        var savedScroll = 0
        if (fullPage) {
            val doc = (evaluateValue(
                "Math.max(document.documentElement?document.documentElement.scrollHeight:0, " +
                    "document.body?document.body.scrollHeight:0)",
                2500,
            ) as? Number)?.toInt() ?: 0
            savedScroll = (evaluateValue("Math.round(window.scrollY)", 1500) as? Number)?.toInt() ?: 0
            if (doc > viewportHeight) targetHeight = doc
        }
        val height = targetHeight.coerceIn(1, MAX_CAPTURE_HEIGHT)

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        var drawn = 0
        while (drawn < height) {
            if (height > viewportHeight) {
                evaluateValue("window.scrollTo(0,$drawn)", 1500)
            }
            val sliceHeight = minOf(viewportHeight, height - drawn)
            val slice = onMainAwait(5000) {
                val bmp = Bitmap.createBitmap(width, sliceHeight, Bitmap.Config.ARGB_8888)
                webView.draw(Canvas(bmp))
                bmp
            } ?: run {
                bitmap.recycle()
                return null
            }
            canvas.drawBitmap(slice, 0f, drawn.toFloat(), null)
            slice.recycle()
            if (height <= viewportHeight) break
            drawn += viewportHeight
        }
        if (savedScroll != 0) evaluateValue("window.scrollTo(0,$savedScroll)", 1500)
        return bitmap
    }

    fun pngBase64(bitmap: Bitmap): String {
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    // ------------------------------------------------------------------ cookies

    fun cookiesFor(target: String = url): String =
        runCatching { CookieManager.getInstance().getCookie(target) }.getOrNull().orEmpty()

    fun setCookie(target: String, cookie: String) {
        runCatching { CookieManager.getInstance().setCookie(target, cookie) }
        runCatching { CookieManager.getInstance().flush() }
    }

    fun clearAllCookies() {
        runCatching { CookieManager.getInstance().removeAllCookies(null) }
        runCatching { CookieManager.getInstance().flush() }
    }

    fun currentOrigin(): String {
        val u = Uri.parse(url)
        return "${u.scheme}://${u.host}"
    }

    // ------------------------------------------------------------------- status

    fun stateJson(): JSONObject = JSONObject().apply {
        put("tabId", id)
        put("url", url)
        put("title", title)
        put("loading", isLoading)
        put("progress", progress)
        put("incognito", incognito)
        put("error", lastError)
    }

    fun detailJson(): JSONObject = stateJson().apply {
        put("canGoBack", canGoBack())
        put("canGoForward", canGoForward())
    }
}
