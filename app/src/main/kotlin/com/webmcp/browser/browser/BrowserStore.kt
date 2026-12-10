package com.webmcp.browser.browser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * History, bookmarks and download records.
 *
 * One SQLite database, three tables, all access on a single background executor:
 * the MCP host thread must never block the UI, and SQLite here is small enough
 * that a pool would only add contention.
 */
class BrowserStore(context: Context) {

    private val helper = Helper(context.applicationContext)

    /**
     * Bookmarked urls, cached in memory.
     *
     * The toolbar asks "is this page bookmarked?" on every navigation, on the main
     * thread; a SQLite round trip per page load is wasted work for a set that only
     * changes on explicit bookmark actions.
     */
    @Volatile
    private var bookmarked: Set<String> = emptySet()
    private var bookmarkIndexLoaded = false
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "webmcp-store").apply { isDaemon = true }
    }

    // ------------------------------------------------------------------ history

    fun recordHistory(url: String, title: String) {
        if (url.isBlank() || url.startsWith("about:") || url.startsWith("data:")) return
        io.execute {
            val db = helper.writableDatabase
            val now = System.currentTimeMillis()
            db.beginTransaction()
            try {
                val cv = ContentValues().apply {
                    put("url", url)
                    put("title", title)
                    put("visited_at", now)
                }
                db.insertWithOnConflict("history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun updateHistoryTitle(url: String, title: String) {
        if (title.isBlank()) return
        io.execute {
            val cv = ContentValues().apply { put("title", title) }
            helper.writableDatabase.update("history", cv, "url = ?", arrayOf(url))
        }
    }

    /** Synchronous: called from the MCP host thread which is already off the UI. */
    fun queryHistory(query: String, limit: Int): JSONArray {
        val out = JSONArray()
        val like = "%${query.replace("%", "\\%").replace("_", "\\_")}%"
        helper.readableDatabase.rawQuery(
            """
            SELECT url, title, visited_at FROM history
            WHERE url LIKE ? ESCAPE '\' OR title LIKE ? ESCAPE '\'
            ORDER BY visited_at DESC LIMIT ?
            """.trimIndent(),
            arrayOf(like, like, limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.put(
                    JSONObject().apply {
                        put("url", c.getString(0))
                        put("title", c.getString(1) ?: "")
                        put("visitedAt", c.getLong(2))
                    },
                )
            }
        }
        return out
    }

    fun deleteHistory(range: String): Int {
        val now = System.currentTimeMillis()
        val cutoff = when (range) {
            "hour" -> now - 3_600_000L
            "day" -> now - 86_400_000L
            "week" -> now - 7 * 86_400_000L
            "month" -> now - 30 * 86_400_000L
            else -> 0L
        }
        val db = helper.writableDatabase
        return if (cutoff == 0L) {
            db.delete("history", null, null)
        } else {
            db.delete("history", "visited_at >= ?", arrayOf(cutoff.toString()))
        }
    }

    fun historySuggestions(prefix: String, limit: Int): List<String> {
        if (prefix.isBlank()) return emptyList()
        val out = mutableListOf<String>()
        helper.readableDatabase.rawQuery(
            "SELECT url, title FROM history WHERE url LIKE ? OR title LIKE ? " +
                "ORDER BY visited_at DESC LIMIT ?",
            arrayOf("%$prefix%", "%$prefix%", limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val title = c.getString(1).orEmpty()
                out += if (title.isNotBlank()) "$title — ${c.getString(0)}" else c.getString(0)
            }
        }
        return out
    }

    // ---------------------------------------------------------------- bookmarks

    fun addBookmark(url: String, title: String, folder: String): Long {
        val cv = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("folder", folder)
            put("created_at", System.currentTimeMillis())
        }
        val id = helper.writableDatabase.insertWithOnConflict(
            "bookmarks", null, cv, SQLiteDatabase.CONFLICT_REPLACE,
        )
        refreshBookmarkIndex()
        return id
    }

    private fun refreshBookmarkIndex() {
        val urls = mutableSetOf<String>()
        helper.readableDatabase.rawQuery("SELECT url FROM bookmarks", null).use { c ->
            while (c.moveToNext()) c.getString(0)?.let(urls::add)
        }
        bookmarked = urls
        bookmarkIndexLoaded = true
    }

    fun bookmarks(): JSONArray {
        val out = JSONArray()
        helper.readableDatabase.rawQuery(
            "SELECT id, url, title, folder, created_at FROM bookmarks ORDER BY created_at DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out.put(
                    JSONObject().apply {
                        put("id", c.getLong(0))
                        put("url", c.getString(1))
                        put("title", c.getString(2) ?: "")
                        put("folder", c.getString(3) ?: "")
                        put("createdAt", c.getLong(4))
                    },
                )
            }
        }
        return out
    }

    fun isBookmarked(url: String): Boolean {
        if (!bookmarkIndexLoaded) refreshBookmarkIndex()
        return bookmarked.contains(url)
    }

    /** Delete by id or url; returns rows removed. */
    fun removeBookmark(id: Long?, url: String?): Int {
        val removed = when {
            id != null -> helper.writableDatabase.delete("bookmarks", "id = ?", arrayOf(id.toString()))
            !url.isNullOrBlank() -> helper.writableDatabase.delete("bookmarks", "url = ?", arrayOf(url))
            else -> 0
        }
        if (removed > 0) refreshBookmarkIndex()
        return removed
    }

    // ---------------------------------------------------------------- downloads

    fun addDownload(url: String, path: String, name: String, mime: String) {
        io.execute {
            val cv = ContentValues().apply {
                put("url", url)
                put("path", path)
                put("name", name)
                put("mime", mime)
                put("created_at", System.currentTimeMillis())
            }
            helper.writableDatabase.insert("downloads", null, cv)
        }
    }

    fun downloads(): JSONArray {
        val out = JSONArray()
        helper.readableDatabase.rawQuery(
            "SELECT id, url, path, name, mime, created_at FROM downloads ORDER BY created_at DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out.put(
                    JSONObject().apply {
                        put("id", c.getLong(0))
                        put("url", c.getString(1))
                        put("path", c.getString(2))
                        put("name", c.getString(3))
                        put("mime", c.getString(4))
                        put("createdAt", c.getLong(5))
                    },
                )
            }
        }
        return out
    }

    fun close() {
        io.shutdown()
        helper.close()
    }

    private class Helper(context: Context) :
        SQLiteOpenHelper(context, "webmcp.db", null, 1) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE history (
                    url TEXT PRIMARY KEY,
                    title TEXT,
                    visited_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_history_time ON history(visited_at DESC)")
            db.execSQL(
                """
                CREATE TABLE bookmarks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    url TEXT NOT NULL UNIQUE,
                    title TEXT,
                    folder TEXT,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE downloads (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    url TEXT NOT NULL,
                    path TEXT NOT NULL,
                    name TEXT NOT NULL,
                    mime TEXT,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
