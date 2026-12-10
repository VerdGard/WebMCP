package com.webmcp.browser.mcp.handlers

import android.webkit.CookieManager
import com.webmcp.browser.browser.UrlResolver
import com.webmcp.browser.mcp.ToolContext
import com.webmcp.browser.mcp.ToolFailure
import com.webmcp.browser.mcp.ToolHandler
import com.webmcp.browser.mcp.ToolResult
import org.json.JSONArray
import org.json.JSONObject

/** History, bookmarks, downloads, cookies and clearing data. */
object StorageHandlers {

    fun all(): Map<String, ToolHandler> = mapOf(
        "history_list" to ToolHandler { args, ctx -> historyList(args, ctx) },
        "history_clear" to ToolHandler { args, ctx -> historyClear(args, ctx) },
        "bookmarks_list" to ToolHandler { _, ctx -> bookmarksList(ctx) },
        "bookmark_add" to ToolHandler { args, ctx -> bookmarkAdd(args, ctx) },
        "bookmark_remove" to ToolHandler { args, ctx -> bookmarkRemove(args, ctx) },
        "downloads_list" to ToolHandler { _, ctx -> downloadsList(ctx) },
        "download" to ToolHandler { args, ctx -> download(args, ctx) },
        "cookies" to ToolHandler { args, ctx -> cookies(args, ctx) },
        "clear_data" to ToolHandler { args, ctx -> clearData(args, ctx) },
    )

    private fun historyList(args: JSONObject, ctx: ToolContext): JSONObject {
        val query = args.optString("query")
        val limit = args.optInt("limit", 50)
        val entries = ctx.store.queryHistory(query, limit)
        val text = buildString {
            append("${entries.length()} history entr${if (entries.length() == 1) "y" else "ies"}")
            if (query.isNotBlank()) append(" matching \"$query\"")
            append("\n")
            for (i in 0 until entries.length()) {
                val e = entries.getJSONObject(i)
                append("- ").append(e.optString("title").ifBlank { "(untitled)" })
                append(" — ").append(e.optString("url")).append("\n")
            }
        }
        val structured = JSONObject().apply {
            put("query", query)
            put("count", entries.length())
            put("entries", entries)
            put("summary", "${entries.length()} history entries")
        }
        return ToolResult.ok(text.trim(), structured)
    }

    private fun historyClear(args: JSONObject, ctx: ToolContext): JSONObject {
        val range = args.optString("range", "all")
        if (range !in setOf("all", "hour", "day", "week", "month")) {
            throw ToolFailure("range must be all, hour, day, week or month")
        }
        val removed = ctx.store.deleteHistory(range)
        val structured = JSONObject().apply {
            put("range", range)
            put("removed", removed)
            put("summary", "removed $removed history entries ($range)")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun bookmarksList(ctx: ToolContext): JSONObject {
        val arr = ctx.store.bookmarks()
        val text = buildString {
            append("${arr.length()} bookmark(s)\n")
            for (i in 0 until arr.length()) {
                val b = arr.getJSONObject(i)
                append("- [${b.optLong("id")}] ").append(b.optString("title").ifBlank { "(untitled)" })
                append(" — ").append(b.optString("url"))
                if (b.optString("folder").isNotBlank()) append(" (").append(b.optString("folder")).append(")")
                append("\n")
            }
        }
        val structured = JSONObject().apply {
            put("count", arr.length())
            put("bookmarks", arr)
            put("summary", "${arr.length()} bookmark(s)")
        }
        return ToolResult.ok(text.trim(), structured)
    }

    private fun bookmarkAdd(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = ctx.activeTab()
        val url = args.optString("url").ifBlank { tab?.url ?: throw ToolFailure("no url given and no active page") }
        val title = args.optString("title").ifBlank { tab?.title.orEmpty().ifBlank { url } }
        val folder = args.optString("folder")
        val id = ctx.store.addBookmark(url, title, folder)
        val structured = JSONObject().apply {
            put("id", id)
            put("url", url)
            put("title", title)
            put("folder", folder)
            put("summary", "bookmarked \"$title\"")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun bookmarkRemove(args: JSONObject, ctx: ToolContext): JSONObject {
        val id = if (args.has("id")) args.optLong("id") else null
        val url = args.optString("url").takeIf { it.isNotBlank() }
        if (id == null && url == null) throw ToolFailure("pass id or url")
        val removed = ctx.store.removeBookmark(id, url)
        if (removed == 0) throw ToolFailure("no bookmark matched")
        val structured = JSONObject().apply {
            put("removed", removed)
            put("summary", "removed $removed bookmark(s)")
        }
        return ToolResult.ok(structured.toString(), structured)
    }

    private fun downloadsList(ctx: ToolContext): JSONObject {
        val arr = ctx.store.downloads()
        val text = buildString {
            append("${arr.length()} download(s)\n")
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                append("- ").append(d.optString("name")).append(" — ").append(d.optString("path")).append("\n")
            }
        }
        val structured = JSONObject().apply {
            put("count", arr.length())
            put("downloads", arr)
            put("summary", "${arr.length()} download(s)")
        }
        return ToolResult.ok(text.trim(), structured)
    }

    private fun download(args: JSONObject, ctx: ToolContext): JSONObject {
        val tab = ctx.activeTab()
        val url = args.optString("url").ifBlank { tab?.url ?: throw ToolFailure("pass url or open a page first") }
        if (!UrlResolver.isSearchable(url)) throw ToolFailure("only http(s) urls can be downloaded")
        val filename = args.optString("filename").takeIf { it.isNotBlank() }
        val cookie = tab?.cookiesFor(url)?.takeIf { it.isNotBlank() }
        val info = ctx.downloads.enqueue(url, filename, cookie)
        ctx.store.addDownload(url, info.optString("location"), info.optString("filename"), info.optString("mime"))
        info.put("summary", "downloading ${info.optString("filename")} to ${info.optString("location")}")
        return ToolResult.ok(info.toString(), info)
    }

    private fun cookies(args: JSONObject, ctx: ToolContext): JSONObject {
        val action = args.optString("action")
        val tab = ctx.activeTab()
        val url = args.optString("url").ifBlank { tab?.url ?: throw ToolFailure("pass url or open a page first") }
        return when (action) {
            "list" -> {
                val raw = tab?.cookiesFor(url) ?: runCatching {
                    CookieManager.getInstance().getCookie(url)
                }.getOrNull().orEmpty()
                val list = JSONArray()
                raw.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { pair ->
                    val name = pair.substringBefore('=')
                    val value = pair.substringAfter('=')
                    list.put(JSONObject().put("name", name).put("value", value))
                }
                val structured = JSONObject().apply {
                    put("url", url)
                    put("count", list.length())
                    put("cookies", list)
                    put("summary", "${list.length()} cookie(s) for $url")
                }
                ToolResult.ok("${list.length()} cookie(s) for $url", structured)
            }
            "set" -> {
                val name = args.optString("name").ifBlank { throw ToolFailure("name is required for set") }
                val value = args.optString("value")
                val cookie = "$name=$value; path=/"
                if (tab != null) tab.setCookie(url, cookie) else CookieManager.getInstance().setCookie(url, cookie)
                val structured = JSONObject().apply {
                    put("url", url)
                    put("name", name)
                    put("summary", "set cookie $name")
                }
                ToolResult.ok(structured.toString(), structured)
            }
            "clear" -> {
                val name = args.optString("name")
                val expiry = "Thu, 01 Jan 1970 00:00:00 GMT"
                ctx.onMain {
                    if (tab == null) {
                        // No tab: still able to expire one cookie for the url.
                        if (name.isNotBlank()) {
                            CookieManager.getInstance().setCookie(url, "$name=; path=/; expires=$expiry")
                            CookieManager.getInstance().flush()
                        }
                    } else if (name.isBlank()) {
                        tab.clearAllCookies()
                    } else {
                        // A cookie with an expiry in the past is the standard delete.
                        tab.setCookie(url, "$name=; path=/; expires=$expiry")
                    }
                }
                val structured = JSONObject().apply {
                    put("url", url)
                    put("name", name)
                    put("cleared", true)
                    put("summary", if (name.isBlank()) "cleared cookies" else "cleared cookie $name")
                }
                ToolResult.ok(structured.toString(), structured)
            }
            else -> throw ToolFailure("action must be list, set or clear")
        }
    }

    private fun clearData(args: JSONObject, ctx: ToolContext): JSONObject {
        val targets = args.optJSONArray("targets") ?: throw ToolFailure("targets is required")
        val names = (0 until targets.length()).map { targets.getString(it) }
        val known = setOf("cache", "cookies", "history", "formdata", "localstorage", "webview")
        val unknown = names - known
        if (unknown.isNotEmpty()) throw ToolFailure("unknown target(s): ${unknown.joinToString()}")
        if (names.isEmpty()) throw ToolFailure("targets must not be empty")

        val tab = ctx.activeTab()
        val done = mutableListOf<String>()

        // WebView clear* methods and CookieManager are main-thread constrained;
        // the localStorage wipe is a page evaluation and must NOT run inside that
        // block, because it waits on a callback only the main thread can deliver.
        if (tab != null) {
            ctx.onMain {
                if (names.contains("cache")) {
                    tab.webView.clearCache(true)
                    done += "cache"
                }
                if (names.contains("cookies")) {
                    tab.clearAllCookies()
                    done += "cookies"
                }
                if (names.contains("formdata")) {
                    tab.webView.clearFormData()
                    done += "formdata"
                }
                if (names.contains("webview")) {
                    tab.webView.clearHistory()
                    done += "webview"
                }
            }
            if (names.contains("localstorage")) {
                val result = tab.evaluateJson(
                    "try{localStorage.clear();sessionStorage.clear();'ok'}catch(e){'blocked'}",
                    3000,
                )
                done += if (result.optString("error").isBlank()) "localstorage" else "localstorage (blocked by page)"
            }
        } else if (names.any { it != "history" }) {
            throw ToolFailure("no active page; only history can be cleared without one")
        }

        if (names.contains("history")) {
            val removed = ctx.store.deleteHistory("all")
            done += "history ($removed entries)"
        }

        val structured = JSONObject().apply {
            put("cleared", JSONArray(done))
            put("summary", "cleared: ${done.joinToString()}")
        }
        return ToolResult.ok(structured.toString(), structured)
    }
}
