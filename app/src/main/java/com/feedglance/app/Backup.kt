package com.feedglance.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * A backup of your feeds (with their folders and settings) and your saved stories, with their text,
 * in one file you can keep anywhere and restore on another phone.
 */
object Backup {
    class Restored(val feeds: Int, val saved: Int)

    fun write(context: Context, uri: Uri) {
        val db = Db.get(context)
        val feeds = JSONArray()
        for (f in db.feeds()) feeds.put(JSONObject()
            .put("url", f.url).put("title", f.title).put("siteUrl", f.siteUrl).put("folder", f.folder)
            .put("pinned", f.pinned).put("alert", f.alert).put("markReadAfter", f.markReadAfter).put("sortOrder", f.sortOrder))
        val saved = JSONArray()
        for (s in db.savedForBackup()) saved.put(JSONObject()
            .put("feedUrl", s.feedUrl).put("feedTitle", s.feedTitle).put("url", s.url).put("title", s.title).put("author", s.author)
            .put("published", s.published).put("summary", s.summary).put("content", s.content).put("fullContent", s.fullContent)
            .put("imageUrl", s.imageUrl).put("videoUrl", s.videoUrl).put("audioUrl", s.audioUrl).put("audioType", s.audioType)
            .put("audioDuration", s.audioDuration))
        val root = JSONObject().put("app", "Feed Glance").put("version", 1).put("made", System.currentTimeMillis())
            .put("feeds", feeds).put("saved", saved)
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(root.toString(1).toByteArray()) }
            ?: throw java.io.IOException("Couldn't save the file")
    }

    fun read(context: Context, uri: Uri): Restored {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw java.io.IOException("Couldn't open the file")
        val root = try { JSONObject(text) } catch (e: Exception) { throw java.io.IOException("That isn't a Feed Glance backup") }
        if (root.optString("app") != "Feed Glance") throw java.io.IOException("That isn't a Feed Glance backup")
        val db = Db.get(context)
        val known = db.feedUrls()
        var addedFeeds = 0
        val feeds = root.optJSONArray("feeds") ?: JSONArray()
        for (i in 0 until feeds.length()) {
            val o = feeds.getJSONObject(i)
            val url = o.optString("url")
            if (url.isBlank()) continue
            if (url !in known) addedFeeds++
            val id = db.addFeed(url, o.optString("title"), o.optString("siteUrl").ifBlank { null }, o.optString("folder"))
            if (o.optBoolean("pinned")) db.setPinned(id, true)
            if (o.optBoolean("alert")) db.setAlert(id, true)
            if (o.has("markReadAfter")) db.setMarkReadAfter(id, o.optInt("markReadAfter", -1))
            if (o.has("sortOrder")) db.setSortOrder(id, o.optInt("sortOrder", -1))
        }
        var addedSaved = 0
        val saved = root.optJSONArray("saved") ?: JSONArray()
        for (i in 0 until saved.length()) {
            val o = saved.getJSONObject(i)
            val feedUrl = o.optString("feedUrl")
            if (feedUrl.isBlank()) continue
            val feedId = db.feedIdByUrl(feedUrl) ?: db.addFeed(feedUrl, o.optString("feedTitle"), null)
            fun str(k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" }
            val url = str("url")
            val story = ParsedStory(guid = url ?: "backup:" + o.optString("title").hashCode(), url = url, title = o.optString("title"),
                author = str("author"), summary = str("summary"), content = str("content"), imageUrl = str("imageUrl"),
                videoUrl = str("videoUrl"), published = o.optLong("published"), audioUrl = str("audioUrl"), audioType = str("audioType"),
                audioDuration = o.optInt("audioDuration"))
            if (db.restoreSaved(feedId, story, str("fullContent"))) addedSaved++
        }
        return Restored(addedFeeds, addedSaved)
    }
}
