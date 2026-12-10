package com.webmcp.browser.mcp

import com.webmcp.browser.mcp.handlers.ContentHandlers
import com.webmcp.browser.mcp.handlers.InteractionHandlers
import com.webmcp.browser.mcp.handlers.NavigationHandlers
import com.webmcp.browser.mcp.handlers.SettingsHandlers
import com.webmcp.browser.mcp.handlers.StorageHandlers
import com.webmcp.browser.mcp.handlers.SystemHandlers
import com.webmcp.browser.mcp.handlers.TabHandlers
import org.json.JSONObject

/**
 * The dispatch table: MCP tool name -> Kotlin implementation.
 *
 * Must cover exactly the names in the Rust catalog (`assets/mcp/tools.json`), no
 * more and no less; `ToolCoverageTest` reads both sides and fails otherwise. The
 * catalog is the contract, this is the behaviour.
 */
class ToolRegistry(
    private val uiScreen: () -> JSONObject,
) {

    private val handlers: Map<String, ToolHandler> = buildMap {
        putAll(TabHandlers.all())
        putAll(NavigationHandlers.all())
        putAll(ContentHandlers.all())
        putAll(InteractionHandlers.all())
        putAll(StorageHandlers.all())
        putAll(SettingsHandlers.all())
        putAll(SystemHandlers.all(uiScreen))
    }

    fun names(): Set<String> = handlers.keys

    fun handler(tool: String): ToolHandler? = handlers[tool]

    /**
     * Run one tool. Never throws: expected failures become `isError` results and
     * unexpected ones become a result with the exception message, because a tool
     * crash must not kill the browser process.
     */
    fun execute(tool: String, args: JSONObject, ctx: ToolContext): JSONObject {
        val handler = handlers[tool]
            ?: return ToolResult.fail("tool \"$tool\" has no implementation in this build")
        return try {
            handler.run(args, ctx)
        } catch (f: ToolFailure) {
            ToolResult.fail(f.message ?: "tool failed")
        } catch (t: Throwable) {
            ToolResult.fail("${t.javaClass.simpleName}: ${t.message ?: "unexpected failure"}")
        }
    }
}
