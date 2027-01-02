package com.feedglance.app

import android.content.Context
import android.net.ConnectivityManager

/** The app's settings. Kept in one small file that Android also backs up. */
class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("feedglance", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    private fun bool(key: String, def: Boolean) = p.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) = p.edit().putBoolean(key, v).apply()
    private fun str(key: String, def: String) = p.getString(key, def) ?: def
    private fun setStr(key: String, v: String) = p.edit().putString(key, v).apply()
    private fun int(key: String, def: Int) = p.getInt(key, def)
    private fun setInt(key: String, v: Int) = p.edit().putInt(key, v).apply()

    // Appearance
    /** "system", "light" or "dark". */
    var appTheme: String get() = str("appTheme", "system"); set(v) = setStr("appTheme", v)
    /** Android 12+: take colours from the wallpaper instead of Feed Glance teal. */
    var wallpaperColours: Boolean get() = bool("wallpaperColours", false); set(v) = setBool("wallpaperColours", v)

    // Reading
    /** Article text size in percent. */
    var textSize: Int get() = int("textSize", 100); set(v) = setInt("textSize", v)
    var serif: Boolean get() = bool("serif", true); set(v) = setBool("serif", v)

    // Marking as read
    var readOnOpen: Boolean get() = bool("readOnOpen", true); set(v) = setBool("readOnOpen", v)
    var readOnScroll: Boolean get() = bool("readOnScroll", false); set(v) = setBool("readOnScroll", v)
    /** Hide read stories from the Unread list straight away, rather than when you leave it. */
    var hideReadNow: Boolean get() = bool("hideReadNow", false); set(v) = setBool("hideReadNow", v)
    /** "read", "save" or "none". */
    var swipeRight: String get() = str("swipeRight", "read"); set(v) = setStr("swipeRight", v)
    var swipeLeft: String get() = str("swipeLeft", "save"); set(v) = setStr("swipeLeft", v)
    /** Days after which unread stories are marked read; 0 = never. */
    var markReadAfter: Int get() = int("markReadAfter", 7); set(v) = setInt("markReadAfter", v)

    // Pictures and video
    /** "always", "wifi" or "never". */
    var loadPictures: String get() = str("loadPictures", "always"); set(v) = setStr("loadPictures", v)
    var videosInline: Boolean get() = bool("videosInline", true); set(v) = setBool("videosInline", v)
    var videosAutoplay: Boolean get() = bool("videosAutoplay", false); set(v) = setBool("videosAutoplay", v)
    var fullArticle: Boolean get() = bool("fullArticle", true); set(v) = setBool("fullArticle", v)

    // Updating
    /** Hours between background checks; 0 = only when you refresh. */
    var refreshHours: Int get() = int("refreshHours", 3); set(v) = setInt("refreshHours", v)
    var keepDays: Int get() = int("keepDays", 30); set(v) = setInt("keepDays", v)

    // List style and favourites
    /** "cards", "compact" or "magazine". */
    var listStyle: String get() = str("listStyle", "cards"); set(v) = setStr("listStyle", v)
    var favouritesFirst: Boolean get() = bool("favouritesFirst", true); set(v) = setBool("favouritesFirst", v)

    // Reader page
    /** "app", "light", "paper" or "black". */
    var readerTheme: String get() = str("readerTheme", "app"); set(v) = setStr("readerTheme", v)
    /** "compact", "normal" or "airy". */
    var lineSpacing: String get() = str("lineSpacing", "normal"); set(v) = setStr("lineSpacing", v)
    /** "narrow", "normal" or "wide". */
    var margins: String get() = str("margins", "normal"); set(v) = setStr("margins", v)
    var speechRate: Float get() = p.getFloat("speechRate", 1f); set(v) = p.edit().putFloat("speechRate", v).apply()
    var audioRate: Float get() = p.getFloat("audioRate", 1f); set(v) = p.edit().putFloat("audioRate", v).apply()

    // Mute words
    var muteWords: List<String>
        get() = str("muteWords", "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = setStr("muteWords", v.joinToString("\n"))
    var muteWholeWords: Boolean get() = bool("muteWholeWords", true); set(v) = setBool("muteWholeWords", v)
    /** Show muted stories dimmed instead of hiding them. */
    var muteDim: Boolean get() = bool("muteDim", false); set(v) = setBool("muteDim", v)

    /** Checks text against the mute words; returns the first word it mentions, or null. Built once per list. */
    fun muteMatcher(): (String) -> String? = wordMatcher(muteWords, muteWholeWords)

    /** Words that send an alert when any feed mentions them. */
    var alertWords: List<String>
        get() = str("alertWords", "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = setStr("alertWords", v.joinToString("\n"))

    fun alertMatcher(): (String) -> String? = wordMatcher(alertWords, true)

    private fun wordMatcher(words: List<String>, whole: Boolean): (String) -> String? {
        if (words.isEmpty()) return { null }
        val patterns = words.map { w ->
            w to if (whole) Regex("(?i)(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])") else null
        }
        return { text -> patterns.firstOrNull { (w, re) -> re?.containsMatchIn(text) ?: text.contains(w, ignoreCase = true) }?.first }
    }

    /** Today shows one folder ("" = all of them). */
    var todayFolder: String? get() = p.getString("todayFolder", null); set(v) = p.edit().putString("todayFolder", v).apply()
    /** "any", "short" (under 4 minutes) or "long" (10 minutes or more). */
    var lengthFilter: String get() = str("lengthFilter", "any"); set(v) = setStr("lengthFilter", v)
    /** Where stories open: "reader", "tab" (a browser tab inside the app) or "browser". */
    var openIn: String get() = str("openIn", "reader"); set(v) = setStr("openIn", v)
    /** Long-press a link in an article to choose where it opens. */
    var linkChooser: Boolean get() = bool("linkChooser", true); set(v) = setBool("linkChooser", v)
    /** When Feed Glance started noting which stories you open (insights only count from then). */
    var historySince: Long
        get() = p.getLong("historySince", 0L).let { if (it == 0L) System.currentTimeMillis().also { now -> p.edit().putLong("historySince", now).apply() } else it }
        set(v) = p.edit().putLong("historySince", v).apply()
    /** Feeds you said to keep, when Feed Glance suggested unfollowing them, and when. */
    fun insightDismissed(feedId: Long): Boolean = p.getLong("keep_$feedId", 0L) > System.currentTimeMillis() - 90 * 86_400_000L
    fun dismissInsight(feedId: Long) = p.edit().putLong("keep_$feedId", System.currentTimeMillis()).apply()

    /** At the end of a story, a second pull up: "close", "next" (the next story) or "off". */
    var pullAtEnd: String get() = str("pullAtEnd", "close"); set(v) = setStr("pullAtEnd", v)

    /** Today and Saved: oldest stories at the top instead of newest. Feeds can choose their own. */
    var oldestFirst: Boolean get() = bool("oldestFirst", false); set(v) = setBool("oldestFirst", v)

    // Notifications
    var digestOn: Boolean get() = bool("digestOn", false); set(v) = setBool("digestOn", v)
    /** Minutes after midnight. */
    var digestTime: Int get() = int("digestTime", 7 * 60); set(v) = setInt("digestTime", v)
    /** Monday first: "1111100" = weekdays. */
    var digestDays: String get() = str("digestDays", "1111111"); set(v) = setStr("digestDays", v)
    var quietOn: Boolean get() = bool("quietOn", true); set(v) = setBool("quietOn", v)
    var quietStart: Int get() = int("quietStart", 22 * 60); set(v) = setInt("quietStart", v)
    var quietEnd: Int get() = int("quietEnd", 7 * 60); set(v) = setInt("quietEnd", v)

    var lastDigest: Long get() = p.getLong("lastDigest", 0); set(v) = p.edit().putLong("lastDigest", v).apply()
    /** Alerts that arrived during quiet hours. */
    var waitingAlerts: List<Long>
        get() = str("waitingAlerts", "").split(',').mapNotNull { it.toLongOrNull() }
        set(v) = setStr("waitingAlerts", v.distinct().takeLast(50).joinToString(","))

    /** Whether it's quiet hours right now. */
    fun isQuietNow(): Boolean {
        if (!quietOn) return false
        val c = java.util.Calendar.getInstance()
        val now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        return if (quietStart <= quietEnd) now in quietStart until quietEnd else now >= quietStart || now < quietEnd
    }

    // Offline reading
    var downloadAhead: Boolean get() = bool("downloadAhead", false); set(v) = setBool("downloadAhead", v)
    var downloadPictures: Boolean get() = bool("downloadPictures", true); set(v) = setBool("downloadPictures", v)
    var downloadDays: Int get() = int("downloadDays", 7); set(v) = setInt("downloadDays", v)
    var lastDownload: Long get() = p.getLong("lastDownload", 0); set(v) = p.edit().putLong("lastDownload", v).apply()

    /** Whether pictures should load right now, given the setting and the connection. */
    fun picturesAllowed(): Boolean = when (loadPictures) {
        "never" -> false
        "wifi" -> !metered()
        else -> true
    }

    fun metered(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return cm.isActiveNetworkMetered
    }
}
