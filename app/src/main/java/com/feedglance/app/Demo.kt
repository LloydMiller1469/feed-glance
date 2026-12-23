package com.feedglance.app

import android.content.Context
import android.webkit.WebResourceResponse
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Sample feeds and stories for the emulator test, so it can check every screen without the network.
 * Their pictures come from the app's own files, at addresses under https://feedglance.app/demo/.
 */
object Demo {
    private const val BASE = "https://feedglance.app/demo/"
    private const val H = 3_600_000L

    fun isDemo(url: String) = url.startsWith(BASE)

    /** The picture or file behind a demo address, from the app's assets. */
    fun asset(context: Context, url: String): ByteArray? = try {
        context.assets.open("demo/" + url.removePrefix(BASE).substringBefore('?')).use { it.readBytes() }
    } catch (e: Exception) { null }

    /** For the reader's web page. */
    fun webResponse(context: Context, url: String): WebResourceResponse? =
        asset(context, url)?.let { WebResourceResponse("image/jpeg", null, it.inputStream()) }

    /** For pictures in lists and the viewer. */
    fun interceptor(context: Context) = Interceptor { chain ->
        val req = chain.request()
        val url = req.url.toString()
        val bytes = if (isDemo(url)) asset(context, url) else null
        if (bytes == null) chain.proceed(req)
        else Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(bytes.toResponseBody("image/jpeg".toMediaType())).build()
    }

    fun seed(context: Context) {
        val db = Db.get(context)
        db.clearAll()
        val now = System.currentTimeMillis()
        fun feed(slug: String, title: String, folder: String): Long {
            val id = db.addFeed("${BASE}$slug.xml", title, "https://$slug.example", folder)
            db.recordFetch(id, null, null, null)
            return id
        }
        val openWeb = feed("openweb", "Open Web Weekly", "Tech and making")
        val maker = feed("dailymaker", "Daily Maker", "Tech and making")
        val pixel = feed("pixelpaper", "Pixel and Paper", "Tech and making")
        val field = feed("fieldnotes", "Field Notes", "Outdoors")
        val sky = feed("skysignal", "Sky and Signal", "Outdoors")
        val kitchen = feed("kitchen", "Kitchen Science", "Food")

        fun story(feed: Long, guid: String, title: String, hoursAgo: Double, body: String, image: String? = null,
                  video: String? = null, author: String? = null) {
            db.insertStories(feed, listOf(ParsedStory(guid, "https://$guid.example/story", title, author, null, body,
                image?.let { BASE + it }, video, now - (hoursAgo * H).toLong())), firstFetch = false)
        }

        story(openWeb, "small-websites", "Small websites are having a moment again", 2.0, SMALL_WEBSITES, "hero.jpg", author = "Thandi Mokoena")
        story(field, "tomatoes", "A year of growing tomatoes on a balcony, in numbers and mistakes", 4.0,
            "<p>Twelve plants, three varieties and one very determined pigeon. Here's what worked, and what I'd do differently.</p>", "tomato.jpg")
        story(sky, "space-station", "How to spot the space station from your back garden this week", 5.0,
            "<p>It crosses the evening sky several times this week. You don't need a telescope: just a clear view to the west.</p>",
            "space.jpg", video = "https://www.youtube.com/watch?v=aqz-KE-bpKQ")
        story(maker, "e-reader", "Building a tiny weather display out of an old e-reader", 7.0,
            "<p>An e-reader's screen uses almost no power when it isn't changing, which makes it perfect for a display that updates every half hour.</p>")
        story(kitchen, "dough", "Why resting dough actually matters", 9.0,
            "<p>Give gluten time and it does the work for you. We tested rests from five minutes to a whole night.</p>")
        story(pixel, "fonts", "Five free fonts that work well for long reading", 27.0,
            "<p>Comfortable reading on a screen comes down to a few things: generous spacing, open letter shapes and a size that suits the device.</p>", author = "Ana Ruiz")
        story(pixel, "colour", "Choosing colours that still work in dark mode", 50.0,
            "<p>A colour that looks calm on white can glow on black. Here's how to pick pairs that hold up in both.</p>")

        story(maker, "soil-sensor", "A soil sensor for the balcony garden", 26.0,
            "<p>It tells me when the tomatoes need water, before they start to droop. Here's the parts list and the code.</p>")
        story(sky, "geminids", "The Geminids peak this weekend: where to look", 30.0,
            "<p>The best meteor shower of the year peaks on Saturday night. Find somewhere dark and look east after ten.</p>")
        story(openWeb, "link-pages", "Five link pages we loved this month", 33.0,
            "<p>From a potter in Durban to a cycling club in Leeds: small sites with a lot of personality.</p>")
        story(field, "compost", "Composting in a flat, without the smell", 52.0,
            "<p>A bokashi bin under the sink turned out to be the answer. Two months in, the herbs have never been happier.</p>")
        story(pixel, "crypto-art", "What happened to all that crypto art?", 60.0,
            "<p>Three years on, we asked artists who sold their work as tokens what they make now.</p>")

        // A podcast, with one episode half listened to and one played
        val show = feed("smallwebshow", "The Small Web Show", "")
        fun episode(guid: String, title: String, hoursAgo: Double, minutes: Int, body: String) {
            db.insertStories(show, listOf(ParsedStory(guid = guid, url = "https://$guid.example/episode", title = title, author = "Thandi Mokoena",
                summary = null, content = body, imageUrl = null, videoUrl = null, published = now - (hoursAgo * H).toLong(),
                audioUrl = "asset:///demo/episode.m4a", audioType = "audio/mp4", audioDuration = minutes * 60)), firstFetch = false)
        }
        episode("ep42", "#42 Why personal websites are back", 3.0, 48,
            "<p>We talk to three people who rebuilt their homepages this year, and why a feed is the quietest way to keep up.</p>")
        episode("ep41", "#41 Building a blog in an afternoon", 24.0 * 8, 36,
            "<p>From an empty folder to a published site with a feed, in one sitting. Tools, templates and the bits we got stuck on.</p>")
        episode("ep40", "#40 The quiet joy of RSS", 24.0 * 15, 52,
            "<p>A love letter to the feed reader, with listeners' favourite feeds and the stories behind them.</p>")
        db.stories(Filter.ALL, show).forEach { s ->
            if (s.title.startsWith("#41")) { db.setAudioPosition(s.id, 18 * 60_000L + 4_000); db.setRead(listOf(s.id), false) }
            if (s.title.startsWith("#40")) db.setRead(listOf(s.id), true)
        }

        // The same story from a second feed (it shows once, with "also in"), and a feed that stopped working days ago
        db.insertStories(pixel, listOf(ParsedStory("pp-small", "https://www.small-websites.example/story/?utm_source=rss", "Small websites are back",
            null, null, "<p>A short note pointing to Open Web Weekly's piece.</p>", null, null, now - (3 * H).toLong())), firstFetch = false)
        db.recordFetch(kitchen, null, null, "Couldn't reach the site")
        db.writableDatabase.execSQL("UPDATE feeds SET error_since = ? WHERE id = ?", arrayOf<Any>(now - 4 * 24 * H.toLong(), kitchen))

        // A longer read, so reading times show
        val longText = (1..14).joinToString("") {
            "<p>Weather stations are a lovely first project: a sensor, a small board and a screen. This one reads temperature, humidity and " +
            "pressure every ten minutes, keeps a day of history and draws a simple chart, all on a screen that only uses power when it changes. " +
            "The case is printed in two parts and the whole thing runs for weeks on a single charge, which is the part people ask about most.</p>"
        }
        story(maker, "station-guide", "A complete guide to a solar-powered weather station", 6.0, longText)

        // A history: stories you opened earlier
        listOf("Why resting dough%", "Five link pages%", "The Geminids%").forEachIndexed { i, t ->
            db.writableDatabase.execSQL("UPDATE stories SET opened_at = ?, read = 1 WHERE title LIKE ?", arrayOf<Any>(now - (i * 9 + 1) * H, t))
        }

        // Eight weeks of Daily Maker that you mostly skipped, so its insights suggest unfollowing
        val busy = (1..26).map { n ->
            ParsedStory("maker-old-$n", "https://maker.example/old/$n", "Maker notes, part $n", null, null, "<p>Notes.</p>", null, null, now - (n * 2 + 1) * 24 * H)
        }
        db.insertStories(maker, busy, firstFetch = false)
        db.writableDatabase.execSQL("UPDATE stories SET read = 1 WHERE feed_id = ? AND guid LIKE 'maker-old-%'", arrayOf<Any>(maker))
        db.writableDatabase.execSQL("UPDATE stories SET opened_at = ? WHERE feed_id = ? AND guid = 'maker-old-20'", arrayOf<Any>(now - 40 * 24 * H, maker))
        db.writableDatabase.execSQL("UPDATE feeds SET added_at = ? WHERE id = ?", arrayOf<Any>(now - 70 * 24 * H, maker))
        Prefs(context).historySince = now - 70 * 24 * H

        // Site icons for some feeds (the rest show their letter), and two favourites
        for ((id, slug) in listOf(openWeb to "openweb", sky to "skysignal", maker to "dailymaker", kitchen to "kitchen")) {
            db.setIcon(id, "${BASE}icon-$slug.png")
        }
        db.setIcon(field, null); db.setIcon(pixel, null); db.setIcon(show, null)
        db.setPinned(sky, true); db.setPinned(openWeb, true)

        // A read story and a saved one, as they'd be after a little use
        db.stories(Filter.ALL).forEach { s ->
            if (s.title.startsWith("Why resting dough")) db.setRead(listOf(s.id), true)
            if (s.title.startsWith("Choosing colours")) { db.setSaved(s.id, true); db.setRead(listOf(s.id), true) }
        }
    }

    private val SMALL_WEBSITES = """
<p>For years the advice was simple: post where the people are. Now a growing number of writers are doing the opposite, moving their work back to small sites they own and letting readers come to them.</p>
<blockquote><p>A feed is the quietest way to say: tell me when you write something new.</p></blockquote>
<p>What makes it work is an old, plain idea. Almost every blog still publishes a feed, and a reader app turns dozens of them into one calm list, with no algorithm deciding what you see.</p>
<p>To see what that looks like, we visited three people who rebuilt their homepages this year.</p>
<iframe src="https://www.youtube.com/embed/aqz-KE-bpKQ" width="560" height="315"></iframe>
<p>None of them use anything fancy: a single page, a list of links, and a feed so friends can follow along.</p>
<figure><img src="${BASE}links.jpg" alt="A link page with stacked buttons"><figcaption>A link page: everything in one place.</figcaption></figure>
<figure><img src="${BASE}homepage.jpg" alt="A personal homepage"><figcaption>A homepage with a short introduction and recent posts.</figcaption></figure>
<h2>Why now?</h2>
<p>Partly it's tiredness with feeds that change their rules. Partly it's that making a small site has become easy again, with tools that turn a folder of notes into a website in minutes.</p>
<p>And readers have noticed. Feed reader apps report more people subscribing to individual writers rather than big publications, and newsletters increasingly offer a feed as well as email.</p>
<p>If you'd like to try it, start small: one page about you, and somewhere to post when you have something to say. The feed comes for free.</p>
"""
}
