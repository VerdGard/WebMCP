package com.webmcp.browser.mcp.handlers

import com.webmcp.browser.browser.BrowserTab
import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolFailure
import com.webmcp.browser.mcp.ToolHandler
import com.webmcp.browser.mcp.ToolResult
import org.json.JSONObject

/** Acting on the page: the tools that make the browser usable as a tool. */
object InteractionHandlers {

    fun all(): Map<String, ToolHandler> = mapOf(
        "click" to ToolHandler { args, ctx -> click(args, ctx) },
        "type_text" to ToolHandler { args, ctx -> typeText(args, ctx) },
        "select_option" to ToolHandler { args, ctx -> selectOption(args, ctx) },
        "press_key" to ToolHandler { args, ctx -> pressKey(args, ctx) },
        "scroll" to ToolHandler { args, ctx -> scroll(args, ctx) },
        "execute_js" to ToolHandler { args, ctx -> executeJs(args, ctx) },
        "wait_for" to ToolHandler { args, ctx -> waitFor(args, ctx) },
    )

    private fun pageTab(ctx: ToolContext): BrowserTab =
        ctx.activeTab() ?: throw ToolFailure("no active page; call navigate first")

    private fun targetArgs(args: JSONObject): JSONObject = JSONObject().apply {
        args.optString("ref").takeIf { it.isNotBlank() }?.let { put("ref", it) }
        args.optString("selector").takeIf { it.isNotBlank() }?.let { put("selector", it) }
    }

    private fun requireTarget(args: JSONObject) {
        if (args.optString("ref").isBlank() && args.optString("selector").isBlank()) {
            throw ToolFailure("pass either ref (from snapshot) or selector")
        }
    }

    private fun click(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val agentArgs = targetArgs(args)
        if (args.has("x")) agentArgs.put("x", args.optInt("x"))
        if (args.has("y")) agentArgs.put("y", args.optInt("y"))
        if (!agentArgs.has("ref") && !agentArgs.has("selector") && !agentArgs.has("x")) {
            throw ToolFailure("pass ref, selector, or x/y coordinates")
        }
        val before = tab.url
        val payload = tab.callAgent("click", agentArgs, timeoutMs = 8000)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)

        val waitMs = args.optInt("waitMs", 300).toLong()
        Thread.sleep(waitMs)
        ctx.awaitLoad(5000)
        val tabState = ctx.onMain { tab.stateJson() }
        val structured = JSONObject().apply {
            put("clicked", true)
            put("target", payload.optJSONObject("target") ?: JSONObject())
            put("beforeUrl", before)
            put("afterUrl", tabState.optString("url"))
            put("navigated", before != tabState.optString("url"))
            put("title", tabState.optString("title"))
            put(
                "summary",
                "clicked " + (payload.optJSONObject("target")?.optString("name")?.take(60) ?: "element") +
                    if (before != tabState.optString("url")) " -> ${tabState.optString("url")}" else "",
            )
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun typeText(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        requireTarget(args)
        val agentArgs = targetArgs(args).apply {
            put("text", args.optString("text"))
            put("clear", args.optBoolean("clear", true))
            put("submit", args.optBoolean("submit", false))
        }
        val payload = tab.callAgent("typeText", agentArgs, timeoutMs = 8000)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)
        if (args.optBoolean("submit", false)) ctx.awaitLoad(5000)
        val structured = JSONObject().apply {
            put("typed", payload.optInt("length"))
            put("target", payload.optJSONObject("target") ?: JSONObject())
            put("submitted", args.optBoolean("submit", false))
            put("url", tab.url)
            put("summary", "typed ${payload.optInt("length")} chars into " +
                (payload.optJSONObject("target")?.optString("name")?.take(40) ?: "field"))
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun selectOption(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        requireTarget(args)
        val values = args.optJSONArray("values") ?: throw ToolFailure("values must be a non-empty array")
        if (values.length() == 0) throw ToolFailure("values must not be empty")
        val agentArgs = targetArgs(args).apply { put("values", values) }
        val payload = tab.callAgent("selectOption", agentArgs, timeoutMs = 8000)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)
        val selected = payload.optJSONArray("selected")
        val structured = JSONObject().apply {
            put("selected", selected ?: values)
            put("target", payload.optJSONObject("target") ?: JSONObject())
            put("summary", "selected ${selected?.length() ?: 0} option(s)")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun pressKey(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val agentArgs = JSONObject().put("key", args.optString("key", "Enter"))
        val payload = tab.callAgent("pressKey", agentArgs, timeoutMs = 6000)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)
        ctx.awaitLoad(2000)
        val structured = JSONObject().apply {
            put("key", args.optString("key", "Enter"))
            put("target", payload.optJSONObject("target") ?: JSONObject())
            put("summary", "pressed ${args.optString("key", "Enter")}")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun scroll(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val agentArgs = JSONObject().apply {
            put("direction", args.optString("direction", "down"))
            if (args.has("amount")) put("amount", args.optInt("amount"))
            args.optString("ref").takeIf { it.isNotBlank() }?.let { put("ref", it) }
        }
        val payload = tab.callAgent("scroll", agentArgs, timeoutMs = 6000)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)
        payload.put(
            "summary",
            "scrolled ${args.optString("direction", "down")} to y=${payload.optJSONObject("after")?.optInt("y") ?: 0}",
        )
        return ToolResult.ok(payload.toString(), payload)
    }

    private fun executeJs(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        if (!ctx.settings.value.javascript) return ToolResult.requiresJs()
        val script = args.optString("script")
        if (script.isBlank()) throw ToolFailure("script is empty")
        val timeout = args.optInt("timeoutMs", 10000).toLong()
        val payload = tab.executeJs(script, timeout)
        if (payload.has("error") && !payload.has("value")) {
            return ToolResult.fail(payload.optString("error"), payload)
        }
        val result = payload.opt("value")
        val text = when (result) {
            null, JSONObject.NULL -> "null"
            is String -> result
            else -> result.toString()
        }
        val structured = JSONObject().apply {
            put("result", result ?: JSONObject.NULL)
            put("url", tab.url)
            put("summary", "evaluated ${script.length} chars: ${text.take(80)}")
        }
        return ToolResult.ok(text, structured)
    }

    private fun waitFor(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val condition = args.optString("condition", "load")
        val value = args.optString("value")
        val timeout = args.optInt("timeoutMs", 10000).toLong()
        val started = System.currentTimeMillis()
        val deadline = started + timeout

        val met: Boolean = when (condition) {
            "timeout" -> {
                Thread.sleep(timeout)
                true
            }
            "load" -> ctx.awaitLoad(timeout)
            "idle" -> waitForIdle(tab, deadline)
            "selector" -> {
                if (value.isBlank()) throw ToolFailure("selector condition needs a value")
                pollUntil(deadline) {
                    tab.evaluateJson("!!document.querySelector(${JSONObject.quote(value)})", 1500)
                        .optBoolean("value", false)
                }
            }
            "text" -> {
                if (value.isBlank()) throw ToolFailure("text condition needs a value")
                pollUntil(deadline) {
                    tab.evaluateJson(
                        "document.body ? document.body.innerText.includes(${JSONObject.quote(value)}) : false",
                        1500,
                    ).optBoolean("value", false)
                }
            }
            else -> throw ToolFailure("condition must be selector, text, load, idle or timeout")
        }

        val elapsed = System.currentTimeMillis() - started
        val structured = JSONObject().apply {
            put("condition", condition)
            put("value", value)
            put("met", met)
            put("elapsedMs", elapsed)
            put("url", tab.url)
            put(
                "summary",
                if (met) "$condition satisfied after ${elapsed}ms" else "$condition not satisfied within ${timeout}ms",
            )
        }
        return if (met) ToolResult.ok(structured.toString(), structured) else ToolResult.fail(
            "$condition not satisfied within ${timeout}ms", structured,
        )
    }

    private fun waitForIdle(tab: BrowserTab, deadline: Long): Boolean {
        // "Idle" here means: load finished and the DOM stopped growing.
        if (!pollUntil(deadline) { !tab.isLoading }) return false
        var lastSize = -1
        while (System.currentTimeMillis() < deadline) {
            val size = tab.evaluateJson(
                "document.documentElement ? document.documentElement.getElementsByTagName('*').length : 0",
                1500,
            ).optInt("value", -1)
            if (size >= 0 && size == lastSize) return true
            lastSize = size
            Thread.sleep(250)
        }
        return false
    }

    private inline fun pollUntil(deadline: Long, check: () -> Boolean): Boolean {
        while (System.currentTimeMillis() < deadline) {
            if (check()) return true
            Thread.sleep(150)
        }
        return false
    }
}
