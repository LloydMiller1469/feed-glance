package com.feedglance.app

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** Plain web requests for feeds and pages. */
object Net {
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android) FeedGlance/1.0 (+https://github.com/LloydMiller1469/feed-glance)"
    private const val MAX_BYTES = 8 * 1024 * 1024

    class Response(
        val code: Int,
        val url: String,
        val body: ByteArray,
        val contentType: String?,
        val etag: String?,
        val lastModified: String?,
    ) {
        val notModified get() = code == 304
        fun text(): String = String(body, charset())
        private fun charset() = try {
            val cs = contentType?.substringAfter("charset=", "")?.substringBefore(';')?.trim('"', ' ')
            if (cs.isNullOrBlank()) Charsets.UTF_8 else charset(cs)
        } catch (e: Exception) { Charsets.UTF_8 }
    }

    /**
     * Fetches [url], following redirects (including http to https). Sends [etag] and [lastModified]
     * so an unchanged feed answers 304 without sending itself again.
     */
    fun get(url: String, etag: String? = null, lastModified: String? = null, accept: String? = null): Response {
        var current = url
        repeat(6) {
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept-Encoding", "gzip")
                conn.setRequestProperty("Accept", accept
                    ?: "application/rss+xml, application/atom+xml, application/feed+json, application/xml;q=0.9, text/xml;q=0.9, text/html;q=0.8, */*;q=0.5")
                if (etag != null) conn.setRequestProperty("If-None-Match", etag)
                if (lastModified != null) conn.setRequestProperty("If-Modified-Since", lastModified)
                val code = conn.responseCode
                if (code in 300..399 && code != 304) {
                    val location = conn.getHeaderField("Location") ?: throw IOException("Redirect without an address")
                    current = URL(URL(current), location).toString()
                    return@repeat
                }
                if (code == 304) return Response(code, current, ByteArray(0), null, etag, lastModified)
                if (code !in 200..299) throw IOException(when (code) {
                    401, 403 -> "The site refused the request ($code)"
                    404, 410 -> "Not found at this address ($code)"
                    429 -> "The site asked us to slow down (429)"
                    else -> "The site answered with an error ($code)"
                })
                val raw = conn.inputStream
                val input = if ("gzip".equals(conn.contentEncoding, true)) GZIPInputStream(raw) else raw
                val out = ByteArrayOutputStream()
                input.use {
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = it.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) throw IOException("The page is too large")
                    }
                }
                return Response(code, current, out.toByteArray(), conn.contentType,
                    conn.getHeaderField("ETag"), conn.getHeaderField("Last-Modified"))
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    /** A friendly line for an error, for the feed list. */
    fun describe(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "Couldn't reach the site"
        is java.net.SocketTimeoutException -> "The site took too long to answer"
        is javax.net.ssl.SSLException -> "Secure connection failed"
        is FeedParser.NotAFeed -> "This address isn't a feed any more"
        else -> e.message?.takeIf { it.length < 80 } ?: "Couldn't update"
    }
}
