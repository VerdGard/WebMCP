package com.webmcp.browser.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the one invariant that spans the language boundary: the Kotlin dispatch
 * table covers exactly the Rust catalog.
 *
 * The test reads the same `tools.json` asset that ships in the APK, so a tool added
 * to `core/src/registry.rs` without a Kotlin handler fails here instead of at
 * runtime as "no implementation in this build".
 */
class ToolCoverageTest {

    private fun catalogNames(): Set<String> {
        // Unit tests run with the module directory as the working directory.
        val asset = File("src/main/assets/mcp/tools.json")
        assertTrue("tools.json missing at ${asset.absolutePath}", asset.exists())
        val doc = JSONObject(asset.readText())
        val tools = doc.getJSONArray("tools")
        return (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }.toSet()
    }

    private fun registryNames(): Set<String> =
        ToolRegistry { JSONObject() }.names()

    @Test
    fun `every catalog tool has an implementation`() {
        val missing = catalogNames() - registryNames()
        assertTrue("tools in catalog but not implemented: $missing", missing.isEmpty())
    }

    @Test
    fun `no implementation is missing from the catalog`() {
        val extra = registryNames() - catalogNames()
        assertTrue("implemented but not in catalog: $extra", extra.isEmpty())
    }

    @Test
    fun `catalog entries carry the fields MCP clients require`() {
        val doc = JSONObject(File("src/main/assets/mcp/tools.json").readText())
        val tools = doc.getJSONArray("tools")
        for (i in 0 until tools.length()) {
            val t = tools.getJSONObject(i)
            assertTrue("name missing", t.has("name"))
            assertTrue("description missing on ${t.getString("name")}", t.optString("description").isNotBlank())
            assertEquals(
                "inputSchema must be an object schema on ${t.getString("name")}",
                "object",
                t.getJSONObject("inputSchema").getString("type"),
            )
        }
    }

    @Test
    fun `tool names are unique`() {
        val names = catalogNames().toList()
        assertEquals("duplicate tool names in catalog", names.size, names.toSet().size)
    }
}
