package com.webmcp.browser.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Omnibox rules. Behaviour here is user-visible on every keystroke, so it is tested. */
class UrlResolverTest {

    private val search = "https://duckduckgo.com/?q=%s"

    @Test
    fun `absolute https url is kept`() {
        assertEquals(
            "https://example.com/path?q=1",
            UrlResolver.resolve("https://example.com/path?q=1", search),
        )
    }

    @Test
    fun `http url is kept as typed`() {
        assertEquals("http://example.com", UrlResolver.resolve("http://example.com", search))
    }

    @Test
    fun `bare host with known tld gets https`() {
        assertEquals("https://example.com", UrlResolver.resolve("example.com", search))
    }

    @Test
    fun `host with path keeps path`() {
        assertEquals("https://example.com/a/b", UrlResolver.resolve("example.com/a/b", search))
    }

    @Test
    fun `host with port keeps port`() {
        // Regression: a colon used to be read as a scheme separator, so this became
        // scheme "example.com" and never loaded.
        assertEquals("https://example.com:8443", UrlResolver.resolve("example.com:8443", search))
    }

    @Test
    fun `ipv4 uses http`() {
        assertEquals("http://192.168.1.1", UrlResolver.resolve("192.168.1.1", search))
        assertEquals("http://127.0.0.1:8080/x", UrlResolver.resolve("127.0.0.1:8080/x", search))
    }

    @Test
    fun `localhost uses http`() {
        assertEquals("http://localhost", UrlResolver.resolve("localhost", search))
        assertEquals("http://localhost:8931/mcp", UrlResolver.resolve("localhost:8931/mcp", search))
    }

    @Test
    fun `unknown scheme is not passed through`() {
        assertEquals("about:blank", UrlResolver.resolve("javascript:alert(1)", search))
        val out = UrlResolver.resolve("notascheme:whatever", search)
        assertTrue(out, out.contains("q="))
    }

    @Test
    fun `single word becomes a search`() {
        assertEquals(
            "https://duckduckgo.com/?q=android",
            UrlResolver.resolve("android", search),
        )
    }

    @Test
    fun `sentence becomes an encoded search`() {
        val out = UrlResolver.resolve("rust mcp browser", search)
        assertTrue(out, out.startsWith("https://duckduckgo.com/?q=rust%20mcp%20browser"))
    }

    @Test
    fun `non-ascii query is percent encoded`() {
        val out = UrlResolver.resolve("浏览器", search)
        assertTrue(out, out.contains("%E6%B5%8F%E8%A7%88%E5%99%A8"))
    }

    @Test
    fun `about and data urls pass through`() {
        assertEquals("about:blank", UrlResolver.resolve("about:blank", search))
        assertEquals("data:text/plain,hi", UrlResolver.resolve("data:text/plain,hi", search))
    }

    @Test
    fun `dotted name with a long alphabetic tld is a host`() {
        // New TLDs appear constantly; a dotted name with an alphabetic last label is
        // treated as a host rather than a search.
        assertEquals("https://foo.notarealtld", UrlResolver.resolve("foo.notarealtld", search))
    }

    @Test
    fun `dotted words with a numeric tail are a search`() {
        val out = UrlResolver.resolve("version 2.0", search)
        assertTrue(out, out.contains("q=version"))
    }

    @Test
    fun `empty input is about blank`() {
        assertEquals("about:blank", UrlResolver.resolve("   ", search))
    }

    @Test
    fun `custom template is honoured`() {
        assertEquals(
            "https://www.google.com/search?q=cats",
            UrlResolver.resolve("cats", "https://www.google.com/search?q=%s"),
        )
    }

    @Test
    fun `display host strips scheme and path`() {
        assertEquals("example.com", UrlResolver.displayHost("https://example.com/a/b?c=d"))
        assertEquals("example.com:8443", UrlResolver.displayHost("https://example.com:8443/a"))
        assertEquals("about:blank", UrlResolver.displayHost("about:blank"))
    }

    @Test
    fun `searchable only for http and https`() {
        assertTrue(UrlResolver.isSearchable("https://example.com"))
        assertTrue(UrlResolver.isSearchable("HTTP://example.com"))
        assertFalse(UrlResolver.isSearchable("about:blank"))
        assertFalse(UrlResolver.isSearchable("file:///sdcard/x.html"))
    }

    @Test
    fun `same origin compares scheme host and port`() {
        assertTrue(UrlResolver.sameOrigin("https://a.com/x", "https://a.com/y"))
        assertFalse(UrlResolver.sameOrigin("https://a.com/x", "http://a.com/x"))
        assertFalse(UrlResolver.sameOrigin("https://a.com/x", "https://b.com/x"))
        assertFalse(UrlResolver.sameOrigin("https://a.com/x", "https://a.com:8443/x"))
    }
}
