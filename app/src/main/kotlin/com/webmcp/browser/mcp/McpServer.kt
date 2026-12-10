package com.webmcp.browser.mcp

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Runs the Rust core's HTTP server and services its tool-call queue.
 *
 * The core blocks inside `tools/call` until this loop answers, so the loop must
 * keep polling for as long as the server runs. Each job executes serially: two
 * concurrent tool calls touching the same WebView would interleave and the page
 * agent state (refs, focus) is not safe for that.
 */
class McpServer(
    private val config: McpConfig,
    private val registry: ToolRegistry,
    contextProvider: () -> ToolContext?,
    private val onStatusChanged: (JSONObject) -> Unit = {},
) {

    enum class State { STOPPED, STARTING, RUNNING, ERROR }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    private val toolContext = contextProvider

    @Volatile
    var state: State = State.STOPPED
        private set

    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    var port: Int = 0
        private set

    val nativeAvailable: Boolean get() = McpNative.available

    val coreVersion: String
        get() = if (McpNative.available) runCatching { McpNative.nativeVersion() }.getOrDefault("?") else "unavailable"

    /** Effective token: empty when auth is disabled. */
    fun currentToken(): String = if (config.authEnabled) config.ensureToken() else ""

    /**
     * Start the server and the dispatch loop.
     * @return true when the socket is listening
     */
    fun start(): Boolean {
        if (!McpNative.available) {
            state = State.ERROR
            lastError = "libwebmcp_core.so could not be loaded; this build has no Rust core for this ABI"
            config.lastError = lastError
            publishStatus()
            return false
        }
        if (state == State.RUNNING) return true

        state = State.STARTING
        publishStatus()
        val token = currentToken()
        val requested = config.preferredPort
        val result = runCatching { McpNative.nativeStart(requested, token, BIND) }
            .getOrElse {
                state = State.ERROR
                lastError = "nativeStart failed: ${it.message}"
                config.lastError = lastError
                publishStatus()
                return false
            }
        val json = runCatching { JSONObject(result) }.getOrNull()
        if (json == null || !json.optBoolean("running", false)) {
            state = State.ERROR
            lastError = json?.optString("error").orEmpty().ifBlank { "core refused to start: $result" }
            config.lastError = lastError
            publishStatus()
            return false
        }

        port = json.optInt("port", requested)
        config.boundPort = port
        lastError = ""
        config.lastError = ""
        state = State.RUNNING
        startDispatchLoop()
        publishStatus()
        return true
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        if (McpNative.available) {
            runCatching { McpNative.nativeStop() }
        }
        state = State.STOPPED
        port = 0
        config.boundPort = 0
        publishStatus()
    }

    fun restart(): Boolean {
        stop()
        return start()
    }

    /** Serial dispatch loop: poll one job, run it, answer it, repeat. */
    private fun startDispatchLoop() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val job = runCatching { McpNative.nativePoll(POLL_TIMEOUT_MS) }
                    .getOrElse { "" }
                if (job.isBlank()) {
                    // Empty means "no work in this window", not "server down"; the
                    // native side returns immediately when stopped.
                    delay(60)
                    continue
                }
                handleJob(job)
            }
        }
    }

    private fun handleJob(jobJson: String) {
        val job = runCatching { JSONObject(jobJson) }.getOrNull()
        if (job == null) {
            Log.w(TAG, "unparseable job from core: ${jobJson.take(200)}")
            return
        }
        val id = job.optLong("id", -1)
        val tool = job.optString("tool")
        val args = job.optJSONObject("arguments") ?: JSONObject()

        val ctx = toolContext()
        val result: JSONObject = if (ctx == null) {
            ToolResult.fail("browser is not attached to an activity; open the app")
        } else {
            val started = System.currentTimeMillis()
            val r = registry.execute(tool, args, ctx)
            val elapsed = System.currentTimeMillis() - started
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "tool $tool in ${elapsed}ms ok=${!r.optBoolean("isError", false)}")
            }
            r
        }
        if (id >= 0) {
            runCatching { McpNative.nativeComplete(id, result.toString()) }
        }
    }

    /** Status as shown in the MCP panel, straight from the core plus Kotlin state. */
    fun status(): JSONObject {
        val native = if (McpNative.available) {
            runCatching { JSONObject(McpNative.nativeStatus()) }.getOrElse { JSONObject() }
        } else {
            JSONObject()
        }
        native.put("state", state.name)
        native.put("nativeAvailable", McpNative.available)
        native.put("lastError", lastError)
        native.put("coreVersion", coreVersion)
        native.put("authEnabled", config.authEnabled)
        native.put("toolCount", registry.names().size)
        return native
    }

    /** Endpoint string clients paste into their MCP config. */
    fun endpoint(): String = "http://$BIND:$port/mcp"

    private fun publishStatus() {
        onStatusChanged(status())
    }

    fun shutdown() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "WebMcpServer"
        private const val BIND = "127.0.0.1"
        private const val POLL_TIMEOUT_MS = 400L
    }
}
