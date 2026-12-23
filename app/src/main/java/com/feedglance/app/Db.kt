package com.feedglance.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Everything Feed Glance keeps: the feeds you follow and their stories. Stays on the phone. */
class Db private constructor(context: Context) : SQLiteOpenHelper(context, "feedglance.db", null, 4) {

    companion object {
        @Volatile private var instance: Db? = null
        fun get(context: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(context.applicationContext).also { instance = it }
        }
        const val DAY = 86_400_000L
        const val UNFILED = ""
        /** A hidden feed that holds pages you saved or read from a link. */
        const val LINKS = "feedglance:links"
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
        onUpgrade(db, 1, 4)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Site icons, favourites, alerts, podcasts and sync
            db.execSQL("ALTER TABLE feeds ADD COLUMN icon_url TEXT")
            db.execSQL("ALTER TABLE feeds ADD COLUMN icon_checked INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE feeds ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE feeds ADD COLUMN alert INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE feeds ADD COLUMN remote_id TEXT")
            db.execSQL("ALTER TABLE stories ADD COLUMN audio_url TEXT")
            db.execSQL("ALTER TABLE stories ADD COLUMN audio_type TEXT")
            db.execSQL("ALTER TABLE stories ADD COLUMN audio_duration INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE stories ADD COLUMN audio_position INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE stories ADD COLUMN remote_id TEXT")
            db.execSQL("CREATE INDEX stories_remote ON stories(remote_id)")
            db.execSQL("""CREATE TABLE pending (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                remote_id TEXT NOT NULL,
                action TEXT NOT NULL,
                at INTEGER NOT NULL)""")
        }
        if (oldVersion < 3) {
            // Sort order per feed (-1 = as the app, 0 = newest first, 1 = oldest first), and when a feed started failing
            db.execSQL("ALTER TABLE feeds ADD COLUMN sort_order INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE feeds ADD COLUMN error_since INTEGER NOT NULL DEFAULT 0")
            // How far you'd read (0 to 1000), and the same story arriving from more than one feed
            db.execSQL("ALTER TABLE stories ADD COLUMN read_pos INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE stories ADD COLUMN url_key TEXT")
            db.execSQL("ALTER TABLE stories ADD COLUMN dup_of INTEGER NOT NULL DEFAULT 0")
            db.rawQuery("SELECT id, url FROM stories WHERE url IS NOT NULL", null).use { c ->
                while (c.moveToNext()) db.execSQL("UPDATE stories SET url_key = ? WHERE id = ?", arrayOf<Any?>(urlKey(c.getString(1)), c.getLong(0)))
            }
            db.execSQL("CREATE INDEX stories_url_key ON stories(url_key)")
        }
        if (oldVersion < 4) {
            // When you last opened a story (for History and feed insights), how long it is, and feeds that open in the browser
            db.execSQL("ALTER TABLE stories ADD COLUMN opened_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE stories ADD COLUMN words INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE feeds ADD COLUMN open_external INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX stories_opened ON stories(opened_at)")
            db.rawQuery("SELECT id, content, summary, full_content FROM stories WHERE hidden = 0", null).use { c ->
                while (c.moveToNext()) {
                    val w = maxOf(wordCount(c.getString(1)), wordCount(c.getString(2)), wordCount(c.getString(3)))
                    if (w > 0) db.execSQL("UPDATE stories SET words = ? WHERE id = ?", arrayOf<Any>(w, c.getLong(0)))
                }
            }
        }
    }

    /** Roughly how many words of text some HTML holds. */
    fun wordCount(html: String?): Int {
        if (html.isNullOrBlank()) return 0
        val text = html.replace(Regex("<(script|style)[^>]*>.*?</\\1>", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("<[^>]+>"), " ")
        return Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’-]*").findAll(text).count()
    }

    /** A story's address with the noise taken out (http or https, www, tracking tags, a trailing slash), to spot duplicates. */
    fun urlKey(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val u = try { android.net.Uri.parse(url.trim()) } catch (e: Exception) { return null }
        val host = (u.host ?: return null).lowercase().removePrefix("www.").removePrefix("m.")
        val path = (u.path ?: "").trimEnd('/').ifEmpty { "" }
        val keep = u.queryParameterNames.filter { n ->
            !n.startsWith("utm_") && n !in setOf("ref", "source", "fbclid", "gclid", "mc_cid", "mc_eid", "rss", "via", "s", "share")
        }.sorted()
        val query = keep.joinToString("&") { n -> "$n=${u.getQueryParameter(n)}" }
        return host + path + if (query.isNotEmpty()) "?$query" else ""
    }

    private fun Cursor.str(name: String): String? = getColumnIndex(name).let { if (it < 0 || isNull(it)) null else getString(it) }
    private fun Cursor.long(name: String): Long = getColumnIndex(name).let { if (it < 0 || isNull(it)) 0L else getLong(it) }
    private fun Cursor.int(name: String): Int = getColumnIndex(name).let { if (it < 0 || isNull(it)) 0 else getInt(it) }

    // ---------------- Feeds ----------------

    private fun Cursor.toFeed() = Feed(
        id = long("id"), url = str("url") ?: "", title = str("title") ?: "", siteUrl = str("site_url"),
        folder = str("folder") ?: UNFILED, addedAt = long("added_at"), lastFetch = long("last_fetch"),
        lastError = str("last_error"), markReadAfter = int("mark_read_after"),
        unread = int("unread"), newest = long("newest"), iconUrl = str("icon_url")?.ifBlank { null },
        pinned = int("pinned") == 1, alert = int("alert") == 1, remoteId = str("remote_id"),
        sortOrder = int("sort_order"), errorSince = long("error_since"), openExternal = int("open_external") == 1)

    private val feedQuery = """SELECT f.*,
        (SELECT COUNT(*) FROM stories s WHERE s.feed_id = f.id AND s.read = 0 AND s.hidden = 0) AS unread,
        (SELECT MAX(published) FROM stories s WHERE s.feed_id = f.id) AS newest
        FROM feeds f"""

    fun feeds(): List<Feed> = readableDatabase.rawQuery("$feedQuery WHERE f.url != '$LINKS' ORDER BY f.folder COLLATE NOCASE, f.title COLLATE NOCASE", null).use { c ->
        buildList { while (c.moveToNext()) add(c.toFeed()) }
    }

    fun pinnedFeeds(): List<Feed> = readableDatabase.rawQuery("$feedQuery WHERE f.pinned = 1 ORDER BY f.title COLLATE NOCASE", null).use { c ->
        buildList { while (c.moveToNext()) add(c.toFeed()) }
    }

    fun feed(id: Long): Feed? = readableDatabase.rawQuery("$feedQuery WHERE f.id = ?", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) c.toFeed() else null
    }

    fun feedIdByUrl(url: String): Long? = readableDatabase.rawQuery("SELECT id FROM feeds WHERE url = ?", arrayOf(url)).use { c ->
        if (c.moveToFirst()) c.getLong(0) else null
    }

    fun feedIdByRemote(remoteId: String): Long? = readableDatabase.rawQuery("SELECT id FROM feeds WHERE remote_id = ?", arrayOf(remoteId)).use { c ->
        if (c.moveToFirst()) c.getLong(0) else null
    }

    fun feedUrls(): Set<String> = readableDatabase.rawQuery("SELECT url FROM feeds", null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }

    fun folders(): List<String> = readableDatabase.rawQuery("SELECT DISTINCT folder FROM feeds WHERE folder != '' ORDER BY folder COLLATE NOCASE", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    /** Adds a feed, or returns the one you already follow at that address. */
    fun addFeed(url: String, title: String, siteUrl: String?, folder: String = UNFILED, remoteId: String? = null): Long {
        feedIdByUrl(url)?.let { id -> if (remoteId != null) setFeedRemote(id, remoteId); return id }
        val v = ContentValues().apply {
            put("url", url); put("title", title.ifBlank { url }); put("site_url", siteUrl)
            put("folder", folder); put("added_at", System.currentTimeMillis()); put("remote_id", remoteId)
        }
        val id = writableDatabase.insertWithOnConflict("feeds", null, v, SQLiteDatabase.CONFLICT_IGNORE)
        return if (id > 0) id else feedIdByUrl(url) ?: -1
    }

    fun fetchInfo(id: Long): Pair<String?, String?> = readableDatabase.rawQuery("SELECT etag, last_modified FROM feeds WHERE id = ?", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) (if (c.isNull(0)) null else c.getString(0)) to (if (c.isNull(1)) null else c.getString(1)) else null to null
    }

    fun recordFetch(id: Long, etag: String?, lastModified: String?, error: String?, siteUrl: String? = null) {
        if (error != null) writableDatabase.execSQL("UPDATE feeds SET error_since = ? WHERE id = ? AND error_since = 0", arrayOf<Any>(System.currentTimeMillis(), id))
        else writableDatabase.execSQL("UPDATE feeds SET error_since = 0 WHERE id = ?", arrayOf<Any>(id))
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
    fun setOpenExternal(id: Long, on: Boolean) = updateFeed(id, ContentValues().apply { put("open_external", if (on) 1 else 0) })
    fun setSortOrder(id: Long, order: Int) = updateFeed(id, ContentValues().apply { put("sort_order", order) })
    /** A feed moved: its new address, fetched from scratch. */
    fun setFeedUrl(id: Long, url: String) = updateFeed(id, ContentValues().apply {
        put("url", url); putNull("etag"); putNull("last_modified"); putNull("last_error"); put("error_since", 0)
    })
    /** Feeds that haven't worked for [days] days or more. */
    fun brokenFeeds(days: Int = 3): List<Feed> = readableDatabase.rawQuery("$feedQuery WHERE f.error_since > 0 AND f.error_since < ? ORDER BY f.title COLLATE NOCASE",
        arrayOf((System.currentTimeMillis() - days * DAY).toString())).use { c -> buildList { while (c.moveToNext()) add(c.toFeed()) } }
    fun setPinned(id: Long, pinned: Boolean) = updateFeed(id, ContentValues().apply { put("pinned", if (pinned) 1 else 0) })
    fun setAlert(id: Long, alert: Boolean) = updateFeed(id, ContentValues().apply { put("alert", if (alert) 1 else 0) })
    fun setFeedRemote(id: Long, remoteId: String?) = updateFeed(id, ContentValues().apply { put("remote_id", remoteId) })
    /** The site's icon; an empty string means we looked and there wasn't one. */
    fun setIcon(id: Long, url: String?) = updateFeed(id, ContentValues().apply { put("icon_url", url ?: ""); put("icon_checked", System.currentTimeMillis()) })
    private fun updateFeed(id: Long, v: ContentValues) { writableDatabase.update("feeds", v, "id = ?", arrayOf(id.toString())) }

    /** Feeds whose site icon hasn't been looked for in the last month. */
    fun feedsNeedingIcons(): List<Feed> = readableDatabase.rawQuery(
        "$feedQuery WHERE (f.icon_url IS NULL OR f.icon_url = '') AND f.icon_checked < ? AND f.url != '$LINKS'",
        arrayOf((System.currentTimeMillis() - 30 * DAY).toString())).use { c -> buildList { while (c.moveToNext()) add(c.toFeed()) } }

    /** Unfollows a feed. With sync on, the service is told too ([queue]). */
    fun deleteFeed(id: Long, queue: Boolean = true) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (queue) db.rawQuery("SELECT remote_id FROM feeds WHERE id = ? AND remote_id IS NOT NULL", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) db.insert("pending", null, ContentValues().apply {
                    put("remote_id", c.getString(0)); put("action", "unsubscribe"); put("at", System.currentTimeMillis())
                })
            }
            db.delete("stories", "feed_id = ?", arrayOf(id.toString()))
            db.delete("feeds", "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // ---------------- Stories ----------------

    /**
     * Adds the stories that are new and returns their ids. On a feed's first fetch, anything older than a week
     * starts out read, so following a busy site doesn't bury everything else (those aren't counted as new).
     * Stories from a sync service bring their own read and saved state.
     */
    fun insertStories(feedId: Long, stories: List<ParsedStory>, firstFetch: Boolean): List<Long> {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        val added = mutableListOf<Long>()
        db.beginTransaction()
        try {
            for (s in stories) {
                // A story you already had from the feed itself, now arriving from the sync service: just link the two
                if (s.remoteId != null && s.url != null) {
                    val linked = db.compileStatement("UPDATE stories SET remote_id = ? WHERE feed_id = ? AND url = ? AND remote_id IS NULL").use { st ->
                        st.bindString(1, s.remoteId); st.bindLong(2, feedId); st.bindString(3, s.url); st.executeUpdateDelete()
                    }
                    if (linked > 0) continue
                }
                val published = if (s.published > 0) minOf(s.published, now) else now
                val oldOnArrival = firstFetch && published < now - 7 * DAY
                val read = s.read ?: oldOnArrival
                // The same story from another feed you follow: keep it, hidden, so it shows only once
                val key = urlKey(s.url)
                val original = if (key == null) 0L else db.rawQuery(
                    "SELECT id FROM stories WHERE url_key = ? AND feed_id != ? AND dup_of = 0 AND published > ? LIMIT 1",
                    arrayOf(key, feedId.toString(), (now - 60 * DAY).toString())).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                val v = ContentValues().apply {
                    put("feed_id", feedId); put("guid", s.guid); put("url", s.url); put("title", s.title)
                    put("author", s.author); put("summary", s.summary); put("content", s.content)
                    put("image_url", s.imageUrl); put("video_url", s.videoUrl)
                    put("audio_url", s.audioUrl); put("audio_type", s.audioType); put("audio_duration", s.audioDuration)
                    put("published", published); put("fetched_at", now)
                    put("read", if (read) 1 else 0); put("read_at", if (read) now else 0)
                    put("saved", if (s.saved == true) 1 else 0); put("remote_id", s.remoteId)
                    put("url_key", key)
                    put("words", maxOf(wordCount(s.content), wordCount(s.summary)))
                    if (original > 0) { put("dup_of", original); put("hidden", 1) }
                }
                val id = db.insertWithOnConflict("stories", null, v, SQLiteDatabase.CONFLICT_IGNORE)
                if (id > 0 && !read && original == 0L) added += id
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return added
    }

    private val listColumns = """s.id, s.feed_id, f.title AS feed_title, f.icon_url AS feed_icon, f.pinned AS feed_pinned, s.url, s.title, s.author,
        s.summary, s.image_url, s.video_url, s.published, s.read, s.saved, s.audio_url, s.audio_type, s.audio_duration, s.audio_position, s.remote_id, s.read_pos,
        s.opened_at, s.words, f.open_external AS feed_external, f.folder AS feed_folder, f.url AS feed_url"""

    private fun Cursor.toStory(withText: Boolean = false, snippet: String? = null) = Story(
        id = long("id"), feedId = long("feed_id"), feedTitle = str("feed_title") ?: "", url = str("url"),
        title = str("title") ?: "", author = str("author"), summary = str("summary"), content = if (withText) str("content") else null,
        imageUrl = str("image_url"), videoUrl = str("video_url"), published = long("published"),
        read = int("read") == 1, saved = int("saved") == 1, fullContent = if (withText) str("full_content") else null,
        feedIcon = str("feed_icon")?.ifBlank { null }, feedPinned = int("feed_pinned") == 1,
        audioUrl = str("audio_url"), audioType = str("audio_type"), audioDuration = int("audio_duration"),
        audioPosition = long("audio_position"), remoteId = str("remote_id"), snippet = snippet, readPos = int("read_pos"),
        openedAt = long("opened_at"), words = int("words"), feedUrl = str("feed_url"), feedExternal = int("feed_external") == 1, feedFolder = str("feed_folder") ?: "")

    private fun filterWhere(filter: Filter) = when (filter) {
        Filter.UNREAD -> "s.read = 0 AND s.hidden = 0"
        Filter.ALL -> "(s.hidden = 0 OR s.saved = 1)"
        Filter.SAVED -> "s.saved = 1"
    }

    /** Stories for a list, newest first. Leaves out the long text, which only the reader needs. */
    fun stories(filter: Filter, feedId: Long? = null, limit: Int = 600, oldestFirst: Boolean = false, folder: String? = null): List<Story> {
        val where = filterWhere(filter) + (if (feedId != null) " AND s.feed_id = $feedId" else "") +
            (if (folder != null) " AND f.folder = " + android.database.DatabaseUtils.sqlEscapeString(folder) else "")
        val order = if (oldestFirst) "ASC" else "DESC"
        val sql = "SELECT $listColumns FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE $where ORDER BY s.published $order, s.id $order LIMIT $limit"
        return readableDatabase.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(c.toStory()) } }
    }

    fun story(id: Long): Story? = readableDatabase.rawQuery(
        "SELECT $listColumns, s.content, s.full_content FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE s.id = ?",
        arrayOf(id.toString())).use { c -> if (c.moveToFirst()) c.toStory(withText = true) else null }
        ?.also { it.alsoIn = alsoIn(it.id) }

    /** The other feeds the same story came from. */
    fun alsoIn(id: Long): List<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT f.title FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE s.dup_of = ?", arrayOf(id.toString())).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    /** How far through a story you'd read, 0 to 1000. */
    fun setReadPos(id: Long, pos: Int) { writableDatabase.execSQL("UPDATE stories SET read_pos = ? WHERE id = ?", arrayOf<Any>(pos, id)) }

    /** Stories whose title or text mention [query], newest first, each with a little text around the match. */
    fun search(query: String, filter: Filter, limit: Int = 80): List<Story> {
        val q = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val sql = """SELECT $listColumns, s.content, s.full_content FROM stories s JOIN feeds f ON f.id = s.feed_id
            WHERE ${filterWhere(filter)} AND (s.title LIKE ?1 ESCAPE '\' OR s.summary LIKE ?1 ESCAPE '\' OR s.content LIKE ?1 ESCAPE '\' OR s.full_content LIKE ?1 ESCAPE '\')
            ORDER BY (s.title LIKE ?1 ESCAPE '\') DESC, s.published DESC LIMIT $limit"""
        return readableDatabase.rawQuery(sql, arrayOf(q)).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val title = c.str("title") ?: ""
                    val snippet = if (title.contains(query, true)) null
                        else listOf(c.str("summary"), c.str("content"), c.str("full_content")).firstNotNullOfOrNull { snippetOf(it, query) }
                    add(c.toStory(snippet = snippet))
                }
            }
        }
    }

    private fun snippetOf(html: String?, query: String): String? {
        if (html.isNullOrBlank()) return null
        val text = html.replace(Regex("<[^>]+>"), " ").replace(Regex("&nbsp;|&#160;"), " ").replace("&amp;", "&")
            .replace("&quot;", "\"").replace("&#39;", "'").replace(Regex("\\s+"), " ")
        val i = text.indexOf(query, ignoreCase = true)
        if (i < 0) return null
        val start = maxOf(0, text.lastIndexOf(' ', maxOf(0, i - 50)).takeIf { it >= 0 } ?: 0)
        val end = minOf(text.length, i + query.length + 90)
        return (if (start > 0) "…" else "") + text.substring(start, end).trim() + (if (end < text.length) "…" else "")
    }

    /** Feeds whose name matches, for search. */
    fun searchFeeds(query: String): List<Feed> = readableDatabase.rawQuery("$feedQuery WHERE f.title LIKE ? ORDER BY f.title COLLATE NOCASE",
        arrayOf("%$query%")).use { c -> buildList { while (c.moveToNext()) add(c.toFeed()) } }

    fun setRead(ids: Collection<Long>, read: Boolean) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (chunk in ids.chunked(500)) {
                val list = chunk.joinToString(",")
                // Copies of the story from other feeds go along with it
                db.execSQL("UPDATE stories SET read = ?, read_at = ? WHERE id IN ($list) OR dup_of IN ($list)", arrayOf<Any>(if (read) 1 else 0, if (read) now else 0))
                queueRemote(db, "SELECT remote_id FROM stories WHERE remote_id IS NOT NULL AND (id IN ($list) OR dup_of IN ($list))", if (read) "read" else "unread")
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
        val db = writableDatabase
        db.execSQL("UPDATE stories SET saved = ? WHERE id = ?", arrayOf<Any>(if (saved) 1 else 0, id))
        queueRemote(db, "SELECT remote_id FROM stories WHERE remote_id IS NOT NULL AND id = $id", if (saved) "save" else "unsave")
    }

    fun setFullContent(id: Long, html: String) {
        writableDatabase.update("stories", ContentValues().apply { put("full_content", html); put("words", wordCount(html)) }, "id = ?", arrayOf(id.toString()))
    }

    fun setAudioPosition(id: Long, ms: Long) {
        writableDatabase.execSQL("UPDATE stories SET audio_position = ? WHERE id = ?", arrayOf<Any>(ms, id))
    }

    /** The unread stories in a list, for "Mark all read" (and its Undo). */
    fun unreadIds(feedId: Long? = null): List<Long> {
        val sql = "SELECT id FROM stories WHERE read = 0 AND hidden = 0" + (if (feedId != null) " AND feed_id = $feedId" else "")
        return readableDatabase.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
    }

    data class Counts(val unread: Int, val feeds: Int, val saved: Int)

    fun counts(): Counts = readableDatabase.rawQuery("""SELECT
        (SELECT COUNT(*) FROM stories WHERE read = 0 AND hidden = 0),
        (SELECT COUNT(*) FROM feeds WHERE url != '$LINKS'),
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

    // ---------------- Offline downloads ----------------

    /** Stories worth downloading ahead: unread or saved, recent, with a web page, not downloaded yet. */
    fun toDownload(days: Int, limit: Int = 150): List<Story> = readableDatabase.rawQuery(
        """SELECT $listColumns, s.content, s.full_content FROM stories s JOIN feeds f ON f.id = s.feed_id
           WHERE (s.read = 0 OR s.saved = 1) AND s.hidden = 0 AND s.url IS NOT NULL AND s.published > ?
           ORDER BY s.saved DESC, s.published DESC LIMIT $limit""",
        arrayOf((System.currentTimeMillis() - days * DAY).toString())).use { c -> buildList { while (c.moveToNext()) add(c.toStory(withText = true)) } }

    /** Stories readable offline (with their full text) and roughly how much space the text takes. */
    fun offlineStats(): Pair<Int, Long> = readableDatabase.rawQuery(
        """SELECT COUNT(*), COALESCE(SUM(LENGTH(COALESCE(full_content, '')) + LENGTH(COALESCE(content, ''))), 0) FROM stories
           WHERE hidden = 0 AND (full_content IS NOT NULL OR LENGTH(COALESCE(content, '')) > 1500)""", null).use { c ->
        c.moveToFirst(); c.getInt(0) to c.getLong(1)
    }

    fun clearDownloads() { writableDatabase.execSQL("UPDATE stories SET full_content = NULL WHERE saved = 0") }

    // ---------------- Saved links ----------------

    /** Keeps a web page you shared to Feed Glance. Returns its story id. */
    fun addLink(url: String, title: String, siteName: String?, html: String?, imageUrl: String?, saved: Boolean): Long {
        val feedId = feedIdByUrl(LINKS) ?: addFeed(LINKS, "Saved links", null)
        val db = writableDatabase
        val existing = db.rawQuery("SELECT id FROM stories WHERE feed_id = ? AND guid = ?", arrayOf(feedId.toString(), url)).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        if (existing > 0) {
            if (saved) db.execSQL("UPDATE stories SET saved = 1, hidden = 0 WHERE id = ?", arrayOf<Any>(existing))
            return existing
        }
        val v = ContentValues().apply {
            put("feed_id", feedId); put("guid", url); put("url", url); put("title", title); put("author", siteName)
            put("content", html); put("full_content", html); put("image_url", imageUrl)
            put("published", System.currentTimeMillis()); put("fetched_at", System.currentTimeMillis())
            put("read", 1); put("read_at", System.currentTimeMillis()); put("saved", if (saved) 1 else 0)
            put("url_key", urlKey(url)); put("words", wordCount(html))
        }
        return db.insert("stories", null, v)
    }

    // ---------------- History ----------------

    /** You opened a story (in the reader or the browser). */
    fun setOpened(id: Long) { writableDatabase.execSQL("UPDATE stories SET opened_at = ? WHERE id = ?", arrayOf<Any>(System.currentTimeMillis(), id)) }

    /** Stories you've opened in the last [days] days, most recent first. */
    fun history(days: Int = 30, limit: Int = 300): List<Story> = readableDatabase.rawQuery(
        "SELECT $listColumns FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE s.opened_at > ? ORDER BY s.opened_at DESC LIMIT $limit",
        arrayOf((System.currentTimeMillis() - days * DAY).toString())).use { c -> buildList { while (c.moveToNext()) add(c.toStory()) } }

    fun clearHistory() { writableDatabase.execSQL("UPDATE stories SET opened_at = 0") }

    /** The story you opened most recently, for "Carry on reading". */
    fun lastOpened(): Long? = readableDatabase.rawQuery("SELECT id FROM stories WHERE opened_at > 0 ORDER BY opened_at DESC LIMIT 1", null).use { c ->
        if (c.moveToFirst()) c.getLong(0) else null
    }

    /** Unread counts by folder, for the chips on Today ("" is feeds without a folder). */
    fun unreadByFolder(): Map<String, Int> = readableDatabase.rawQuery(
        "SELECT f.folder, COUNT(*) FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE s.read = 0 AND s.hidden = 0 GROUP BY f.folder", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0) ?: "", c.getInt(1)) }
    }

    // ---------------- Feed insights ----------------

    class Insight(val feedId: Long, val title: String, val iconUrl: String?, val weeks: List<Pair<Int, Int>>, val posted: Int, val opened: Int, val lastOpened: Long) {
        val perWeek get() = posted / 8.0
        val share get() = if (posted == 0) 0.0 else opened.toDouble() / posted
    }

    /** For each feed: stories posted and stories you opened, week by week, over the last 8 weeks (oldest week first). */
    fun insights(feedId: Long? = null): List<Insight> {
        val now = System.currentTimeMillis()
        val since = now - 56 * DAY
        val where = if (feedId != null) "WHERE f.id = $feedId" else ""
        val out = mutableListOf<Insight>()
        readableDatabase.rawQuery("SELECT f.id, f.title, f.icon_url FROM feeds f $where", null).use { fc ->
            while (fc.moveToNext()) {
                val id = fc.getLong(0)
                val weeks = MutableList(8) { 0 to 0 }
                var last = 0L
                readableDatabase.rawQuery("SELECT published, opened_at FROM stories WHERE feed_id = ? AND published > ? AND dup_of = 0",
                    arrayOf(id.toString(), since.toString())).use { c ->
                    while (c.moveToNext()) {
                        val w = (7 - ((now - c.getLong(0)) / (7 * DAY)).toInt()).coerceIn(0, 7)
                        val opened = c.getLong(1) > 0
                        weeks[w] = weeks[w].first + 1 to weeks[w].second + (if (opened) 1 else 0)
                        if (opened) last = maxOf(last, c.getLong(1))
                    }
                }
                readableDatabase.rawQuery("SELECT MAX(opened_at) FROM stories WHERE feed_id = ?", arrayOf(id.toString())).use { c -> if (c.moveToFirst()) last = maxOf(last, c.getLong(0)) }
                out += Insight(id, fc.getString(1), fc.getString(2)?.ifBlank { null }, weeks, weeks.sumOf { it.first }, weeks.sumOf { it.second }, last)
            }
        }
        return out
    }

    // ---------------- Backup ----------------

    /** Saved stories with their text, for a backup. */
    fun savedForBackup(): List<Story> = readableDatabase.rawQuery(
        "SELECT $listColumns, s.content, s.full_content FROM stories s JOIN feeds f ON f.id = s.feed_id WHERE s.saved = 1 ORDER BY s.published",
        null).use { c -> buildList { while (c.moveToNext()) add(c.toStory(withText = true)) } }

    /** Puts a saved story back from a backup (or marks the one already here as saved). */
    fun restoreSaved(feedId: Long, s: ParsedStory, fullContent: String?): Boolean {
        val db = writableDatabase
        val existing = db.rawQuery("SELECT id FROM stories WHERE feed_id = ? AND (guid = ? OR (url IS NOT NULL AND url = ?))",
            arrayOf(feedId.toString(), s.guid, s.url ?: "")).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        if (existing > 0) { db.execSQL("UPDATE stories SET saved = 1, hidden = 0 WHERE id = ?", arrayOf<Any>(existing)); return false }
        val v = ContentValues().apply {
            put("feed_id", feedId); put("guid", s.guid); put("url", s.url); put("title", s.title); put("author", s.author)
            put("summary", s.summary); put("content", s.content); put("image_url", s.imageUrl); put("video_url", s.videoUrl)
            put("audio_url", s.audioUrl); put("audio_type", s.audioType); put("audio_duration", s.audioDuration)
            put("published", s.published); put("fetched_at", System.currentTimeMillis()); put("read", 1); put("saved", 1)
            put("full_content", fullContent); put("url_key", urlKey(s.url))
            put("words", maxOf(wordCount(s.content), wordCount(s.summary), wordCount(fullContent)))
        }
        return db.insertWithOnConflict("stories", null, v, SQLiteDatabase.CONFLICT_IGNORE) > 0
    }

    // ---------------- Sync ----------------

    private fun queueRemote(db: SQLiteDatabase, select: String, action: String) {
        val now = System.currentTimeMillis()
        db.rawQuery(select, null).use { c ->
            while (c.moveToNext()) {
                val rid = c.getString(0)
                // Only the latest change per story matters
                val opposite = when (action) { "read" -> "unread"; "unread" -> "read"; "save" -> "unsave"; else -> "save" }
                db.delete("pending", "remote_id = ? AND action IN (?, ?)", arrayOf(rid, action, opposite))
                db.insert("pending", null, ContentValues().apply { put("remote_id", rid); put("action", action); put("at", now) })
            }
        }
    }

    class Pending(val id: Long, val remoteId: String, val action: String)

    fun pending(): List<Pending> = readableDatabase.rawQuery("SELECT id, remote_id, action FROM pending ORDER BY id", null).use { c ->
        buildList { while (c.moveToNext()) add(Pending(c.getLong(0), c.getString(1), c.getString(2))) }
    }

    fun clearPending(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        writableDatabase.execSQL("DELETE FROM pending WHERE id IN (${ids.joinToString(",")})")
    }

    /** Applies the service's view of what's read and saved, without queueing anything back. */
    fun applyRemoteState(unreadIds: Set<String>, savedIds: Set<String>) {
        val db = writableDatabase
        val pendingIds = pending().map { it.remoteId }.toSet()
        db.beginTransaction()
        try {
            db.rawQuery("SELECT id, remote_id, read, saved FROM stories WHERE remote_id IS NOT NULL", null).use { c ->
                while (c.moveToNext()) {
                    val rid = c.getString(1)
                    if (rid in pendingIds) continue
                    val read = if (rid in unreadIds) 0 else 1
                    val saved = if (rid in savedIds) 1 else 0
                    if (read != c.getInt(2) || saved != c.getInt(3)) {
                        db.execSQL("UPDATE stories SET read = ?, saved = ? WHERE id = ?", arrayOf<Any>(read, saved, c.getLong(0)))
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun knownRemoteIds(): Set<String> = readableDatabase.rawQuery("SELECT remote_id FROM stories WHERE remote_id IS NOT NULL", null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }

    /** Leaving sync: stories and feeds stay, but forget their ids at the service. */
    fun forgetRemote() {
        writableDatabase.execSQL("UPDATE stories SET remote_id = NULL")
        writableDatabase.execSQL("UPDATE feeds SET remote_id = NULL")
        writableDatabase.delete("pending", null, null)
    }

    /** Wipes everything; used by the test mode before it loads its sample stories. */
    fun clearAll() {
        writableDatabase.delete("stories", null, null)
        writableDatabase.delete("feeds", null, null)
        writableDatabase.delete("pending", null, null)
    }
}
