package com.webmcp.browser.mcp.handlers

import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolFailure
import com.webmcp.browser.mcp.ToolHandler
import com.webmcp.browser.mcp.ToolResult
import org.json.JSONObject

/** Address bar behaviour. */
object NavigationHandlers {

    fun all(): Map<String, ToolHandler> = mapOf(
        "navigate" to ToolHandler { args, ctx -> navigate(args, ctx) },
        "back" to ToolHandler { _, ctx -> back(ctx) },
        "forward" to ToolHandler { _, ctx -> forward(ctx) },
        "reload" to ToolHandler { args, ctx -> reload(args, ctx) },
        "stop_loading" to ToolHandler { _, ctx -> stop(ctx) },
        "go_home" to ToolHandler { _, ctx -> home(ctx) },
    )

    private fun navigate(args: JSONObject, ctx: ToolContext): JSONObject {
        val input = args.optString("url")
        if (input.isBlank()) throw ToolFailure("url is empty")
        val timeout = args.optInt("timeoutMs", 15000).toLong()
        val target = ctx.resolve(input)
        val tab = ctx.onMain {
            val current = ctx.tabs.active()
            if (current != null) {
                current.loadResolved(target)
                current
            } else {
                ctx.tabs.open(target, background = false, incognito = ctx.settings.value.incognito)
            }
        }
        val settled = ctx.awaitLoad(timeout)
        val state = ctx.onMain { tab.stateJson() }
        state.put("requestedUrl", input)
        state.put("resolvedUrl", target)
        state.put("settled", settled)
        if (tab.lastError.isNotBlank()) {
            state.put("summary", "failed to load $target: ${tab.lastError}")
            return ToolResult.fail("failed to load $target: ${tab.lastError}", state)
        }
        state.put("summary", "at ${tab.url} (${tab.title.ifBlank { "untitled" }})")
        return ToolResult.ok(state.toString(), state)
    }

    private fun back(ctx: ToolContext): JSONObject {
        val tab = ctx.activeTab() ?: return ToolResult.noPage()
        val moved = ctx.onMain { ctx.tabs.back() }
        if (!moved) return ToolResult.fail("no back history for ${tab.url}")
        ctx.awaitLoad(3000)
        val state = ctx.onMain { tab.stateJson() }
        state.put("summary", "went back to ${tab.url}")
        return ToolResult.ok(state.toString(), state)
    }

    private fun forward(ctx: ToolContext): JSONObject {
        val tab = ctx.activeTab() ?: return ToolResult.noPage()
        val moved = ctx.onMain { ctx.tabs.forward() }
        if (!moved) return ToolResult.fail("no forward history for ${tab.url}")
        ctx.awaitLoad(3000)
        val state = ctx.onMain { tab.stateJson() }
        state.put("summary", "went forward to ${tab.url}")
        return ToolResult.ok(state.toString(), state)
    }

    private fun reload(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = ctx.activeTab() ?: return ToolResult.noPage()
        val bypass = args.optBoolean("bypassCache", false)
        ctx.onMain { ctx.tabs.reload(bypass) }
        val settled = ctx.awaitLoad(15000)
        val state = ctx.onMain { tab.stateJson() }
        state.put("bypassCache", bypass)
        state.put("settled", settled)
        state.put("summary", "reloaded ${tab.url}")
        return ToolResult.ok(state.toString(), state)
    }

    private fun stop(ctx: ToolContext): JSONObject {
        val tab = ctx.activeTab() ?: return ToolResult.noPage()
        ctx.onMain { ctx.tabs.stop() }
        val state = ctx.onMain { tab.stateJson() }
        state.put("summary", "stopped loading")
        return ToolResult.ok(state.toString(), state)
    }

    private fun home(ctx: ToolContext): JSONObject {
        val home = ctx.settings.value.homePage.ifBlank { "about:blank" }
        val tab = ctx.onMain { ctx.tabs.home() }
        ctx.awaitLoad(8000)
        val state = ctx.onMain { tab.stateJson() }
        state.put("homePage", home)
        state.put("summary", "went home to $home")
        return ToolResult.ok(state.toString(), state)
    }
}
