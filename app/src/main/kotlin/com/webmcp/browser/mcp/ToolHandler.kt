package com.webmcp.browser.mcp

import org.json.JSONObject

/**
 * One tool implementation.
 *
 * Handlers run on the MCP host thread ([ToolHost]'s dispatch loop), never on the
 * UI thread, so they may block while marshalling into the WebView. They must not
 * throw: any exception is caught and turned into an error result, because a
 * crash here would take down the whole browser process.
 */
fun interface ToolHandler {
    /**
     * @param args validated against the tool's inputSchema (see Rust `validate.rs`)
     * @param ctx everything the handler may touch
     */
    fun run(args: JSONObject, ctx: ToolContext): JSONObject

    companion object {
        /** Convenience for tools that take no arguments. */
        fun noArgs(block: (ToolContext) -> JSONObject): ToolHandler =
            ToolHandler { _, ctx -> block(ctx) }
    }
}
