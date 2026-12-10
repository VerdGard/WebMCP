package com.webmcp.browser.browser

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject

/**
 * Every user-facing browser setting.
 *
 * The keys and value types here are the public contract documented in
 * `docs/CONTRACT.md` §6, because `settings_get` / `settings_set` expose them
 * verbatim to MCP clients.
 */
data class BrowserSettings(
    val searchEngine: String = "duckduckgo",
    val customSearchUrl: String = "https://duckduckgo.com/?q=%s",
    val homePage: String = "about:blank",
    val javascript: Boolean = true,
    val images: Boolean = true,
    val desktopMode: Boolean = false,
    val nightMode: Boolean = false,
    val nightModeFollowSystem: Boolean = true,
    val textZoom: Int = 100,
    val adblock: Boolean = true,
    val doNotTrack: Boolean = true,
    val saveHistory: Boolean = true,
    val incognito: Boolean = false,
    val readerMode: Boolean = false,
    val userAgent: String = "",
    val autoFill: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("searchEngine", searchEngine)
        put("customSearchUrl", customSearchUrl)
        put("homePage", homePage)
        put("javascript", javascript)
        put("images", images)
        put("desktopMode", desktopMode)
        put("nightMode", nightMode)
        put("nightModeFollowSystem", nightModeFollowSystem)
        put("textZoom", textZoom)
        put("adblock", adblock)
        put("doNotTrack", doNotTrack)
        put("saveHistory", saveHistory)
        put("incognito", incognito)
        put("readerMode", readerMode)
        put("userAgent", userAgent)
        put("autoFill", autoFill)
    }

    /** Search URL template with `%s` where the encoded query goes. */
    fun searchTemplate(): String = when (searchEngine) {
        "google" -> "https://www.google.com/search?q=%s"
        "bing" -> "https://www.bing.com/search?q=%s"
        "baidu" -> "https://www.baidu.com/s?wd=%s"
        "startpage" -> "https://www.startpage.com/sp/search?query=%s"
        "custom" -> customSearchUrl.ifBlank { DEFAULT_SEARCH }
        else -> "https://duckduckgo.com/?q=%s"
    }

    companion object {
        const val DEFAULT_SEARCH = "https://duckduckgo.com/?q=%s"
        val ENGINES = listOf("duckduckgo", "google", "bing", "baidu", "startpage", "custom")
        val KEYS = listOf(
            "searchEngine", "customSearchUrl", "homePage", "javascript", "images",
            "desktopMode", "nightMode", "nightModeFollowSystem", "textZoom", "adblock",
            "doNotTrack", "saveHistory", "incognito", "readerMode", "userAgent", "autoFill",
        )
    }
}

/**
 * Settings persistence, plus change notification so live WebViews pick up toggles.
 */
class SettingsStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("webmcp_settings", Context.MODE_PRIVATE)

    var listeners: (() -> Unit)? = null

    var value: BrowserSettings = load()
        private set

    private fun load(): BrowserSettings {
        val d = BrowserSettings()
        return BrowserSettings(
            searchEngine = prefs.getString("searchEngine", d.searchEngine)!!,
            customSearchUrl = prefs.getString("customSearchUrl", d.customSearchUrl)!!,
            homePage = prefs.getString("homePage", d.homePage)!!,
            javascript = prefs.getBoolean("javascript", d.javascript),
            images = prefs.getBoolean("images", d.images),
            desktopMode = prefs.getBoolean("desktopMode", d.desktopMode),
            nightMode = prefs.getBoolean("nightMode", d.nightMode),
            nightModeFollowSystem = prefs.getBoolean("nightModeFollowSystem", d.nightModeFollowSystem),
            textZoom = prefs.getInt("textZoom", d.textZoom),
            adblock = prefs.getBoolean("adblock", d.adblock),
            doNotTrack = prefs.getBoolean("doNotTrack", d.doNotTrack),
            saveHistory = prefs.getBoolean("saveHistory", d.saveHistory),
            incognito = prefs.getBoolean("incognito", d.incognito),
            readerMode = prefs.getBoolean("readerMode", d.readerMode),
            userAgent = prefs.getString("userAgent", d.userAgent)!!,
            autoFill = prefs.getBoolean("autoFill", d.autoFill),
        )
    }

    /**
     * Apply a partial update. Unknown keys are rejected before anything is written,
     * so a bad MCP call cannot half-apply a patch.
     * @return the changed keys
     */
    fun update(patch: Map<String, Any?>): Pair<BrowserSettings, List<String>> {
        val unknown = patch.keys - BrowserSettings.KEYS.toSet()
        require(unknown.isEmpty()) {
            "unknown setting(s): ${unknown.joinToString()}; valid keys: ${BrowserSettings.KEYS.joinToString()}"
        }
        val editor = prefs.edit()
        val changed = mutableListOf<String>()
        patch.forEach { (key, raw) ->
            when (key) {
                "searchEngine" -> {
                    val v = raw as? String ?: throw IllegalArgumentException("searchEngine must be a string")
                    require(BrowserSettings.ENGINES.contains(v)) {
                        "searchEngine must be one of ${BrowserSettings.ENGINES.joinToString()}"
                    }
                    editor.putString(key, v)
                }
                "customSearchUrl" -> editor.putString(key, requireUrlTemplate(raw))
                "homePage" -> editor.putString(key, requireString(raw, key))
                "userAgent" -> editor.putString(key, requireString(raw, key))
                "textZoom" -> {
                    val v = (raw as? Number)?.toInt()
                        ?: throw IllegalArgumentException("textZoom must be an integer")
                    require(v in 50..200) { "textZoom must be between 50 and 200" }
                    editor.putInt(key, v)
                }
                "javascript", "images", "desktopMode", "nightMode", "nightModeFollowSystem",
                "adblock", "doNotTrack", "saveHistory", "incognito", "readerMode", "autoFill",
                -> editor.putBoolean(key, requireBool(raw, key))
                else -> throw IllegalArgumentException("unsupported key $key")
            }
            changed += key
        }
        editor.apply()
        value = load()
        listeners?.invoke()
        return value to changed
    }

    fun reset() {
        prefs.edit { clear() }
        value = load()
        listeners?.invoke()
    }

    private fun requireString(raw: Any?, key: String): String =
        raw as? String ?: throw IllegalArgumentException("$key must be a string")

    private fun requireBool(raw: Any?, key: String): Boolean =
        raw as? Boolean ?: throw IllegalArgumentException("$key must be a boolean")

    private fun requireUrlTemplate(raw: Any?): String {
        val v = requireString(raw, "customSearchUrl")
        require(v.contains("%s")) { "customSearchUrl must contain a %s placeholder" }
        return v
    }
}
