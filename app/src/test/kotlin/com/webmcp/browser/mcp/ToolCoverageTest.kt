package com.webmcp.browser.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the one invariant that spans the language boundary: the Kotlin dispatch
 * table covers exactly the Rust catalog.
 *
 * The asset is parsed with a regex rather than `org.json` on purpose. In local unit
 * tests `org.json` is an unstubbed Android class that returns nulls, so a JSONObject
 * based test passes on a device and fails in CI for the wrong reason. The catalog is
 * a flat, generated array of objects, so a targeted parse is both sufficient and
 * honest about what it checks.
 */
class ToolCoverageTest {

    private fun assetText(): String {
        val candidates = listOf(
            File("src/main/assets/mcp/tools.json"),
            File("app/src/main/assets/mcp/tools.json"),
        )
        val asset = candidates.firstOrNull { it.exists() }
            ?: error("tools.json not found; looked in ${candidates.map { it.absolutePath }}")
        return asset.readText()
    }

    /** `"name": "..."` entries that belong to tool objects, in file order. */
    private fun catalogNames(): List<String> {
        val text = assetText()
        // Each tool object starts with `"name"`, followed by `"title"`, `"description"`
        // and `"inputSchema"`. Requiring the next key to be `title` avoids matching
        // nested "name" fields inside annotations.
        val pattern = Regex(""""name"\s*:\s*"([a-z_]+)"\s*,\s*"title"""")
        return pattern.findAll(text).map { it.groupValues[1] }.toList()
    }

    private fun registryNames(): Set<String> =
        ToolRegistry { error("ui_screen is not exercised in unit tests") }.names()

    @Test
    fun `catalog is non-empty`() {
        assertTrue("catalog parsed no tools", catalogNames().isNotEmpty())
    }

    @Test
    fun `every catalog tool has an implementation`() {
        val missing = catalogNames().toSet() - registryNames()
        assertTrue("tools in catalog but not implemented: $missing", missing.isEmpty())
    }

    @Test
    fun `no implementation is missing from the catalog`() {
        val extra = registryNames() - catalogNames().toSet()
        assertTrue("implemented but not in catalog: $extra", extra.isEmpty())
    }

    @Test
    fun `tool names are unique`() {
        val names = catalogNames()
        assertEquals("duplicate tool names in catalog", names.size, names.toSet().size)
    }

    /**
     * One JSON object per tool, extracted by brace matching.
     *
     * Keys are alphabetically sorted by the generator, so `inputSchema` can precede
     * `name`, and an empty `"properties": {}` sits inside the schema. Neither key
     * order nor `lastIndexOf('{')` can be used to find a tool's bounds, so the
     * objects are walked with a depth counter from the start of the tools array.
     */
    private fun toolBlocks(): List<String> {
        val text = assetText()
        val arrayStart = text.indexOf("\"tools\": [")
        assertTrue("catalog has no tools array", arrayStart >= 0)

        val blocks = mutableListOf<String>()
        // The walk starts inside the array, so the array itself is depth 1 and a tool
        // object opens at depth 2. Starting at 0 would treat the whole array as one
        // object and yield a single block.
        var depth = 1
        var objectStart = -1
        var inString = false
        var escaped = false
        for (i in arrayStart until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 1) objectStart = i
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 1) {
                        // Closing a tool object.
                        if (objectStart >= 0) {
                            blocks += text.substring(objectStart, i + 1)
                            objectStart = -1
                        }
                    } else if (depth == 0) {
                        // Closing the tools array.
                        return blocks
                    }
                }
            }
        }
        return blocks
    }

    @Test
    fun `every tool declares a description and an object input schema`() {
        val blocks = toolBlocks()
        assertEquals("expected one object per catalog tool", catalogNames().size, blocks.size)
        blocks.forEach { block ->
            val name = Regex(""""name"\s*:\s*"([a-z_]+)"""").find(block)?.groupValues?.get(1) ?: "<unnamed>"
            assertTrue("$name has no description", block.contains("\"description\""))
            assertTrue("$name has no inputSchema", block.contains("\"inputSchema\""))
            assertTrue(
                "$name inputSchema is not an object schema: $block",
                Regex("\"type\"\\s*:\\s*\"object\"").containsMatchIn(block),
            )
        }
    }
}
