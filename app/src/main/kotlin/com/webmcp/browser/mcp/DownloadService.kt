package com.webmcp.browser.mcp

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import org.json.JSONObject

/**
 * File downloads.
 *
 * Delegates to the platform [DownloadManager]: it already handles redirects,
 * cookies, notification UI, the public Downloads folder and the scoped-storage
 * rules on every supported API level. Re-implementing that with `HttpURLConnection`
 * would be a lot of code for a worse result.
 */
class DownloadService(private val context: Context) {

    private val manager: DownloadManager =
        context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /**
     * @param url absolute url
     * @param filename target name inside the public Downloads folder; guessed from the URL when blank
     * @param cookie optional cookie header value
     */
    fun enqueue(url: String, filename: String?, cookie: String?, mimeHint: String? = null): JSONObject {
        val name = filename?.takeIf { it.isNotBlank() } ?: guessName(url)
        val mime = mimeHint
            ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

        val request = DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(name)
            setDescription(url)
            setMimeType(mime)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            if (!cookie.isNullOrBlank()) addRequestHeader("Cookie", cookie)
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
        }
        val id = manager.enqueue(request)
        return JSONObject().apply {
            put("id", id)
            put("filename", name)
            put("mime", mime)
            put("location", "Downloads/$name")
            put("url", url)
        }
    }

    /** Human-readable status for one queued download. */
    fun status(id: Long): JSONObject? {
        manager.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return null
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            val bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return JSONObject().apply {
                put("id", id)
                put("status", statusLabel(status))
                put("reason", reason)
                put("bytes", bytes)
                put("total", total)
            }
        }
        return null
    }

    fun cookiesFor(url: String): String =
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()

    private fun statusLabel(status: Int): String = when (status) {
        DownloadManager.STATUS_PENDING -> "pending"
        DownloadManager.STATUS_RUNNING -> "running"
        DownloadManager.STATUS_PAUSED -> "paused"
        DownloadManager.STATUS_SUCCESSFUL -> "successful"
        DownloadManager.STATUS_FAILED -> "failed"
        else -> "unknown"
    }

    private fun guessName(url: String): String {
        val path = Uri.parse(url).lastPathSegment?.takeIf { it.isNotBlank() } ?: "download"
        return path.substringAfterLast('/').ifBlank { "download" }
    }
}
