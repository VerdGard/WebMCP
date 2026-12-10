package com.webmcp.browser.mcp.handlers

import com.webmcp.browser.browser.BrowserTab
import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolFailure
import com.webmcp.browser.mcp.ToolHandler
import com.webmcp.browser.mcp.ToolResult
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Reading the page: state, text, links, snapshot, screenshots, find. */
object ContentHandlers {

    fun all(): Map<String, ToolHandler> = mapOf(
        "get_state" to ToolHandler { _, ctx -> state(ctx) },
        "get_text" to ToolHandler { args, ctx -> text(args, ctx) },
        "get_links" to ToolHandler { args, ctx -> links(args, ctx) },
        "snapshot" to ToolHandler { args, ctx -> snapshot(args, ctx) },
        "screenshot" to ToolHandler { args, ctx -> screenshot(args, ctx) },
        "find_in_page" to ToolHandler { args, ctx -> find(args, ctx) },
    )

    private fun pageTab(ctx: ToolContext): BrowserTab =
        ctx.activeTab() ?: throw ToolFailure("no active page; call navigate first")

    private fun state(ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val page = tab.callAgent("state", timeoutMs = 4000)
        if (page.has("error")) {
            // A page with no agent (about:blank, chrome error) still has valid state.
            val fallback = ctx.onMain { tab.stateJson() }
            fallback.put("agent", false)
            fallback.put("note", page.optString("error"))
            fallback.put("summary", "${tab.url} — ${tab.title.ifBlank { "untitled" }}")
            return ToolResult.ok(fallback.toString(), fallback)
        }
        val merged = JSONObject()
        merged.put("tabId", tab.id)
        merged.put("url", page.optString("url", tab.url))
        merged.put("title", page.optString("title", tab.title))
        merged.put("loading", tab.isLoading)
        merged.put("error", tab.lastError)
        merged.put("readyState", page.optString("readyState"))
        merged.put("scrollY", page.optInt("scrollY"))
        merged.put("docHeight", page.optInt("docHeight"))
        merged.put("viewportHeight", page.optInt("viewportHeight"))
        merged.put("images", page.optInt("images"))
        merged.put("links", page.optInt("links"))
        merged.put("forms", page.optInt("hasForms"))
        merged.put("selection", page.optString("selection"))
        merged.put("textZoom", ctx.settings.value.textZoom)
        merged.put("incognito", tab.incognito)
        val depth = if (tab.canGoBack()) "history available" else "first page"
        merged.put(
            "summary",
            "${merged.optString("url")} — ${merged.optString("title").ifBlank { "untitled" }} " +
                "(${if (merged.optBoolean("loading")) "loading" else "loaded"}, $depth)",
        )
        return ToolResult.ok(merged.toString(), merged)
    }

    private fun text(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val format = args.optString("format", "text")
        val maxChars = args.optInt("maxChars", 20000)
        val agentArgs = JSONObject().apply {
            put("maxChars", maxChars)
            args.optString("ref").takeIf { it.isNotBlank() }?.let { put("ref", it) }
        }
        val fn = when (format) {
            "html" -> "html"
            "markdown" -> "markdown"
            else -> "text"
        }
        val payload = tab.callAgent(fn, agentArgs, timeoutMs = 10000)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)

        val body = when (format) {
            "html" -> payload.optString("html")
            "markdown" -> payload.optString("markdown")
            else -> payload.optString("text")
        }
        val structured = JSONObject().apply {
            put("url", payload.optString("url", tab.url))
            put("title", payload.optString("title", tab.title))
            put("format", format)
            put("length", payload.optInt("length", body.length))
            put("truncated", payload.optBoolean("truncated"))
            put("content", body)
            put(
                "summary",
                "${payload.optInt("length", body.length)} chars of $format from " +
                    payload.optString("url", tab.url) + if (payload.optBoolean("truncated")) " (truncated)" else "",
            )
        }
        // The text itself is the useful content for the model, not the summary.
        return ToolResult.ok(body.ifBlank { "(empty page)" }, structured)
    }

    private fun links(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val agentArgs = JSONObject().apply {
            put("limit", args.optInt("limit", 100))
            put("sameOriginOnly", args.optBoolean("sameOriginOnly", false))
        }
        val payload = tab.callAgent("links", agentArgs)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)
        val list = payload.optJSONArray("links") ?: JSONArray()
        val text = buildString {
            append("${list.length()} link(s)\n")
            for (i in 0 until list.length()) {
                val l = list.getJSONObject(i)
                append("[${l.optString("ref")}] ${l.optString("text").ifBlank { "(no text)" }} -> ")
                append(l.optString("href"))
                append("\n")
            }
        }
        payload.put("summary", "${list.length()} link(s)")
        return ToolResult.ok(text.trim(), payload)
    }

    private fun snapshot(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val agentArgs = JSONObject().apply {
            put("maxNodes", args.optInt("maxNodes", 400))
            put("includeText", args.optBoolean("includeText", true))
        }
        val payload = tab.callAgent("snapshot", agentArgs, timeoutMs = 12000)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)
        val nodes = payload.optJSONArray("nodes") ?: JSONArray()
        if (nodes.length() == 0) {
            return ToolResult.ok(
                "no interactive elements on ${payload.optString("url", tab.url)}; " +
                    "the page may still be loading or is mostly static text",
                payload,
            )
        }
        val text = renderSnapshot(payload)
        payload.put("summary", "${nodes.length()} interactive element(s) on ${payload.optString("url")}")
        return ToolResult.ok(text, payload)
    }

    /** Renders the snapshot as the indented outline models are told to expect. */
    private fun renderSnapshot(payload: JSONObject): String = buildString {
        append("page: ").append(payload.optString("title").ifBlank { "untitled" }).append("\n")
        append("url: ").append(payload.optString("url")).append("\n")
        val viewport = payload.optJSONObject("viewport")
        if (viewport != null) {
            append("viewport: ").append(viewport.optInt("width")).append("x")
                .append(viewport.optInt("height"))
                .append(", scrollY ").append(viewport.optInt("scrollY"))
                .append(" of ").append(viewport.optInt("docHeight")).append("\n")
        }
        val nodes = payload.optJSONArray("nodes") ?: JSONArray()
        append("elements (").append(nodes.length()).append("):\n")
        for (i in 0 until nodes.length()) {
            val n = nodes.getJSONObject(i)
            append("  [").append(n.optString("ref")).append("] ")
            append(n.optString("role"))
            if (n.optBoolean("disabled")) append(" (disabled)")
            append(" \"").append(n.optString("name").take(100)).append("\"")
            n.optString("href").takeIf { it.isNotBlank() }?.let { append(" href=").append(it) }
            n.optString("inputType").takeIf { it.isNotBlank() }?.let { append(" type=").append(it) }
            if (n.has("checked")) append(" checked=").append(n.optBoolean("checked"))
            n.optString("value").takeIf { it.isNotBlank() && !n.has("options") }
                ?.let { append(" value=\"").append(it.take(60)).append("\"") }
            val options = n.optJSONArray("options")
            if (options != null && options.length() > 0) {
                append(" options=[")
                for (o in 0 until minOf(options.length(), 12)) {
                    val opt = options.getJSONObject(o)
                    if (o > 0) append(", ")
                    append(opt.optString("value"))
                    if (opt.optBoolean("selected")) append(" (selected)")
                }
                append("]")
            }
            append("\n")
        }
        val outline = payload.optJSONArray("outline")
        if (outline != null && outline.length() > 0) {
            append("text outline:\n")
            append(outline.optString(0).take(1500))
            append("\n")
        }
        if (payload.optBoolean("truncated")) {
            append("(truncated at maxNodes; raise maxNodes for more)\n")
        }
    }

    private fun screenshot(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val fullPage = args.optBoolean("fullPage", false)
        val bitmap = tab.capturePng(fullPage)
            ?: return ToolResult.fail("could not capture the WebView (timed out)")
        val png = tab.pngBase64(bitmap)
        val dir = ctx.storageDir("screenshots")
        val name = "shot-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date()) + ".png"
        val file = File(dir, name)
        try {
            FileOutputStream(file).use { out ->
                out.write(Base64.decode(png, Base64.DEFAULT))
            }
        } catch (t: Throwable) {
            bitmap.recycle()
            return ToolResult.fail("could not write ${file.absolutePath}: ${t.message}")
        }
        val structured = JSONObject().apply {
            put("path", file.absolutePath)
            put("width", bitmap.width)
            put("height", bitmap.height)
            put("bytes", file.length())
            put("fullPage", fullPage)
            put("url", tab.url)
            put("summary", "saved ${file.name} (${bitmap.width}x${bitmap.height})")
        }
        bitmap.recycle()
        return ToolResult.withImage(ToolResult.ok(structured.toString(), structured), png)
    }

    private fun find(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = pageTab(ctx)
        val agentArgs = JSONObject().apply {
            put("text", args.optString("text"))
            put("caseSensitive", args.optBoolean("caseSensitive", false))
        }
        val payload = tab.callAgent("find", agentArgs)
        if (payload.has("error")) return ToolResult.fail(payload.optString("error"), payload)
        val matches = payload.optInt("matches")
        val structured = JSONObject().apply {
            put("text", args.optString("text"))
            put("matches", matches)
            put("url", tab.url)
            put(
                "summary",
                if (matches == 0) {
                    "no matches for \"${args.optString("text")}\""
                } else {
                    "$matches match(es) for \"${args.optString("text")}\", first one scrolled into view"
                },
            )
        }
        return ToolResult.ok(structured.toString(), structured)
    }
}
