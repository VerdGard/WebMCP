package com.webmcp.browser.browser

import org.json.JSONObject

/**
 * Maps what the user types in the omnibox to a real URL.
 *
 * Rules, in order: explicit scheme, `about:`/`data:`/`javascript:`, an IP or
 * localhost, a host with a dot and a plausible TLD, otherwise a search. Kept pure
 * so it is unit-testable without Android.
 */
object UrlResolver {

    /**
     * Schemes we pass through untouched.
     *
     * A loose "anything:before-a-colon" test is wrong for a URL bar: it treats
     * `example.com:8443` and `localhost:8931` as scheme `example.com` / `localhost`
     * and hands the WebView a URL it cannot load. Only real schemes count.
     */
    private val KNOWN_SCHEMES = setOf(
        "http", "https", "ftp", "ftps", "file", "about", "data", "blob",
        "chrome", "view-source", "ws", "wss", "mailto", "tel", "sms", "intent",
        "content", "magnet", "market", "javascript",
    )
    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d+)?(/.*)?$""")

    /** `host[:port][/path]` where host has at least one dot. */
    private val HOST_LIKE =
        Regex("""^([a-zA-Z0-9\u4e00-\u9fa5-]+(?:\.[a-zA-Z0-9\u4e00-\u9fa5-]+)+)(?::(\d+))?(/.*)?$""")

    /** @param input raw omnibox text
     *  @param searchTemplate template with `%s`
     */
    fun resolve(input: String, searchTemplate: String): String {
        val text = input.trim()
        if (text.isEmpty()) return "about:blank"

        val scheme = text.substringBefore(':', "").lowercase()
        if (text.contains(':') && scheme in KNOWN_SCHEMES) {
            return when (scheme) {
                // Never let a typed URL smuggle a script into the address bar.
                "javascript" -> "about:blank"
                else -> text
            }
        }
        if (text.startsWith("//")) return "https:$text"
        if (IPV4.matches(text)) return "http://$text"
        if (text.equals("localhost", true) || text.startsWith("localhost:", true)) {
            return "http://$text"
        }
        val hostMatch = HOST_LIKE.matchEntire(text)
        if (hostMatch != null) {
            // A dotted name whose last label is a plausible TLD is a host, matching
            // what every mainstream mobile browser does. We do not keep an allow-list
            // of TLDs: new ones appear constantly and a stale list silently turns
            // real sites into searches.
            val tld = hostMatch.groupValues[1].substringAfterLast('.')
            if (tld.length >= 2 && tld.all { it.isLetter() }) return "https://$text"
        }
        // A single word with no dot is almost always a search, even if it looks
        // like a hostname.
        return searchTemplate.replace("%s", encodeQuery(text))
    }

    /**
     * Percent-encodes a search query. Deliberately not `Uri.encode`: that is an
     * Android API, and this function must stay pure so it is unit-testable.
     */
    internal fun encodeQuery(text: String): String =
        java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** Host shown in the omnibox, falling back to the full url. */
    fun displayHost(url: String): String {
        if (!isSearchable(url)) return url
        val withoutScheme = url.substringAfter("://")
        val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return authority.ifBlank { url }
    }

    fun isSearchable(url: String): Boolean =
        url.startsWith("http://", true) || url.startsWith("https://", true)

    /** True when both urls share scheme, host and port. */
    fun sameOrigin(a: String, b: String): Boolean {
        fun originParts(url: String): Triple<String, String, String> {
            val scheme = url.substringBefore("://", "").lowercase()
            val rest = url.substringAfter("://", "")
            val authority = rest.substringBefore('/')
            val host = authority.substringBefore(':').lowercase()
            val port = if (authority.contains(':')) authority.substringAfter(':') else ""
            return Triple(scheme, host, port)
        }
        return originParts(a) == originParts(b)
    }

    fun toJson(url: String): JSONObject = JSONObject().apply {
        put("url", url)
        put("host", displayHost(url))
        put("searchable", isSearchable(url))
    }
}
