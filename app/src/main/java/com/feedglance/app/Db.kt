package com.feedglance.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Everything Feed Glance keeps: the feeds you follow and their stories. Stays on the phone. */
class Db private constructor(context: Context) : SQLiteOpenHelper(context, "feedglance.db", null, 1) {

    companion object {
        @Volatile private var instance: Db? = null
        fun get(context: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(context.applicationContext).also { instance = it }
        }
        const val DAY = 86_400_000L
        const val UNFILED = ""
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE feeds (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            url TEXT NOT NULL UNIQUE,
            title TEXT NOT NULL,
            site_url TEXT,
            folder TEXT NOT NULL DEFAULT '',
            added_at INTEGER NOT NULL DEFAULT 0,
            last_fetch INTEGER NOT NULL DEFAULT 0,
            last_error TEXT,
            etag TEXT,
            last_modified TEXT,
            mark_read_after INTEGER NOT NULL DEFAULT -1)""")
        db.execSQL("""CREATE TABLE stories (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            feed_id INTEGER NOT NULL,
            guid TEXT NOT NULL,
            url TEXT,
            title TEXT NOT NULL,
            author TEXT,
            summary TEXT,
            content TEXT,
            image_url TEXT,
            video_url TEXT,
            published INTEGER NOT NULL,
            fetched_at INTEGER NOT NULL,
            read INTEGER NOT NULL DEFAULT 0,
            saved INTEGER NOT NULL DEFAULT 0,
            read_at INTEGER NOT NULL DEFAULT 0,
            hidden INTEGER NOT NULL DEFAULT 0,
            full_content TEXT,
            UNIQUE(feed_id, guid))""")
        db.execSQL("CREATE INDEX stories_published ON stories(published)")
        db.execSQL("CREATE INDEX stories_feed_read ON stories(feed_id, read)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ---- Feeds ----

    private fun Cursor.str(name: String): String? = getColumnIndex(name).let { if (it < 0 || isNull(it)) null else getString(it) }
    private fun Cursor.long(name: String): Long = getColumnIndex(name).let { if (it < 0 || isNull(it)) 0L else getLong(it) }
    private fun Cursor.int(name: String): Int = getColumnIndex(name).let { if (it < 0 || isNull(it)) 0 else getInt(it) }

    private fun Cursor.toFeed() = Feed(
        id = long("id"), url = str("url") ?: "", title = str("title") ?: "", siteUrl = str("site_url"),
        folder = str("folder") ?: UNFILED, addedAt = long("added_at"), lastFetch = long("last_fetch"),
        lastError = str("last_error"), markReadAfter = int("mark_read_after"),
        unread = int("unread"), newest = long("newest"))

    private val feedQuery = """SELECT f.*,
        (SELECT COUNT(*) FROM stories s WHERE s.feed_id = f.id AND s.read = 0 AND s.hidden = 0) AS unread,
        (SELECT MAX(published) FROM stories s WHERE s.feed_id = f.id) AS newest
        FROM feeds f"""

    fun feeds(): List<Feed> = readableDatabase.rawQuery("$feedQuery ORDER BY f.folder COLLATE NOCASE, f.title COLLATE NOCASE", null).use { c ->
        buildList { while (c.moveToNext()) add(c.toFeed()) }
    }

    fun feed(id: Long): Feed? = readableDatabase.rawQuery("$feedQuery WHERE f.id = ?", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) c.toFeed() else null
    }

    fun feedIdByUrl(url: String): Long? = readableDatabase.rawQuery("SELECT id FROM feeds WHERE url = ?", arrayOf(url)).use { c ->
        if (c.moveToFirst()) c.getLong(0) else null
    }

    fun feedUrls(): Set<String> = readableDatabase.rawQuery("SELECT url FROM feeds", null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }

    fun folders(): List<String> = readableDatabase.rawQuery("SELECT DISTINCT folder FROM feeds WHERE folder != '' ORDER BY folder COLLATE NOCASE", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    /** Adds a feed, or returns the one you already follow at that address. */
    fun addFeed(url: String, title: String, siteUrl: String?, folder: String = UNFILED): Long {
        feedIdByUrl(url)?.let { return it }
        val v = ContentValues().apply {
            put("url", url); put("title", title.ifBlank { url }); put("site_url", siteUrl)
            put("folder", folder); put("added_at", System.currentTimeMillis())
        }
        val id = writableDatabase.insertWithOnConflict("feeds", null, v, SQLiteDatabase.CONFLICT_IGNORE)
        return if (id > 0) id else feedIdByUrl(url) ?: -1
    }

    fun fetchInfo(id: Long): Pair<String?, String?> = readableDatabase.rawQuery("SELECT etag, last_modified FROM feeds WHERE id = ?", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) (if (c.isNull(0)) null else c.getString(0)) to (if (c.isNull(1)) null else c.getString(1)) else null to null
    }

    fun recordFetch(id: Long, etag: String?, lastModified: String?, error: String?, siteUrl: String? = null) {
        val v = ContentValues().apply {
            put("last_fetch", System.currentTimeMillis())
            put("last_error", error)
            if (error == null) { put("etag", etag); put("last_modified", lastModified) }
            if (siteUrl != null) put("site_url", siteUrl)
        }
        writableDatabase.update("feeds", v, "id = ?", arrayOf(id.toString()))
    }

    fun renameFeed(id: Long, title: String) = updateFeed(id, ContentValues().apply { put("title", title) })
    fun setFolder(id: Long, folder: String) = updateFeed(id, ContentValues().apply { put("folder", folder.trim()) })
    fun setMarkReadAfter(id: Long, days: Int) = updateFeed(id, ContentValues().apply { put("mark_read_after", days) })
    private fun updateFeed(id: Long, v: ContentValues) { writableDatabase.update("feeds", v, "id = ?", arrayOf(id.toString())) }

    fun deleteFeed(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("stories", "feed_id = ?", arrayOf(id.toString()))
            db.delete("feeds", "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // ---- Stories ----

    /**
     * Adds the stories that are new. On a feed's first fetch, anything older than a week starts out read,
     * so following a busy site doesn't bury everything else. Returns how many were new.
     */
    fun insertStories(feedId: Long, stories: List<ParsedStory>, firstFetch: Boolean): Int {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        var added = 0
        db.beginTransaction()
        try {
            for (s in stories) {
                val published = if (s.published > 0) minOf(s.published, now) else now
                val oldOnArrival = firstFetch && published < now - 7 * DAY
                val v = ContentValues().apply {
                    put("feed_id", feedId); put("guid", s.guid); put("url", s.url); put("title", s.title)
                    put("author", s.author); put("summary", s.summary); put("content", s.content)
                    put("image_url", s.imageUrl); put("video_url", s.videoUrl)
                    put("published", published); put("fetched_at", now)
                    put("read", if (oldOnArrival) 1 else 0); put("read_at", if (oldOnArrival) now else 0)
                }
                if (db.insertWithOnConflict("stories", null, v, SQLiteDatabase.CONFLICT_IGNORE) > 0 && !oldOnArrival) added++
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return added
    }

    private val storyColumns = """s.id, s.feed_id, f.title AS feed_title, s.url, s.title, s.author, s.summary, s.content,
        s.image_url, s.video_url, s.published, s.read, s.saved"""

    private fun Cursor.toStory(withFull: Boolean = false) = Story(
        id = long("id"), feedId = long("feed_id"), feedTitle = str("feed_title") ?: "", url = str("url"),
        title = str("title") ?: "", author = str("author"), summary = str("summary"), content = str("content"),
        imageUrl = str("image_url"), videoUrl = str("video_url"), published = long("published"),
        read = int("read") == 1, saved = int("saved") == 1, fullContent = if (withFull) str("full_content") else null)

    /** Stories for a list, newest first. Leaves out the long text, which only the reader needs. */
    fun stories(filter: Filter, feedId: Long? = null, limit: Int = 600): List<Story> {
        val where = buildList {
            when (filter) {
                Filter.UNREAD -> { add("s.read = 0"); add("s.hidden = 0") }
                Filter.ALL -> add("(s.hidden = 0 OR s.saved = 1)")
                Filter.SAVED -> add("s.saved = 1")
            }
            if (feedId != null) add("s.feed_id = $feedId")
        }.joinToString(" AND ")
        val order = if (filter == Filter.SAVED) "s.published DESC" else "s.published DESC, s.id DESC"
        val sql = """SELECT s.id, s.feed_id, f.title AS feed_title, s.url, s.title, s.author, s.summary,
            NULL AS content, s.image_url, s.video_url, s.published, s.read, s.saved
            FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE $where ORDER BY $order LIMIT $limit"""
        return readableDatabase.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(c.toStory()) } }
    }

    fun story(id: Long): Story? = readableDatabase.rawQuery(
        "SELECT $storyColumns, s.full_content FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE s.id = ?",
        arrayOf(id.toString())).use { c -> if (c.moveToFirst()) c.toStory(withFull = true) else null }

    fun setRead(ids: Collection<Long>, read: Boolean) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (chunk in ids.chunked(500)) {
                db.execSQL("UPDATE stories SET read = ?, read_at = ? WHERE id IN (${chunk.joinToString(",")})",
                    arrayOf<Any>(if (read) 1 else 0, if (read) now else 0))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Read and saved, for stories already on screen, after coming back from the reader. */
    fun states(ids: Collection<Long>): Map<Long, Pair<Boolean, Boolean>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, Pair<Boolean, Boolean>>()
        for (chunk in ids.chunked(500)) {
            readableDatabase.rawQuery("SELECT id, read, saved FROM stories WHERE id IN (${chunk.joinToString(",")})", null).use { c ->
                while (c.moveToNext()) out[c.getLong(0)] = (c.getInt(1) == 1) to (c.getInt(2) == 1)
            }
        }
        return out
    }

    fun setSaved(id: Long, saved: Boolean) {
        writableDatabase.execSQL("UPDATE stories SET saved = ? WHERE id = ?", arrayOf<Any>(if (saved) 1 else 0, id))
    }

    fun setFullContent(id: Long, html: String) {
        writableDatabase.update("stories", ContentValues().apply { put("full_content", html) }, "id = ?", arrayOf(id.toString()))
    }

    /** The unread stories in a list, for "Mark all read" (and its Undo). */
    fun unreadIds(feedId: Long? = null): List<Long> {
        val sql = "SELECT id FROM stories WHERE read = 0 AND hidden = 0" + (if (feedId != null) " AND feed_id = $feedId" else "")
        return readableDatabase.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
    }

    data class Counts(val unread: Int, val feeds: Int, val saved: Int)

    fun counts(): Counts = readableDatabase.rawQuery("""SELECT
        (SELECT COUNT(*) FROM stories WHERE read = 0 AND hidden = 0),
        (SELECT COUNT(*) FROM feeds),
        (SELECT COUNT(*) FROM stories WHERE saved = 1)""", null).use { c ->
        c.moveToFirst(); Counts(c.getInt(0), c.getInt(1), c.getInt(2))
    }

    /** How many feeds have unread stories. */
    fun feedsWithUnread(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(DISTINCT feed_id) FROM stories WHERE read = 0 AND hidden = 0", null).use { c -> c.moveToFirst(); c.getInt(0) }

    /** Marks old unread stories read: each feed's own setting, or [defaultDays] for feeds that use the app's. 0 = never. */
    fun autoMarkRead(defaultDays: Int) {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        if (defaultDays > 0) {
            db.execSQL("""UPDATE stories SET read = 1, read_at = ? WHERE read = 0 AND saved = 0 AND published < ?
                AND feed_id IN (SELECT id FROM feeds WHERE mark_read_after = -1)""", arrayOf<Any>(now, now - defaultDays * DAY))
        }
        db.execSQL("""UPDATE stories SET read = 1, read_at = ? WHERE read = 0 AND saved = 0 AND feed_id IN
            (SELECT id FROM feeds WHERE mark_read_after > 0 AND stories.published < ? - mark_read_after * $DAY)""", arrayOf<Any>(now, now))
    }

    /**
     * Tidies up stories older than [keepDays]: their text is dropped and they leave the lists, but a small
     * record stays so the feed doesn't bring them back as new. Saved stories are always kept.
     */
    fun prune(keepDays: Int) {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.execSQL("""UPDATE stories SET hidden = 1, content = NULL, summary = NULL, full_content = NULL
            WHERE saved = 0 AND hidden = 0 AND published < ?""", arrayOf<Any>(now - keepDays * DAY))
        db.execSQL("DELETE FROM stories WHERE hidden = 1 AND saved = 0 AND published < ?", arrayOf<Any>(now - 400 * DAY))
    }

    /** Wipes everything; used by the test mode before it loads its sample stories. */
    fun clearAll() {
        writableDatabase.delete("stories", null, null)
        writableDatabase.delete("feeds", null, null)
    }
}
