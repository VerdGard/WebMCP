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

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d+)?(/.*)?$""")
    private val HOST_LIKE = Regex("""^[a-zA-Z0-9\u4e00-\u9fa5-]+(\.[a-zA-Z0-9\u4e00-\u9fa5-]+)+(:\d+)?(/.*)?$""")
    private val KNOWN_TLD = Regex(
        """\.(com|org|net|edu|gov|io|dev|app|ai|co|me|cn|uk|de|jp|fr|ru|br|in|it|nl|se|no|fi|""".trimIndent() +
            """info|biz|xyz|top|site|online|tech|store|cloud|page|blog|news|wiki|tv|cc|gg|to|""".trimIndent() +
            """so|sh|fm|am|ly|link|live|pro|space|website|club|shop|art|design|media|social|""".trimIndent() +
            """mobi|name|travel|asia|kr|tw|hk|sg|au|ca|mx|es|pt|pl|tr|ua|ir|il|za|ng|ke|""".trimIndent() +
            """local|test|example|onion)(:\d+)?(/.*)?$""".trimIndent(),
        RegexOption.IGNORE_CASE,
    )

    /** @param input raw omnibox text
     *  @param searchTemplate template with `%s`
     */
    fun resolve(input: String, searchTemplate: String): String {
        val text = input.trim()
        if (text.isEmpty()) return "about:blank"

        if (SCHEME.containsMatchIn(text)) {
            return when {
                text.startsWith("javascript:", ignoreCase = true) -> "about:blank"
                text.startsWith("file:", ignoreCase = true) -> text
                else -> text
            }
        }
        if (text.startsWith("//")) return "https:$text"
        if (IPV4.matches(text)) return "http://$text"
        if (text.equals("localhost", true) || text.startsWith("localhost:", true)) {
            return "http://$text"
        }
        if (HOST_LIKE.matches(text) && KNOWN_TLD.containsMatchIn(text)) {
            return "https://$text"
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
