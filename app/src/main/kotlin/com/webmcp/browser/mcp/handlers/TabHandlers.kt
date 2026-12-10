package com.webmcp.browser.mcp.handlers

import com.webmcp.browser.browser.BrowserTab
import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolFailure
import com.webmcp.browser.mcp.ToolHandler
import com.webmcp.browser.mcp.ToolResult
import org.json.JSONArray
import org.json.JSONObject

/** Tab lifecycle: the same operations as the tab switcher UI. */
object TabHandlers {

    fun all(): Map<String, ToolHandler> = mapOf(
        "tabs_list" to ToolHandler { _, ctx -> list(ctx) },
        "tab_open" to ToolHandler { args, ctx -> open(args, ctx) },
        "tab_close" to ToolHandler { args, ctx -> close(args, ctx) },
        "tab_select" to ToolHandler { args, ctx -> select(args, ctx) },
        "tab_move" to ToolHandler { args, ctx -> move(args, ctx) },
        "tab_duplicate" to ToolHandler { args, ctx -> duplicate(args, ctx) },
    )

    private fun list(ctx: ToolContext): JSONObject = ctx.onMain {
        val arr = ctx.tabs.tabsJson()
        val text = buildString {
            append("${arr.length()} tab(s)")
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                append("\n")
                append(if (t.optBoolean("active")) "* " else "  ")
                append("[${t.getInt("tabId")}] ")
                append(t.optString("title").ifBlank { "(untitled)" })
                append(" — ")
                append(t.optString("url"))
            }
        }
        val structured = JSONObject().apply {
            put("activeTabId", ctx.tabs.activeId())
            put("tabs", arr)
            put("summary", text)
        }
        ToolResult.ok(text, structured)
    }

    private fun open(args: JSONObject, ctx: ToolContext): JSONObject {
        val raw = args.optString("url").ifBlank { "about:blank" }
        val background = args.optBoolean("background", false)
        val incognito = args.optBoolean("incognito", ctx.settings.value.incognito)
        val url = if (raw == "about:blank") raw else ctx.resolve(raw)
        val tab = ctx.openTab(url, background, incognito)
        ctx.awaitLoad(1500)
        val structured = ctx.onMain { tab.stateJson() }
        structured.put("summary", "opened tab ${tab.id} at ${tab.url}")
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun close(args: JSONObject, ctx: ToolContext): JSONObject {
        if (!args.has("tabId")) {
            val closed = ctx.onMain {
                val count = ctx.tabs.all().size
                ctx.tabs.closeAll()
                count
            }
            return ToolResult.ok(
                JSONObject().apply {
                    put("closed", closed)
                    put("summary", "closed $closed tab(s)")
                },
            )
        }
        val id = args.optInt("tabId")
        val ok = ctx.onMain { ctx.tabs.close(id) }
        if (!ok) throw ToolFailure("no tab with id $id")
        return ToolResult.ok(
            JSONObject().apply {
                put("closed", 1)
                put("tabId", id)
                put("summary", "closed tab $id")
            },
        )
    }

    private fun select(args: JSONObject, ctx: ToolContext): JSONObject {
        val id = args.optInt("tabId")
        val ok = ctx.onMain { ctx.tabs.switchTo(id) }
        if (!ok) throw ToolFailure("no tab with id $id")
        val tab = ctx.requireTab(id)
        val structured = ctx.onMain { tab.stateJson() }
        structured.put("summary", "switched to tab $id")
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun move(args: JSONObject, ctx: ToolContext): JSONObject {
        val id = args.optInt("tabId")
        val index = args.optInt("index")
        val ok = ctx.onMain { ctx.tabs.move(id, index) }
        if (!ok) throw ToolFailure("no tab with id $id")
        return ToolResult.ok(
            JSONObject().apply {
                put("tabId", id)
                put("index", index)
                put("summary", "moved tab $id to index $index")
            },
        )
    }

    private fun duplicate(args: JSONObject, ctx: ToolContext): JSONObject {
        val source = if (args.has("tabId")) ctx.requireTab(args.optInt("tabId")) else ctx.activeTab()
            ?: throw ToolFailure("no active tab")
        val copy = ctx.onMain { ctx.tabs.duplicate(source.id) }
            ?: throw ToolFailure("cannot duplicate tab ${source.id}")
        ctx.awaitLoad(1200)
        val structured = ctx.onMain { copy.stateJson() }
        structured.put("sourceTabId", source.id)
        structured.put("summary", "duplicated tab ${source.id} as ${copy.id}")
        return ToolResult.ok(structured.toString(), structured)
    }

    /** Small helper shared with navigation handlers. */
    internal fun tabSummary(tab: BrowserTab): JSONObject = tab.stateJson()

    internal fun arrayOfTabs(ctx: ToolContext): JSONArray = ctx.onMain { ctx.tabs.tabsJson() }
}
