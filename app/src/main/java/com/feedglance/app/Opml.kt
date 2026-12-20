package com.feedglance.app

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

/** Moving your list of feeds in and out, in the OPML format every feed reader understands. */
object Opml {
    data class Entry(val url: String, val title: String, val siteUrl: String?, val folder: String)

    fun read(input: InputStream): List<Entry> {
        val p = Xml.newPullParser()
        p.setInput(input, null)
        val out = mutableListOf<Entry>()
        // One entry per open <outline>: its name if it's a folder, null if it's a feed
        val stack = ArrayList<String?>()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && p.name.equals("outline", true)) {
                val url = p.getAttributeValue(null, "xmlUrl")
                val title = p.getAttributeValue(null, "title") ?: p.getAttributeValue(null, "text") ?: ""
                if (url.isNullOrBlank()) stack.add(title)
                else {
                    out += Entry(url.trim(), title, p.getAttributeValue(null, "htmlUrl"), stack.lastOrNull { it != null } ?: "")
                    stack.add(null)
                }
            } else if (event == XmlPullParser.END_TAG && p.name.equals("outline", true)) {
                if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
            }
            event = p.next()
        }
        return out
    }

    fun write(feeds: List<Feed>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n  <head><title>Feed Glance</title></head>\n  <body>\n")
        for ((folder, list) in feeds.groupBy { it.folder }) {
            val indent = if (folder.isBlank()) "    " else "      "
            if (folder.isNotBlank()) sb.append("    <outline text=\"").append(esc(folder)).append("\" title=\"").append(esc(folder)).append("\">\n")
            for (f in list) {
                sb.append(indent).append("<outline type=\"rss\" text=\"").append(esc(f.title)).append("\" title=\"").append(esc(f.title))
                    .append("\" xmlUrl=\"").append(esc(f.url)).append('"')
                if (f.siteUrl != null) sb.append(" htmlUrl=\"").append(esc(f.siteUrl)).append('"')
                sb.append("/>\n")
            }
            if (folder.isNotBlank()) sb.append("    </outline>\n")
        }
        sb.append("  </body>\n</opml>\n")
        return sb.toString()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
