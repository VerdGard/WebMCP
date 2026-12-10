package com.webmcp.browser.mcp

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/**
 * Persisted MCP server configuration: port, bearer token, autostart.
 *
 * The token is generated once and never leaves the device except through the
 * panel's "copy" action; it is not written to logs.
 */
class McpConfig(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var port: Int
        get() = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_PORT, value.coerceIn(0, 65535)).apply()

    /** Fixed port the user asked for; 0 means "let the OS choose". */
    var preferredPort: Int
        get() = prefs.getInt(KEY_PREFERRED_PORT, DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_PREFERRED_PORT, value.coerceIn(0, 65535)).apply()

    var token: String
        get() = prefs.getString(KEY_TOKEN, null).orEmpty()
        set(value) = prefs.edit().putString(KEY_TOKEN, value).apply()

    var authEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTH, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTH, value).apply()

    /** Port actually bound by the running server, 0 when stopped. */
    var boundPort: Int
        get() = prefs.getInt(KEY_BOUND_PORT, 0)
        set(value) = prefs.edit().putInt(KEY_BOUND_PORT, value).apply()

    var autoStart: Boolean
        get() = prefs.getBoolean(KEY_AUTOSTART, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOSTART, value).apply()

    var lastError: String
        get() = prefs.getString(KEY_ERROR, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_ERROR, value).apply()

    /** Creates a token on first use; returns the effective token for a session. */
    fun ensureToken(): String {
        val current = token
        if (current.length >= 16) return current
        val fresh = newToken()
        token = fresh
        return fresh
    }

    fun rotateToken(): String {
        val fresh = newToken()
        token = fresh
        return fresh
    }

    companion object {
        private const val PREFS = "webmcp_server"
        private const val KEY_PORT = "port"
        private const val KEY_PREFERRED_PORT = "preferred_port"
        private const val KEY_BOUND_PORT = "bound_port"
        private const val KEY_TOKEN = "token"
        private const val KEY_AUTH = "auth"
        private const val KEY_AUTOSTART = "autostart"
        private const val KEY_ERROR = "last_error"

        const val DEFAULT_PORT = 8931

        fun newToken(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
