package com.feedglance.app

import android.util.Xml
import org.json.JSONObject
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.net.URL
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Reads RSS (0.9x, 1.0 and 2.0), Atom and JSON Feed. */
object FeedParser {
    class NotAFeed : Exception("Not a feed")

    private const val NS_CONTENT = "http://purl.org/rss/1.0/modules/content/"
    private const val NS_MEDIA = "http://search.yahoo.com/mrss/"
    private const val NS_DC = "http://purl.org/dc/elements/1.1/"
    private const val NS_ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
    private const val NS_YT = "http://www.youtube.com/xml/schemas/2015"

    /** Parses a feed's bytes. [baseUrl] is where it came from, to make relative links whole. */
    fun parse(bytes: ByteArray, baseUrl: String): ParsedFeed {
        val start = firstMeaningful(bytes)
        if (start < bytes.size && bytes[start] == '{'.code.toByte()) return parseJson(String(bytes, Charsets.UTF_8), baseUrl)
        return parseXml(bytes.copyOfRange(start, bytes.size), baseUrl)
    }

    /** Quick check: does this look like a feed rather than a web page? */
    fun looksLikeFeed(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.UTF_8).lowercase(Locale.ROOT)
        return "<rss" in head || "<feed" in head || "<rdf:rdf" in head || ("\"version\"" in head && "jsonfeed" in head)
    }

    private fun firstMeaningful(b: ByteArray): Int {
        var i = 0
        // UTF-8 byte order mark, then any spaces or line breaks before the XML declaration
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) i = 3
        while (i < b.size && (b[i] == ' '.code.toByte() || b[i] == '\n'.code.toByte() || b[i] == '\r'.code.toByte() || b[i] == '\t'.code.toByte())) i++
        return i
    }

    // ---------------- XML ----------------

    private class Item {
        var guid: String? = null; var link: String? = null; var title: String? = null; var author: String? = null
        var summary: String? = null; var content: String? = null; var image: String? = null; var video: String? = null
        var date: Long = 0; var updated: Long = 0
        var audio: String? = null; var audioType: String? = null; var duration: Int = 0
    }

    private fun newParser(bytes: ByteArray): XmlPullParser {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        try { p.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) } catch (e: Exception) {}
        p.setInput(ByteArrayInputStream(bytes), null)
        try {
            for ((name, value) in listOf("nbsp" to "\u00A0", "mdash" to "—", "ndash" to "–", "hellip" to "…", "rsquo" to "’",
                    "lsquo" to "‘", "ldquo" to "“", "rdquo" to "”", "copy" to "©", "reg" to "®", "trade" to "™", "eacute" to "é", "bull" to "•")) {
                p.defineEntityReplacementText(name, value)
            }
        } catch (e: Exception) {}
        return p
    }

    private fun parseXml(bytes: ByteArray, baseUrl: String): ParsedFeed {
        val p = newParser(bytes)
        var event = p.eventType
        while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) event = p.next()
        if (event != XmlPullParser.START_TAG) throw NotAFeed()
        return when (p.name.lowercase(Locale.ROOT)) {
            "rss", "rdf" -> parseRss(p, baseUrl)
            "feed" -> parseAtom(p, baseUrl)
            else -> throw NotAFeed()
        }
    }

    private fun parseRss(p: XmlPullParser, baseUrl: String): ParsedFeed {
        var title = ""; var link: String? = null; var description: String? = null
        val items = mutableListOf<ParsedStory>()
        val rootDepth = p.depth
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_DOCUMENT) break
            if (e == XmlPullParser.END_TAG && p.depth == rootDepth) break
            if (e != XmlPullParser.START_TAG) continue
            val ns = p.namespace ?: ""
            when {
                p.name == "item" -> items += finish(readRssItem(p), link ?: baseUrl)
                // channel-level fields (inside <channel>, which in RSS 1.0 sits beside the items)
                p.name == "title" && ns.isEmpty() && title.isEmpty() && p.depth <= rootDepth + 2 -> title = clean(readText(p))
                p.name == "link" && ns.isEmpty() && link == null && p.depth <= rootDepth + 2 -> link = readText(p).trim().ifBlank { null }
                p.name == "description" && ns.isEmpty() && description == null && p.depth <= rootDepth + 2 -> description = clean(readText(p))
                p.name == "image" || p.name == "textInput" || p.name == "textinput" -> skip(p)
            }
        }
        return ParsedFeed(title.ifBlank { hostOf(baseUrl) }, link?.let { absolute(baseUrl, it) }, description, items)
    }

    private fun readRssItem(p: XmlPullParser): Item {
        val item = Item()
        val depth = p.depth
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && p.depth == depth)) break
            if (e != XmlPullParser.START_TAG) continue
            val ns = p.namespace ?: ""
            when {
                ns == NS_CONTENT && p.name == "encoded" -> item.content = readText(p)
                ns == NS_DC && p.name == "creator" -> item.author = item.author ?: clean(readText(p))
                ns == NS_DC && p.name == "date" -> item.date = item.date.takeIf { it > 0 } ?: parseDate(readText(p))
                ns == NS_MEDIA -> readMedia(p, item)
                ns == NS_ITUNES && p.name == "image" -> { item.image = item.image ?: p.getAttributeValue(null, "href"); skip(p) }
                ns == NS_ITUNES && p.name == "duration" -> item.duration = parseDuration(readText(p))
                ns.isNotEmpty() -> skip(p)
                p.name == "title" -> item.title = readText(p)
                p.name == "link" -> item.link = item.link ?: readText(p).trim().ifBlank { null }
                p.name == "guid" -> {
                    val permalink = p.getAttributeValue(null, "isPermaLink")
                    val g = readText(p).trim()
                    item.guid = g
                    if (item.link == null && permalink != "false" && g.startsWith("http")) item.link = g
                }
                p.name == "description" -> item.summary = readText(p)
                p.name == "pubDate" -> item.date = parseDate(readText(p))
                p.name == "author" -> item.author = item.author ?: clean(readText(p)).substringAfter("(").removeSuffix(")").trim()
                p.name == "enclosure" -> { enclosure(item, p.getAttributeValue(null, "url"), p.getAttributeValue(null, "type")); skip(p) }
                else -> skip(p)
            }
        }
        return item
    }

    private fun parseAtom(p: XmlPullParser, baseUrl: String): ParsedFeed {
        var title = ""; var link: String? = null; var subtitle: String? = null
        val items = mutableListOf<ParsedStory>()
        val rootDepth = p.depth
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_DOCUMENT) break
            if (e == XmlPullParser.END_TAG && p.depth == rootDepth) break
            if (e != XmlPullParser.START_TAG) continue
            val ns = p.namespace ?: ""
            if (ns != "" && ns != "http://www.w3.org/2005/Atom") { skip(p); continue }
            when (p.name) {
                "entry" -> items += finish(readAtomEntry(p), link ?: baseUrl)
                "title" -> title = clean(readText(p))
                "subtitle" -> subtitle = clean(readText(p))
                "link" -> {
                    val rel = p.getAttributeValue(null, "rel") ?: "alternate"
                    val type = p.getAttributeValue(null, "type") ?: "text/html"
                    if (rel == "alternate" && type.contains("html") && link == null) link = p.getAttributeValue(null, "href")
                    skip(p)
                }
                else -> skip(p)
            }
        }
        return ParsedFeed(title.ifBlank { hostOf(baseUrl) }, link?.let { absolute(baseUrl, it) }, subtitle, items)
    }

    private fun readAtomEntry(p: XmlPullParser): Item {
        val item = Item()
        val depth = p.depth
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && p.depth == depth)) break
            if (e != XmlPullParser.START_TAG) continue
            val ns = p.namespace ?: ""
            when {
                ns == NS_MEDIA -> readMedia(p, item)
                ns == NS_YT && p.name == "videoId" -> item.video = "https://www.youtube.com/watch?v=" + readText(p).trim()
                ns == NS_DC && p.name == "creator" -> item.author = item.author ?: clean(readText(p))
                ns != "" && ns != "http://www.w3.org/2005/Atom" -> skip(p)
                p.name == "title" -> item.title = readText(p)
                p.name == "id" -> item.guid = readText(p).trim()
                p.name == "link" -> {
                    val rel = p.getAttributeValue(null, "rel") ?: "alternate"
                    val href = p.getAttributeValue(null, "href")
                    val type = p.getAttributeValue(null, "type")
                    if (rel == "alternate" && item.link == null) item.link = href
                    if (rel == "enclosure") enclosure(item, href, type)
                    skip(p)
                }
                p.name == "summary" -> item.summary = readText(p)
                p.name == "content" -> item.content = readText(p)
                p.name == "published" -> item.date = parseDate(readText(p))
                p.name == "updated" -> item.updated = parseDate(readText(p))
                p.name == "author" -> item.author = item.author ?: readAuthor(p)
                else -> skip(p)
            }
        }
        if (item.date == 0L) item.date = item.updated
        return item
    }

    private fun readAuthor(p: XmlPullParser): String? {
        var name: String? = null
        val depth = p.depth
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && p.depth == depth)) break
            if (e == XmlPullParser.START_TAG) { if (p.name == "name") name = clean(readText(p)) else skip(p) }
        }
        return name
    }

    /** Media RSS: thumbnails, pictures and videos, including those inside media:group (as YouTube uses). */
    private fun readMedia(p: XmlPullParser, item: Item) {
        when (p.name) {
            "thumbnail" -> { item.image = item.image ?: p.getAttributeValue(null, "url"); skip(p) }
            "content" -> {
                val url = p.getAttributeValue(null, "url")
                val medium = p.getAttributeValue(null, "medium") ?: ""
                val type = p.getAttributeValue(null, "type") ?: ""
                if (medium == "image" || type.startsWith("image/")) item.image = item.image ?: url
                else if (medium == "video" || type.startsWith("video/")) item.video = item.video ?: url
                else if (medium == "audio" || type.startsWith("audio/")) { item.audio = item.audio ?: url; item.audioType = item.audioType ?: type.ifBlank { null } }
                // A media:content can hold its own thumbnail
                val depth = p.depth
                while (true) {
                    val e = p.next()
                    if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && p.depth == depth)) break
                    if (e == XmlPullParser.START_TAG) { if (p.name == "thumbnail") { item.image = item.image ?: p.getAttributeValue(null, "url"); skip(p) } else skip(p) }
                }
            }
            "group" -> {
                val depth = p.depth
                while (true) {
                    val e = p.next()
                    if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && p.depth == depth)) break
                    if (e == XmlPullParser.START_TAG) {
                        if (p.namespace == NS_MEDIA) {
                            if (p.name == "description") item.summary = item.summary ?: readText(p)
                            else readMedia(p, item)
                        } else skip(p)
                    }
                }
            }
            else -> skip(p)
        }
    }

    private fun enclosure(item: Item, url: String?, type: String?) {
        if (url.isNullOrBlank()) return
        val t = type ?: ""
        when {
            t.startsWith("image/") -> item.image = item.image ?: url
            t.startsWith("video/") -> item.video = item.video ?: url
            t.startsWith("audio/") || (t.isBlank() && Regex("\\.(mp3|m4a|aac|ogg|opus)(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)) -> {
                if (item.audio == null) { item.audio = url; item.audioType = t.ifBlank { null } }
            }
        }
    }

    /** The text inside an element. Markup inside it (Atom's xhtml content) is kept as markup. */
    private fun readText(p: XmlPullParser): String {
        val sb = StringBuilder()
        val depth = p.depth
        while (true) {
            val e = p.next()
            when (e) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(if (p.depth > depth) escapeHtml(p.text) else p.text)
                XmlPullParser.ENTITY_REF -> sb.append(p.text ?: "")
                XmlPullParser.START_TAG -> {
                    sb.append('<').append(p.name)
                    for (i in 0 until p.attributeCount) sb.append(' ').append(p.getAttributeName(i)).append("=\"")
                        .append(escapeHtml(p.getAttributeValue(i))).append('"')
                    sb.append('>')
                }
                XmlPullParser.END_TAG -> {
                    if (p.depth == depth) return sb.toString()
                    sb.append("</").append(p.name).append('>')
                }
                XmlPullParser.END_DOCUMENT -> return sb.toString()
            }
        }
    }

    private fun skip(p: XmlPullParser) {
        if (p.eventType != XmlPullParser.START_TAG) return
        var depth = 1
        while (depth != 0) {
            when (p.next()) {
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    // ---------------- JSON Feed ----------------

    private fun parseJson(text: String, baseUrl: String): ParsedFeed {
        val root = try { JSONObject(text) } catch (e: Exception) { throw NotAFeed() }
        if (!root.optString("version").contains("jsonfeed")) throw NotAFeed()
        val home = root.optString("home_page_url").ifBlank { null }
        val items = mutableListOf<ParsedStory>()
        val arr = root.optJSONArray("items")
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val item = Item()
            item.guid = o.optString("id").ifBlank { null }
            item.link = o.optString("url").ifBlank { o.optString("external_url").ifBlank { null } }
            item.title = o.optString("title").ifBlank { null }
            item.content = o.optString("content_html").ifBlank { null } ?: o.optString("content_text").ifBlank { null }?.let { "<p>" + escapeHtml(it).replace("\n\n", "</p><p>") + "</p>" }
            item.summary = o.optString("summary").ifBlank { null }
            item.image = o.optString("image").ifBlank { o.optString("banner_image").ifBlank { null } }
            item.date = parseDate(o.optString("date_published").ifBlank { o.optString("date_modified") })
            item.author = o.optJSONArray("authors")?.optJSONObject(0)?.optString("name")?.ifBlank { null }
                ?: o.optJSONObject("author")?.optString("name")?.ifBlank { null }
            o.optJSONArray("attachments")?.let { att ->
                for (j in 0 until att.length()) att.optJSONObject(j)?.let { enclosure(item, it.optString("url"), it.optString("mime_type")) }
            }
            items += finish(item, home ?: baseUrl)
        }
        return ParsedFeed(root.optString("title").ifBlank { hostOf(baseUrl) }, home, root.optString("description").ifBlank { null }, items)
    }

    // ---------------- Shared ----------------

    private val imgSrc = Regex("<img[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val youtube = Regex("(?:youtube\\.com/(?:watch\\?v=|embed/|shorts/)|youtu\\.be/)([A-Za-z0-9_-]{11})")

    private fun finish(item: Item, base: String): ParsedStory {
        val link = item.link?.trim()?.let { absolute(base, it) }
        val body = item.content ?: item.summary
        var image = item.image
        if (image == null && body != null) {
            image = imgSrc.findAll(body).map { it.groupValues[1] }
                .firstOrNull { !it.contains("feedburner") && !it.contains("pixel") && !it.contains("1x1") && !it.endsWith(".gif") }
        }
        var video = item.video
        if (video == null) {
            val id = (link?.let { youtube.find(it) } ?: body?.let { youtube.find(it) })?.groupValues?.get(1)
            if (id != null) video = "https://www.youtube.com/watch?v=$id"
        }
        val rawTitle = item.title?.let { clean(it) }.orEmpty()
        val title = rawTitle.ifBlank { body?.let { clean(it).take(90) }.orEmpty().ifBlank { "Untitled" } }
        val guid = item.guid?.ifBlank { null } ?: link ?: (title + item.date)
        return ParsedStory(
            guid = guid.take(500), url = link, title = title, author = item.author?.ifBlank { null },
            summary = item.summary, content = item.content, imageUrl = image?.let { absolute(link ?: base, it.replace("&amp;", "&")) },
            videoUrl = video?.let { absolute(link ?: base, it) }, published = item.date,
            audioUrl = item.audio?.let { absolute(link ?: base, it) }, audioType = item.audioType, audioDuration = item.duration)
    }

    /** "01:02:03", "62:03" or "3723" seconds. */
    fun parseDuration(raw: String): Int {
        val parts = raw.trim().split(':').map { it.trim().toDoubleOrNull() ?: return 0 }
        return parts.fold(0.0) { acc, v -> acc * 60 + v }.toInt()
    }

    /** Text without markup or HTML entities. */
    fun clean(s: String): String = if (s.contains('<') || s.contains('&')) Jsoup.parse(s).text().trim() else s.trim().replace(Regex("\\s+"), " ")

    private fun escapeHtml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun absolute(base: String, href: String): String = try { URL(URL(base), href.trim()).toString() } catch (e: Exception) { href }

    fun hostOf(url: String): String = try { URL(url).host.removePrefix("www.") } catch (e: Exception) { url }

    private val rfcPatterns = listOf(
        "EEE, d MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss zzz", "EEE, d MMM yyyy HH:mm Z", "EEE, d MMM yyyy HH:mm zzz",
        "d MMM yyyy HH:mm:ss Z", "d MMM yyyy HH:mm:ss zzz", "EEE, d MMM yy HH:mm:ss Z", "EEE, d MMMM yyyy HH:mm:ss Z",
        "EEE, d MMM yyyy", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd")

    /** Dates in the many shapes feeds use. 0 when it can't be read. */
    fun parseDate(raw: String?): Long {
        val s = raw?.trim()?.replace(Regex("\\s+"), " ") ?: return 0
        if (s.isEmpty()) return 0
        try { return OffsetDateTime.parse(s).toInstant().toEpochMilli() } catch (e: Exception) {}
        try { return ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() } catch (e: Exception) {}
        try { return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli() } catch (e: Exception) {}
        try { return LocalDate.parse(s).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() } catch (e: Exception) {}
        // "+0000" without a colon, as some Atom feeds write it
        try { return OffsetDateTime.parse(s.replace(Regex("([+-]\\d{2})(\\d{2})$"), "$1:$2")).toInstant().toEpochMilli() } catch (e: Exception) {}
        val cleaned = s.replace(Regex("^[A-Za-z]{3,9},? "), { m -> m.value.take(3) + ", " })
        for (pattern in rfcPatterns) {
            try {
                val f = SimpleDateFormat(pattern, Locale.US)
                f.isLenient = true
                return f.parse(cleaned)?.time ?: continue
            } catch (e: Exception) {}
        }
        return 0
    }
}
