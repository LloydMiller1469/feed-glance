package com.feedglance.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URL
import java.net.URLEncoder

/** Finding feeds: from a pasted address, a search, or the built-in topic lists. */
object Discovery {

    class Topic(val name: String, val feeds: List<FeedSuggestion>)

    private var topicsCache: List<Topic>? = null

    fun topics(context: Context): List<Topic> = topicsCache ?: run {
        val json = JSONObject(context.assets.open("topics.json").bufferedReader().use { it.readText() })
        val arr = json.getJSONArray("topics")
        List(arr.length()) { i ->
            val t = arr.getJSONObject(i)
            val feeds = t.getJSONArray("feeds")
            Topic(t.getString("name"), List(feeds.length()) { j ->
                val f = feeds.getJSONObject(j)
                FeedSuggestion(f.getString("url"), f.getString("title"), f.optString("about").ifBlank { null },
                    f.optString("site").ifBlank { null }, t.getString("name"))
            })
        }.also { topicsCache = it }
    }

    /** True when what was typed looks like a web address rather than search words. */
    fun looksLikeAddress(input: String): Boolean {
        val s = input.trim()
        return s.startsWith("http://") || s.startsWith("https://") || (!s.contains(' ') && s.contains('.') && !s.endsWith('.'))
    }

    /** Feeds for whatever was typed: an address is looked at directly, anything else is searched for. */
    suspend fun find(input: String): List<FeedSuggestion> = withContext(Dispatchers.IO) {
        if (looksLikeAddress(input)) fromAddress(input.trim()) else search(input.trim())
    }

    /** Looks at an address: a feed itself, a page that names its feeds, or a site with a feed in a usual place. */
    fun fromAddress(input: String): List<FeedSuggestion> {
        val url = if (input.startsWith("http://") || input.startsWith("https://")) input else "https://$input"
        special(url)?.let { return listOf(it) }
        val res = Net.get(url)
        if (FeedParser.looksLikeFeed(res.body)) {
            val feed = FeedParser.parse(res.body, res.url)
            return listOf(FeedSuggestion(res.url, feed.title, feed.description, feed.siteUrl))
        }
        val doc = Jsoup.parse(res.text(), res.url)
        val pageTitle = doc.title().ifBlank { FeedParser.hostOf(res.url) }
        val found = LinkedHashMap<String, FeedSuggestion>()
        for (link in doc.select("link[rel~=(?i)alternate][href]")) {
            val type = link.attr("type").lowercase()
            if ("rss" in type || "atom" in type || "feed+json" in type || ("xml" in type && "oembed" !in type)) {
                val href = link.absUrl("href")
                if (href.isBlank()) continue
                if ("/comments/feed" in href || href.contains("comments", true) && found.isNotEmpty()) continue
                val title = link.attr("title").ifBlank { pageTitle }
                found.putIfAbsent(href, FeedSuggestion(href, cleanTitle(title, pageTitle), doc.select("meta[name=description]").attr("content").ifBlank { null }, res.url))
            }
        }
        // YouTube channel pages name their channel id
        if (found.isEmpty() && "youtube.com" in res.url) {
            val id = doc.select("meta[itemprop=identifier], meta[itemprop=channelId]").attr("content").ifBlank {
                Regex("\"(?:externalId|channelId)\":\"(UC[\\w-]{22})\"").find(res.text())?.groupValues?.get(1) ?: ""
            }
            if (id.isNotBlank()) {
                val feed = "https://www.youtube.com/feeds/videos.xml?channel_id=$id"
                found[feed] = FeedSuggestion(feed, pageTitle.removeSuffix(" - YouTube"), "YouTube channel", res.url)
            }
        }
        if (found.isEmpty()) {
            val origin = URL(res.url).let { "${it.protocol}://${it.host}" }
            for (path in listOf("/feed", "/rss", "/feed.xml", "/rss.xml", "/atom.xml", "/index.xml", "/feed/", "/blog/feed", "/feeds/posts/default")) {
                try {
                    val r = Net.get(origin + path)
                    if (FeedParser.looksLikeFeed(r.body)) {
                        val feed = FeedParser.parse(r.body, r.url)
                        found[r.url] = FeedSuggestion(r.url, feed.title, feed.description, feed.siteUrl ?: origin)
                        break
                    }
                } catch (e: Exception) {}
            }
        }
        if (found.isEmpty()) throw IOException("No feed found on that page")
        return found.values.toList()
    }

    /** Sites whose feeds live at a predictable address. */
    private fun special(url: String): FeedSuggestion? {
        val u = try { URL(url) } catch (e: Exception) { return null }
        val host = u.host.removePrefix("www.").removePrefix("old.")
        val path = u.path.trimEnd('/')
        if (host == "reddit.com" && path.startsWith("/r/")) {
            val sub = path.split('/').getOrNull(2) ?: return null
            return FeedSuggestion("https://www.reddit.com/r/$sub/.rss", "r/$sub", "Reddit community", "https://www.reddit.com/r/$sub")
        }
        if (host.endsWith(".substack.com") && path.isEmpty()) {
            return FeedSuggestion("https://${u.host}/feed", host.removeSuffix(".substack.com"), "Substack newsletter", "https://${u.host}")
        }
        if (host == "medium.com" && path.startsWith("/@")) {
            return FeedSuggestion("https://medium.com/feed/${path.removePrefix("/")}", path.removePrefix("/"), "Medium", url)
        }
        return null
    }

    private fun cleanTitle(title: String, pageTitle: String): String {
        val t = title.trim()
        return when {
            t.equals("RSS", true) || t.equals("Atom", true) || t.equals("RSS 2.0", true) || t.equals("Feed", true) -> pageTitle
            t.endsWith(" » Feed") -> t.removeSuffix(" » Feed")
            t.endsWith(" - RSS") -> t.removeSuffix(" - RSS")
            else -> t
        }
    }

    /** Searches Feedly's public feed directory. */
    fun search(query: String): List<FeedSuggestion> {
        if (query.isBlank()) return emptyList()
        val q = URLEncoder.encode(query, "UTF-8")
        val res = Net.get("https://cloud.feedly.com/v3/search/feeds?query=$q&count=25&locale=en", accept = "application/json")
        val arr = JSONObject(res.text()).optJSONArray("results") ?: return emptyList()
        return List(arr.length()) { i -> arr.getJSONObject(i) }.mapNotNull { o ->
            val id = o.optString("feedId")
            if (!id.startsWith("feed/")) return@mapNotNull null
            val url = id.removePrefix("feed/")
            if (!url.startsWith("http")) return@mapNotNull null
            FeedSuggestion(url, FeedParser.clean(o.optString("title").ifBlank { FeedParser.hostOf(url) }),
                o.optString("description").ifBlank { null }?.let { FeedParser.clean(it) }, o.optString("website").ifBlank { null })
        }
    }

    /**
     * Follows a feed: fetches it once to check it works and to fill in its first stories.
     * If the address no longer works but the site is known, looks for the site's current feed.
     */
    suspend fun follow(context: Context, s: FeedSuggestion, folder: String = Db.UNFILED): Long = withContext(Dispatchers.IO) {
        val db = Db.get(context)
        db.feedIdByUrl(s.url)?.let { return@withContext it }
        // Keep the address as suggested (redirects are followed each time), unless we had to find a new one
        var feedUrl = s.url
        val (res, parsed) = try {
            val r = Net.get(s.url)
            r to FeedParser.parse(r.body, r.url)
        } catch (e: Exception) {
            val site = s.siteUrl ?: throw e
            val alt = fromAddress(site).first()
            db.feedIdByUrl(alt.url)?.let { return@withContext it }
            feedUrl = alt.url
            val r = Net.get(alt.url)
            r to FeedParser.parse(r.body, r.url)
        }
        val title = if (s.title.isNotBlank() && s.title != FeedParser.hostOf(s.url)) s.title else parsed.title
        val id = db.addFeed(feedUrl, title, parsed.siteUrl ?: s.siteUrl, folder)
        db.insertStories(id, parsed.stories.take(100), firstFetch = true)
        db.recordFetch(id, res.etag, res.lastModified, null, parsed.siteUrl)
        try { db.feed(id)?.let { f -> db.setIcon(id, Icons.find(f)) } } catch (e: Exception) {}
        id
    }

    /** A feed to suggest, based on the topics of the feeds you already follow. */
    fun recommendation(context: Context): Pair<FeedSuggestion, String?>? {
        val followed = Db.get(context).feeds()
        if (followed.isEmpty()) return null
        val urls = followed.map { it.url }.toSet()
        val topics = topics(context)
        // The topic you follow most, and one of your feeds in it
        val byTopic = topics.associateWith { t -> followed.filter { f -> t.feeds.any { it.url == f.url || hostMatch(it, f) } } }
        val best = byTopic.entries.filter { it.value.isNotEmpty() }.maxByOrNull { it.value.size }
        val topic = best?.key ?: topics.first()
        val pick = topic.feeds.firstOrNull { it.url !in urls && followed.none { f -> hostMatch(it, f) } } ?: return null
        return pick to best?.value?.firstOrNull()?.title
    }

    private fun hostMatch(s: FeedSuggestion, f: Feed): Boolean {
        val a = s.siteUrl?.let { FeedParser.hostOf(it) } ?: return false
        return a == f.siteUrl?.let { FeedParser.hostOf(it) } || a == FeedParser.hostOf(f.url)
    }
}
