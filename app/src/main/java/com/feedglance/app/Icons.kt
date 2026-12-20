package com.feedglance.app

import org.jsoup.Jsoup
import java.net.URL

/** Finds a site's own little logo: the icon it gives phones, or its favicon. */
object Icons {
    fun find(feed: Feed): String? {
        val site = feed.siteUrl ?: feed.url
        val origin = try { URL(site).let { "${it.protocol}://${it.host}" } } catch (e: Exception) { return null }
        if ("youtube.com" in origin) return null
        val page = try { Net.get(origin, accept = "text/html") } catch (e: Exception) { null }
        if (page != null) {
            val doc = Jsoup.parse(page.text(), page.url)
            val candidates = doc.select("link[rel~=(?i)(apple-touch-icon|icon)][href]").mapNotNull { el ->
                val href = el.absUrl("href").ifBlank { return@mapNotNull null }
                if (href.endsWith(".svg", true) || el.attr("type").contains("svg")) return@mapNotNull null
                val size = el.attr("sizes").substringBefore('x').toIntOrNull() ?: if ("apple" in el.attr("rel")) 180 else 16
                href to size
            }
            // Big enough to look sharp, but prefer a real icon over nothing
            candidates.maxByOrNull { (_, size) -> if (size > 256) 256 - size / 100 else size }?.let { return it.first }
        }
        for (path in listOf("/apple-touch-icon.png", "/favicon.ico")) {
            try {
                val r = Net.get(origin + path, accept = "image/*")
                if (r.body.size > 100 && (r.contentType?.startsWith("image") == true || path.endsWith(".ico"))) return r.url
            } catch (e: Exception) {}
        }
        return null
    }
}
