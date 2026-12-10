package com.webmcp.browser.mcp.handlers

import com.webmcp.browser.browser.BrowserSettings
import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolFailure
import com.webmcp.browser.mcp.ToolHandler
import com.webmcp.browser.mcp.ToolResult
import org.json.JSONObject

/** Browser settings and feature toggles. */
object SettingsHandlers {

    fun all(): Map<String, ToolHandler> = mapOf(
        "settings_get" to ToolHandler { args, ctx -> get(args, ctx) },
        "settings_set" to ToolHandler { args, ctx -> set(args, ctx) },
        "toggle_feature" to ToolHandler { args, ctx -> toggle(args, ctx) },
    )

    private fun get(args: JSONObject, ctx: ToolContext): JSONObject {
        val all = ctx.settings.value.toJson()
        val name = args.optString("name")
        if (name.isNotBlank()) {
            if (!all.has(name)) {
                throw ToolFailure("unknown setting \"$name\"; valid keys: ${BrowserSettings.KEYS.joinToString()}")
            }
            val structured = JSONObject().apply {
                put("name", name)
                put("value", all.opt(name))
                put("summary", "$name = ${all.opt(name)}")
            }
            return ToolResult.ok(structured.toString(), structured)
        }
        val structured = JSONObject().apply {
            put("settings", all)
            put("summary", "settings: ${BrowserSettings.KEYS.size} keys")
        }
        return ToolResult.ok(all.toString(2), structured)
    }

    private fun set(args: JSONObject, ctx: ToolContext): JSONObject {
        val patch = args.optJSONObject("patch") ?: throw ToolFailure("patch must be an object")
        if (patch.length() == 0) throw ToolFailure("patch is empty")
        val map = mutableMapOf<String, Any?>()
        patch.keys().forEach { key -> map[key] = patch.opt(key) }
        val (updated, changed) = try {
            ctx.settings.update(map)
        } catch (e: IllegalArgumentException) {
            throw ToolFailure(e.message ?: "invalid settings patch")
        }
        ctx.onMain { ctx.tabs.applySettings() }
        val structured = JSONObject().apply {
            put("changed", changed.joinToString(", "))
            put("settings", updated.toJson())
            put("summary", "updated ${changed.size} setting(s): ${changed.joinToString()}")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private val FEATURES = mapOf(
        "desktopMode" to "desktopMode",
        "javascript" to "javascript",
        "images" to "images",
        "nightMode" to "nightMode",
        "adblock" to "adblock",
        "readerMode" to "readerMode",
        "autoFill" to "autoFill",
        "incognito" to "incognito",
    )

    private fun toggle(args: JSONObject, ctx: ToolContext): JSONObject {
        val feature = args.optString("feature")
        if (!FEATURES.containsKey(feature)) {
            throw ToolFailure("feature must be one of ${FEATURES.keys.joinToString()}")
        }
        val current = ctx.settings.value.toJson().optBoolean(feature)
        val (updated, _) = ctx.settings.update(mapOf(feature to !current))
        ctx.onMain {
            if (feature == "incognito") {
                ctx.tabs.setIncognito(!current)
            } else {
                ctx.tabs.applySettings()
            }
        }
        val structured = JSONObject().apply {
            put("feature", feature)
            put("previous", current)
            put("value", !current)
            put("settings", updated.toJson())
            put("summary", "$feature is now ${if (!current) "on" else "off"}")
        }
        return ToolResult.ok(structured.toString(), structured)
    }
}
