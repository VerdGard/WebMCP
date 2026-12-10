package com.webmcp.browser.mcp

/**
 * JNI surface of the Rust core (`core/src/jni_bridge.rs`).
 *
 * Every call returns a JSON string so no object ownership crosses the boundary.
 * The declarations and their native counterparts are kept in lockstep by
 * `docs/CONTRACT.md` §3 and by `NativeContractTest`.
 */
object McpNative {

    /** True when libwebmcp_core.so loaded; tools then report a clear error instead of crashing. */
    val available: Boolean = try {
        System.loadLibrary("webmcp_core")
        true
    } catch (t: Throwable) {
        false
    }

    /** Core version string, or "unavailable". */
    external fun nativeVersion(): String

    /**
     * Start the loopback HTTP server.
     * @param port 0 picks a free port
     * @param token empty disables bearer auth (loopback only)
     * @return `{"running":true,"port":N,"bind":"127.0.0.1"}` or `{"running":false,"error":"..."}`
     */
    external fun nativeStart(port: Int, token: String, bind: String): String

    external fun nativeStop(): String

    external fun nativeStatus(): String

    /** Block up to [timeoutMs] for one tool call; empty string means no work. */
    external fun nativePoll(timeoutMs: Long): String

    external fun nativeComplete(id: Long, resultJson: String): Boolean

    /** Catalog JSON, identical to the packaged asset. */
    external fun nativeToolsJson(): String
}
