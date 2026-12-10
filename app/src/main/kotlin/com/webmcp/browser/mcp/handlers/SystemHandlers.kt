package com.webmcp.browser.mcp.handlers

import com.webmcp.browser.browser.UrlResolver
import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolFailure
import com.webmcp.browser.mcp.ToolHandler
import com.webmcp.browser.mcp.ToolResult
import org.json.JSONObject

/** Sharing, external handoff and self-introspection. */
object SystemHandlers {

    fun all(uiScreen: () -> JSONObject): Map<String, ToolHandler> = mapOf(
        "share" to ToolHandler { args, ctx -> share(args, ctx) },
        "open_external" to ToolHandler { args, ctx -> openExternal(args, ctx) },
        "server_status" to ToolHandler { _, ctx -> serverStatus(ctx) },
        "ui_screen" to ToolHandler { _, _ -> uiScreen() },
    )

    private fun share(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = ctx.activeTab()
        val url = args.optString("url").ifBlank { tab?.url.orEmpty() }
        val text = args.optString("text").ifBlank {
            tab?.title?.ifBlank { url } ?: throw ToolFailure("nothing to share")
        }
        if (url.isBlank() && text.isBlank()) throw ToolFailure("nothing to share")
        ctx.share(text, url.takeIf { it.isNotBlank() })
        val structured = JSONObject().apply {
            put("text", text)
            put("url", url)
            put("summary", "opened share sheet")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun openExternal(args: JSONObject, ctx: ToolContext): JSONObject {
        val url = args.optString("url")
        if (url.isBlank()) throw ToolFailure("url is required")
        if (!UrlResolver.isSearchable(url) && !url.contains(":")) {
            throw ToolFailure("url must be absolute, e.g. https://example.com")
        }
        runCatching { ctx.openExternal(url) }.onFailure {
            throw ToolFailure("no app can open $url: ${it.message}")
        }
        val structured = JSONObject().apply {
            put("url", url)
            put("summary", "handed $url to the system")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun serverStatus(ctx: ToolContext): JSONObject {
        // server_status reports protocol state; the MCP core owns it so the numbers
        // come from the same place /health reads.
        val status = ctx.serverStatus()
        return ToolResult.ok(status.toString(2), status)
    }
}
