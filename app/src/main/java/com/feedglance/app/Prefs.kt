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
