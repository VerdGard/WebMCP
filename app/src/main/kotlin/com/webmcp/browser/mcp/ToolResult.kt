package com.webmcp.browser.mcp

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builders for MCP `CallToolResult` payloads.
 *
 * Every tool returns one of these, always through `ok`/`fail`, so the JSON shape
 * the model sees is identical everywhere: a text summary for humans, plus
 * `structuredContent` for machines.
 */
object ToolResult {

    fun ok(text: String, structured: JSONObject = JSONObject()): JSONObject {
        val content = JSONArray().put(
            JSONObject().apply {
                put("type", "text")
                put("text", text.ifBlank { "ok" })
            },
        )
        // An image result is added by callers via `withImage`; this keeps the
        // common case one line.
        return JSONObject().apply {
            put("content", content)
            put("structuredContent", structured)
            put("isError", false)
        }
    }

    fun ok(structured: JSONObject): JSONObject {
        val summary = structured.optString("summary").ifBlank { structured.toString() }
        return ok(summary, structured)
    }

    fun fail(message: String, structured: JSONObject = JSONObject()): JSONObject {
        return JSONObject().apply {
            put("content", JSONArray().put(JSONObject().apply {
                put("type", "text")
                put("text", message)
            }))
            if (structured.length() > 0) put("structuredContent", structured)
            put("isError", true)
        }
    }

    /** Attach a PNG to an existing result, as MCP image content. */
    fun withImage(result: JSONObject, base64Png: String): JSONObject {
        result.getJSONArray("content").put(
            JSONObject().apply {
                put("type", "image")
                put("data", base64Png)
                put("mimeType", "image/png")
            },
        )
        return result
    }

    /** Standard "no active page" failure text, shared by page tools. */
    fun noPage(): JSONObject = fail("no active page; call navigate or tab_open first")

    fun requiresJs(): JSONObject =
        fail("JavaScript is disabled in settings; enable it with settings_set {\"javascript\": true}")
}
