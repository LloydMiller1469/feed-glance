package com.feedglance.app

import android.content.Context
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Sync with a feed service, so your feeds and what you've read and saved match other apps and devices.
 * Supports FreshRSS (and other servers with the Google Reader API), Miniflux and Feedbin.
 * Without sync, Feed Glance fetches feeds itself and everything stays on the phone.
 */
object Sync {
    class Account(val service: String, val server: String, val user: String, val secret: String)

    class RemoteFeed(val id: String, val url: String, val title: String, val siteUrl: String?, val folder: String)
    class RemoteEntry(val feedId: String, val story: ParsedStory)

    interface Service {
        fun login()
        fun feeds(): List<RemoteFeed>
        fun subscribe(url: String): String?
        fun unsubscribe(feedId: String)
        fun entries(since: Long): List<RemoteEntry>
        fun unreadIds(): Set<String>
        fun savedIds(): Set<String>
        fun mark(ids: List<String>, action: String)
    }

    val services = listOf("freshrss" to "FreshRSS", "miniflux" to "Miniflux", "feedbin" to "Feedbin")

    // The account lives in its own settings file, which isn't included in backups
    private fun store(context: Context) = context.getSharedPreferences("feedglance_sync", Context.MODE_PRIVATE)

    fun account(context: Context): Account? {
        val p = store(context)
        val service = p.getString("service", null) ?: return null
        return Account(service, p.getString("server", "") ?: "", p.getString("user", "") ?: "", p.getString("secret", "") ?: "")
    }

    fun enabled(context: Context) = account(context) != null
    fun lastSync(context: Context) = store(context).getLong("last", 0)
    fun lastError(context: Context): String? = store(context).getString("error", null)

    fun service(a: Account): Service = when (a.service) {
        "miniflux" -> Miniflux(a)
        "feedbin" -> Feedbin(a)
        else -> GReader(a)
    }

    /** Checks the details work, then keeps them. The first sync happens straight after. */
    fun signIn(context: Context, account: Account) {
        service(account).login()
        store(context).edit().putString("service", account.service).putString("server", account.server.trimEnd('/'))
            .putString("user", account.user).putString("secret", account.secret).putLong("last", 0).remove("error").apply()
    }

    /** Stops syncing. Your feeds and stories stay on the phone. */
    fun signOut(context: Context) {
        store(context).edit().clear().apply()
        Db.get(context).forgetRemote()
    }

    /**
     * One round: send what changed here, bring in feeds and new stories, then match read and saved.
     * Returns the ids of new unread stories.
     */
    fun run(context: Context): List<Long> {
        val account = account(context) ?: return emptyList()
        val db = Db.get(context)
        val s = service(account)
        try {
            s.login()
            // 1. What changed here
            val pending = db.pending()
            val done = mutableListOf<Long>()
            for ((action, items) in pending.groupBy { it.action }) {
                try {
                    if (action == "unsubscribe") items.forEach { s.unsubscribe(it.remoteId) }
                    else s.mark(items.map { it.remoteId }, action)
                    done += items.map { it.id }
                } catch (e: Exception) {}
            }
            db.clearPending(done)

            // 2. Feeds: the service's list wins, and feeds you followed here are added there
            val remote = s.feeds()
            val remoteIds = remote.map { it.id }.toSet()
            for (f in db.feeds()) {
                if (f.remoteId == null) {
                    val id = try { s.subscribe(f.url) } catch (e: Exception) { null }
                    if (id != null) db.setFeedRemote(f.id, id)
                } else if (f.remoteId !in remoteIds) db.deleteFeed(f.id, queue = false)
            }
            val local = HashMap<String, Long>()
            for (r in remote) {
                val id = db.feedIdByRemote(r.id) ?: db.addFeed(r.url, r.title, r.siteUrl, r.folder, r.id)
                local[r.id] = id
            }

            // 3. New stories
            val last = lastSync(context)
            val since = if (last > 0) last - 3600_000 else System.currentTimeMillis() - 14 * Db.DAY
            val added = mutableListOf<Long>()
            for ((feedId, entries) in s.entries(since).groupBy { it.feedId }) {
                val localId = local[feedId] ?: continue
                added += db.insertStories(localId, entries.map { it.story }, firstFetch = false)
            }

            // 4. Read and saved, as the service has them
            db.applyRemoteState(s.unreadIds(), s.savedIds())
            for (id in local.values) db.recordFetch(id, null, null, null)
            store(context).edit().putLong("last", System.currentTimeMillis()).remove("error").apply()
            return added
        } catch (e: Exception) {
            store(context).edit().putString("error", describe(e)).apply()
            return emptyList()
        }
    }

    fun describe(e: Exception): String = when {
        e is AuthError -> "The server didn't accept those details"
        e.message?.contains("Unable to resolve host") == true -> "Couldn't find that server"
        e is java.net.SocketTimeoutException -> "The server took too long to answer"
        e is java.net.ConnectException -> "Couldn't connect to that server"
        else -> e.message ?: "Something went wrong"
    }

    class AuthError : IOException("The server didn't accept those details")

    // ---------------- HTTP ----------------

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private fun call(method: String, url: String, headers: Map<String, String>, body: RequestBody? = null): String {
        val b = Request.Builder().url(url).header("User-Agent", Net.USER_AGENT)
        headers.forEach { (k, v) -> b.header(k, v) }
        b.method(method, body ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody(null) else null)
        client.newCall(b.build()).execute().use { r ->
            if (r.code == 401 || r.code == 403) throw AuthError()
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("The server answered with an error (${r.code})")
            return text
        }
    }

    private fun json(o: Any) = o.toString().toRequestBody(JSON)

    private val iso: SimpleDateFormat get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    private fun parseIso(s: String?): Long = if (s.isNullOrBlank()) 0 else FeedParser.parseDate(s)

    // ---------------- FreshRSS and other Google Reader servers ----------------

    private class GReader(val a: Account) : Service {
        private val base = a.server.trimEnd('/').let { if (it.contains("/api/greader.php")) it else "$it/api/greader.php" }
        private var auth: String? = null
        private var token: String? = null
        private fun headers() = mapOf("Authorization" to "GoogleLogin auth=${auth ?: ""}")

        override fun login() {
            if (auth != null) return
            val text = call("POST", "$base/accounts/ClientLogin", emptyMap(),
                FormBody.Builder().add("Email", a.user).add("Passwd", a.secret).build())
            auth = text.lines().firstOrNull { it.startsWith("Auth=") }?.removePrefix("Auth=") ?: throw AuthError()
        }

        private fun writeToken(): String = token ?: call("GET", "$base/reader/api/0/token", headers()).trim().also { token = it }

        override fun feeds(): List<RemoteFeed> {
            val subs = JSONObject(call("GET", "$base/reader/api/0/subscription/list?output=json", headers())).optJSONArray("subscriptions") ?: JSONArray()
            return (0 until subs.length()).map { i ->
                val o = subs.getJSONObject(i)
                val folder = o.optJSONArray("categories")?.optJSONObject(0)?.optString("label").orEmpty()
                RemoteFeed(o.getString("id"), o.optString("url"), o.optString("title"), o.optString("htmlUrl").ifBlank { null }, folder)
            }
        }

        override fun subscribe(url: String): String? {
            val r = JSONObject(call("POST", "$base/reader/api/0/subscription/quickadd", headers(),
                FormBody.Builder().add("quickadd", url).add("T", writeToken()).build()))
            return r.optString("streamId").ifBlank { null }
        }

        override fun unsubscribe(feedId: String) {
            call("POST", "$base/reader/api/0/subscription/edit", headers(),
                FormBody.Builder().add("ac", "unsubscribe").add("s", feedId).add("T", writeToken()).build())
        }

        /** Item ids come as "tag:google.com,2005:reader/item/<16 hex digits>"; we keep the short, decimal form. */
        private fun shortId(id: String): String =
            if (id.startsWith("tag:")) java.lang.Long.parseUnsignedLong(id.substringAfterLast('/'), 16).toString() else id

        private fun longId(id: String) = "tag:google.com,2005:reader/item/%016x".format(id.toLong())

        override fun entries(since: Long): List<RemoteEntry> {
            val out = mutableListOf<RemoteEntry>()
            var continuation: String? = null
            repeat(10) {
                val url = "$base/reader/api/0/stream/contents/user/-/state/com.google/reading-list?output=json&n=250&ot=${since / 1000}" +
                    (continuation?.let { "&c=$it" } ?: "")
                val page = JSONObject(call("GET", url, headers()))
                val items = page.optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) {
                    val o = items.getJSONObject(i)
                    val categories = o.optJSONArray("categories")?.let { c -> (0 until c.length()).map { c.getString(it) } } ?: emptyList()
                    val link = o.optJSONArray("canonical")?.optJSONObject(0)?.optString("href")
                        ?: o.optJSONArray("alternate")?.optJSONObject(0)?.optString("href")
                    val enclosure = o.optJSONArray("enclosure")?.let { e -> (0 until e.length()).map { e.getJSONObject(it) } } ?: emptyList()
                    val audio = enclosure.firstOrNull { it.optString("type").startsWith("audio") }
                    val image = enclosure.firstOrNull { it.optString("type").startsWith("image") }?.optString("href")
                    val id = shortId(o.getString("id"))
                    out += RemoteEntry(o.optJSONObject("origin")?.optString("streamId").orEmpty(), ParsedStory(
                        guid = "sync:$id", url = link, title = FeedParser.clean(o.optString("title")).ifBlank { "Untitled" },
                        author = o.optString("author").ifBlank { null },
                        summary = o.optJSONObject("summary")?.optString("content"), content = o.optJSONObject("content")?.optString("content"),
                        imageUrl = image, videoUrl = null, published = o.optLong("published") * 1000,
                        audioUrl = audio?.optString("href"), audioType = audio?.optString("type"),
                        remoteId = id, read = categories.any { it.endsWith("/state/com.google/read") },
                        saved = categories.any { it.endsWith("/state/com.google/starred") }))
                }
                continuation = page.optString("continuation").ifBlank { null } ?: return out
            }
            return out
        }

        private fun ids(stream: String, exclude: String? = null): Set<String> {
            val url = "$base/reader/api/0/stream/items/ids?output=json&n=10000&s=$stream" + (exclude?.let { "&xt=$it" } ?: "")
            val refs = JSONObject(call("GET", url, headers())).optJSONArray("itemRefs") ?: JSONArray()
            return (0 until refs.length()).map { shortId(refs.getJSONObject(it).getString("id")) }.toSet()
        }

        override fun unreadIds() = ids("user/-/state/com.google/reading-list", "user/-/state/com.google/read")
        override fun savedIds() = ids("user/-/state/com.google/starred")

        override fun mark(ids: List<String>, action: String) {
            val (key, tag) = when (action) {
                "read" -> "a" to "user/-/state/com.google/read"; "unread" -> "r" to "user/-/state/com.google/read"
                "save" -> "a" to "user/-/state/com.google/starred"; else -> "r" to "user/-/state/com.google/starred"
            }
            for (chunk in ids.chunked(200)) {
                val form = FormBody.Builder().add(key, tag).add("T", writeToken())
                chunk.forEach { form.add("i", longId(it)) }
                call("POST", "$base/reader/api/0/edit-tag", headers(), form.build())
            }
        }
    }

    // ---------------- Miniflux ----------------

    private class Miniflux(val a: Account) : Service {
        private val base = a.server.trimEnd('/').removeSuffix("/v1")
        // An API key goes in the password box; a username with a password also works
        private fun headers() = if (a.user.isBlank()) mapOf("X-Auth-Token" to a.secret)
            else mapOf("Authorization" to Credentials.basic(a.user, a.secret))

        override fun login() { call("GET", "$base/v1/me", headers()) }

        override fun feeds(): List<RemoteFeed> {
            val arr = JSONArray(call("GET", "$base/v1/feeds", headers()))
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                RemoteFeed(o.getLong("id").toString(), o.optString("feed_url"), o.optString("title"), o.optString("site_url").ifBlank { null },
                    o.optJSONObject("category")?.optString("title")?.takeIf { it != "All" }.orEmpty())
            }
        }

        override fun subscribe(url: String): String? {
            val cats = JSONArray(call("GET", "$base/v1/categories", headers()))
            val body = JSONObject().put("feed_url", url)
            if (cats.length() > 0) body.put("category_id", cats.getJSONObject(0).getLong("id"))
            return JSONObject(call("POST", "$base/v1/feeds", headers(), json(body))).optLong("feed_id").takeIf { it > 0 }?.toString()
        }

        override fun unsubscribe(feedId: String) { call("DELETE", "$base/v1/feeds/$feedId", headers()) }

        private fun entryList(query: String): List<JSONObject> {
            val out = mutableListOf<JSONObject>()
            var offset = 0
            repeat(20) {
                val page = JSONObject(call("GET", "$base/v1/entries?$query&limit=250&offset=$offset", headers()))
                val arr = page.optJSONArray("entries") ?: JSONArray()
                for (i in 0 until arr.length()) out += arr.getJSONObject(i)
                offset += arr.length()
                if (arr.length() < 250 || offset >= page.optInt("total")) return out
            }
            return out
        }

        override fun entries(since: Long) = entryList("after=${since / 1000}&order=published_at&direction=desc").map { o ->
            val enclosures = o.optJSONArray("enclosures")?.let { e -> (0 until e.length()).map { e.getJSONObject(it) } } ?: emptyList()
            val audio = enclosures.firstOrNull { it.optString("mime_type").startsWith("audio") }
            val image = enclosures.firstOrNull { it.optString("mime_type").startsWith("image") }?.optString("url")
            RemoteEntry(o.getLong("feed_id").toString(), ParsedStory(
                guid = "sync:${o.getLong("id")}", url = o.optString("url").ifBlank { null }, title = o.optString("title").ifBlank { "Untitled" },
                author = o.optString("author").ifBlank { null }, summary = null, content = o.optString("content"),
                imageUrl = image, videoUrl = null, published = parseIso(o.optString("published_at")),
                audioUrl = audio?.optString("url"), audioType = audio?.optString("mime_type"),
                remoteId = o.getLong("id").toString(), read = o.optString("status") == "read", saved = o.optBoolean("starred")))
        }

        override fun unreadIds() = entryList("status=unread").map { it.getLong("id").toString() }.toSet()
        override fun savedIds() = entryList("starred=true").map { it.getLong("id").toString() }.toSet()

        override fun mark(ids: List<String>, action: String) {
            when (action) {
                "read", "unread" -> call("PUT", "$base/v1/entries", headers(),
                    json(JSONObject().put("entry_ids", JSONArray(ids.map { it.toLong() })).put("status", action)))
                else -> for (id in ids) {
                    // Miniflux toggles the star, so only toggle the ones that differ
                    val starred = JSONObject(call("GET", "$base/v1/entries/$id", headers())).optBoolean("starred")
                    if (starred != (action == "save")) call("PUT", "$base/v1/entries/$id/bookmark", headers())
                }
            }
        }
    }

    // ---------------- Feedbin ----------------

    private class Feedbin(val a: Account) : Service {
        private val base = a.server.ifBlank { "https://api.feedbin.com" }.trimEnd('/').removeSuffix("/v2") + "/v2"
        private fun headers() = mapOf("Authorization" to Credentials.basic(a.user, a.secret))

        override fun login() { call("GET", "$base/authentication.json", headers()) }

        override fun feeds(): List<RemoteFeed> {
            val tags = JSONArray(call("GET", "$base/taggings.json", headers()))
            val folders = (0 until tags.length()).associate { tags.getJSONObject(it).let { t -> t.getLong("feed_id").toString() to t.optString("name") } }
            val arr = JSONArray(call("GET", "$base/subscriptions.json", headers()))
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val id = o.getLong("feed_id").toString()
                RemoteFeed(id, o.optString("feed_url"), o.optString("title"), o.optString("site_url").ifBlank { null }, folders[id].orEmpty())
            }
        }

        override fun subscribe(url: String): String? =
            JSONObject(call("POST", "$base/subscriptions.json", headers(), json(JSONObject().put("feed_url", url))))
                .optLong("feed_id").takeIf { it > 0 }?.toString()

        override fun unsubscribe(feedId: String) {
            val arr = JSONArray(call("GET", "$base/subscriptions.json", headers()))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.getLong("feed_id").toString() == feedId) call("DELETE", "$base/subscriptions/${o.getLong("id")}.json", headers())
            }
        }

        override fun entries(since: Long): List<RemoteEntry> {
            val out = mutableListOf<RemoteEntry>()
            val sinceText = iso.format(Date(since))
            for (page in 1..20) {
                val arr = JSONArray(call("GET", "$base/entries.json?since=$sinceText&per_page=100&page=$page&include_enclosure=true", headers()))
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val enc = o.optJSONObject("enclosure")
                    val audioUrl = enc?.optString("enclosure_url")?.takeIf { enc.optString("enclosure_type").startsWith("audio") }
                    out += RemoteEntry(o.getLong("feed_id").toString(), ParsedStory(
                        guid = "sync:${o.getLong("id")}", url = o.optString("url").ifBlank { null }, title = o.optString("title").ifBlank { "Untitled" },
                        author = o.optString("author").ifBlank { null }, summary = o.optString("summary").ifBlank { null },
                        content = o.optString("content"), imageUrl = null, videoUrl = null, published = parseIso(o.optString("published")),
                        audioUrl = audioUrl, audioType = enc?.optString("enclosure_type"),
                        audioDuration = enc?.optString("itunes_duration")?.let { FeedParser.parseDuration(it) } ?: 0,
                        remoteId = o.getLong("id").toString()))
                }
                if (arr.length() < 100) break
            }
            return out
        }

        private fun idList(path: String): Set<String> {
            val arr = JSONArray(call("GET", "$base/$path", headers()))
            return (0 until arr.length()).map { arr.getLong(it).toString() }.toSet()
        }

        override fun unreadIds() = idList("unread_entries.json")
        override fun savedIds() = idList("starred_entries.json")

        override fun mark(ids: List<String>, action: String) {
            for (chunk in ids.chunked(1000)) {
                val nums = JSONArray(chunk.map { it.toLong() })
                when (action) {
                    "read" -> call("POST", "$base/unread_entries/delete.json", headers(), json(JSONObject().put("unread_entries", nums)))
                    "unread" -> call("POST", "$base/unread_entries.json", headers(), json(JSONObject().put("unread_entries", nums)))
                    "save" -> call("POST", "$base/starred_entries.json", headers(), json(JSONObject().put("starred_entries", nums)))
                    else -> call("POST", "$base/starred_entries/delete.json", headers(), json(JSONObject().put("starred_entries", nums)))
                }
            }
        }
    }
}
