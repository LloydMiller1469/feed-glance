package com.feedglance.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The home screen widgets: Today's headlines, and the top story with its picture. */
object Widgets {

    /** Redraws every widget, off the main thread. */
    fun update(context: Context) {
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch { try { updateNow(app) } catch (e: Exception) {} }
    }

    suspend fun updateNow(context: Context) {
        val wm = AppWidgetManager.getInstance(context) ?: return
        val headlines = wm.getAppWidgetIds(ComponentName(context, HeadlinesWidget::class.java))
        val top = wm.getAppWidgetIds(ComponentName(context, TopStoryWidget::class.java))
        if (headlines.isEmpty() && top.isEmpty()) return
        val data = load(context)
        if (headlines.isNotEmpty()) wm.updateAppWidget(headlines, headlines(context, data))
        if (top.isNotEmpty()) wm.updateAppWidget(top, top(context, data, picture(context, data.top)))
    }

    class Data(val stories: List<Story>, val unread: Int, val feeds: Int) {
        val top: Story? get() = stories.firstOrNull { it.imageUrl != null } ?: stories.firstOrNull()
    }

    fun load(context: Context): Data {
        val db = Db.get(context)
        val matcher = Prefs(context).muteMatcher()
        val unread = db.stories(Filter.UNREAD, limit = 60).filter { matcher(muteText(it)) == null }
        val counts = db.counts()
        return Data(unread, counts.unread, db.feedsWithUnread())
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(context, 10,
        Intent(context, MainActivity::class.java).putExtra("open", "today").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun openStory(context: Context, s: Story, ids: LongArray) = PendingIntent.getActivity(context, 20 + (s.id % 10_000).toInt(),
        Intent(context, ArticleActivity::class.java).putExtra("id", s.id).putExtra("ids", ids)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun headlines(context: Context, data: Data): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_headlines)
        v.setTextViewText(R.id.wCount, if (data.unread == 0) "0 new" else "${data.unread} new")
        v.setOnClickPendingIntent(R.id.wHeader, openApp(context))
        val rows = listOf(Triple(R.id.wRow1, R.id.wSource1, R.id.wTitle1), Triple(R.id.wRow2, R.id.wSource2, R.id.wTitle2),
            Triple(R.id.wRow3, R.id.wSource3, R.id.wTitle3))
        val shown = data.stories.take(3)
        val ids = shown.map { it.id }.toLongArray()
        v.setViewVisibility(R.id.wEmpty, if (shown.isEmpty()) View.VISIBLE else View.GONE)
        rows.forEachIndexed { i, (row, source, title) ->
            val s = shown.getOrNull(i)
            v.setViewVisibility(row, if (s == null) View.GONE else View.VISIBLE)
            if (s != null) {
                v.setTextViewText(source, "${s.feedTitle} · ${shortAge(s.published)}")
                v.setTextViewText(title, s.title)
                v.setOnClickPendingIntent(row, openStory(context, s, ids))
                v.setContentDescription(row, "${s.title}, ${s.feedTitle}")
            }
        }
        return v
    }

    fun top(context: Context, data: Data, picture: Bitmap?): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_top)
        val s = data.top
        if (s == null) {
            v.setTextViewText(R.id.wSource, "Feed Glance")
            v.setTextViewText(R.id.wTitle, "You're all caught up")
            v.setTextViewText(R.id.wFooter, "New stories will appear here")
            v.setOnClickPendingIntent(R.id.wRoot, openApp(context))
        } else {
            v.setTextViewText(R.id.wSource, "Top story · ${s.feedTitle} · ${shortAge(s.published)}")
            v.setTextViewText(R.id.wTitle, s.title)
            v.setTextViewText(R.id.wFooter, "${data.unread} new " + (if (data.unread == 1) "story" else "stories") +
                " · ${data.feeds} " + (if (data.feeds == 1) "feed" else "feeds"))
            v.setOnClickPendingIntent(R.id.wRoot, openStory(context, s, longArrayOf(s.id)))
        }
        if (picture != null) {
            v.setImageViewBitmap(R.id.wPicture, picture)
            v.setViewVisibility(R.id.wPicture, View.VISIBLE)
        } else {
            // No picture: the teal card, with the text still light on the dark shade
            v.setImageViewBitmap(R.id.wPicture, null)
            v.setInt(R.id.wRoot, "setBackgroundResource", R.drawable.widget_bg_dark)
        }
        return v
    }

    /** The top story's picture, cut to a sensible size for a widget. */
    suspend fun picture(context: Context, s: Story?): Bitmap? {
        val url = s?.imageUrl ?: return null
        if (!Prefs(context).picturesAllowed()) return null
        return try {
            val r = context.imageLoader.execute(ImageRequest.Builder(context).data(url).size(720, 400).allowHardware(false).build())
            (r as? SuccessResult)?.drawable?.toBitmap()?.let { b ->
                // Keep it well under the size widgets are allowed to send
                if (b.byteCount > 2_500_000) Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true) else b
            }
        } catch (e: Exception) { null }
    }
}

class HeadlinesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.update(context)
}

class TopStoryWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.update(context)
}
