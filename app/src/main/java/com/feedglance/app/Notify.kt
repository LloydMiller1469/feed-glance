package com.feedglance.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Notifications: a daily digest at a time you choose, and straight-away alerts for feeds you pick.
 * Alerts that arrive in quiet hours wait until they end.
 */
@android.annotation.SuppressLint("MissingPermission")   // every post checks allowed() first
object Notify {
    const val DIGEST = "digest"
    const val ALERTS = "alerts"
    private const val DIGEST_ID = 1
    private const val ACTION_READ = "com.feedglance.app.READ"
    private const val ACTION_SAVE = "com.feedglance.app.SAVE"
    private const val ACTION_READ_ALL = "com.feedglance.app.READ_ALL"

    fun channels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(DIGEST, "Daily digest", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Your morning glance: the best of your feeds, once a day"
        })
        nm.createNotificationChannel(NotificationChannel(ALERTS, "New story alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "New stories from feeds you asked to hear about straight away"
        })
    }

    fun allowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun openToday(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).putExtra("open", "today").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun openStory(context: Context, id: Long, ids: LongArray): PendingIntent = PendingIntent.getActivity(context, id.toInt(),
        Intent(context, ArticleActivity::class.java).putExtra("id", id).putExtra("ids", ids).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(context: Context, what: String, ids: LongArray, notification: Int): PendingIntent = PendingIntent.getBroadcast(context,
        (what.hashCode() * 31 + notification),
        Intent(context, NotifyActions::class.java).setAction(what).putExtra("ids", ids).putExtra("notification", notification),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    // ---------------- Digest ----------------

    /** Sets the next digest for the chosen time and days (or cancels it). */
    fun scheduleDigest(context: Context) {
        val prefs = Prefs(context)
        val wm = WorkManager.getInstance(context)
        if (!prefs.digestOn) { wm.cancelUniqueWork("digest"); return }
        val delay = nextDigest(prefs) - System.currentTimeMillis()
        wm.enqueueUniqueWork("digest", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<DigestWorker>().setInitialDelay(delay.coerceAtLeast(0), TimeUnit.MILLISECONDS).build())
    }

    /** When the next digest is due: the chosen time, on the next chosen day. */
    fun nextDigest(prefs: Prefs, from: Long = System.currentTimeMillis()): Long {
        val days = prefs.digestDays
        val c = Calendar.getInstance().apply {
            timeInMillis = from
            set(Calendar.HOUR_OF_DAY, prefs.digestTime / 60); set(Calendar.MINUTE, prefs.digestTime % 60)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= from + 60_000) c.add(Calendar.DAY_OF_YEAR, 1)
        repeat(8) {
            // Monday is the first letter of digestDays
            val index = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7
            if (days.getOrNull(index) == '1') return c.timeInMillis
            c.add(Calendar.DAY_OF_YEAR, 1)
        }
        return c.timeInMillis
    }

    /** Posts the digest: how many new stories, and a few headlines (favourites first). */
    fun postDigest(context: Context): Boolean {
        if (!allowed(context)) return false
        val db = Db.get(context)
        val prefs = Prefs(context)
        val matcher = prefs.muteMatcher()
        val unread = db.stories(Filter.UNREAD, limit = 300).filter { matcher(muteText(it)) == null }
        if (unread.isEmpty()) return false
        val since = prefs.lastDigest.takeIf { it > 0 } ?: (System.currentTimeMillis() - Db.DAY)
        val fresh = unread.filter { it.published > since }.ifEmpty { unread }
        val feeds = fresh.map { it.feedId }.distinct().size
        val top = (fresh.filter { it.feedPinned } + fresh.filter { !it.feedPinned }).take(5)
        val title = "${fresh.size} new " + (if (fresh.size == 1) "story" else "stories") + " from $feeds " + (if (feeds == 1) "feed" else "feeds")
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        for (s in top) style.addLine(bold(s.feedTitle, s.title))
        if (fresh.size > top.size) style.setSummaryText("and ${fresh.size - top.size} more")
        val ids = fresh.map { it.id }.toLongArray()
        val n = NotificationCompat.Builder(context, DIGEST)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.notification))
            .setContentTitle(title)
            .setContentText(top.firstOrNull()?.title)
            .setSubText("Your morning glance".takeIf { prefs.digestTime < 12 * 60 } ?: "Your daily glance")
            .setStyle(style)
            .setContentIntent(openToday(context))
            .setAutoCancel(true)
            .addAction(0, "Open Today", openToday(context))
            .addAction(0, "Mark all read", action(context, ACTION_READ_ALL, ids, DIGEST_ID))
            .build()
        NotificationManagerCompat.from(context).notify(DIGEST_ID, n)
        prefs.lastDigest = System.currentTimeMillis()
        return true
    }

    private fun bold(source: String, title: String): CharSequence {
        val sb = android.text.SpannableStringBuilder(source)
        sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, sb.length, 0)
        sb.append("  ").append(title)
        return sb
    }

    // ---------------- Alerts ----------------

    /** New stories have arrived: alert for the feeds that want it, or keep them for after quiet hours. */
    fun alertFor(context: Context, newIds: List<Long>) {
        if (newIds.isEmpty()) return
        val db = Db.get(context)
        val prefs = Prefs(context)
        val alertFeeds = db.feeds().filter { it.alert }.map { it.id }.toSet()
        if (alertFeeds.isEmpty() && prefs.alertWords.isEmpty()) return
        val muted = prefs.muteMatcher()
        val words = prefs.alertMatcher()
        // Stories from feeds you asked to hear about, and any story that mentions one of your alert words
        val stories = newIds.mapNotNull { db.story(it) }.filter { s ->
            !s.read && muted(muteText(s)) == null && (s.feedId in alertFeeds || words(muteText(s)) != null)
        }
        if (stories.isEmpty()) return
        if (prefs.isQuietNow()) {
            prefs.waitingAlerts = prefs.waitingAlerts + stories.map { it.id }
            val c = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, prefs.quietEnd / 60); set(Calendar.MINUTE, prefs.quietEnd % 60); set(Calendar.SECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }
            WorkManager.getInstance(context).enqueueUniqueWork("alerts-wait", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<WaitingAlertsWorker>().setInitialDelay(c.timeInMillis - System.currentTimeMillis(), TimeUnit.MILLISECONDS).build())
            return
        }
        post(context, stories)
    }

    fun postWaiting(context: Context) {
        val prefs = Prefs(context)
        val ids = prefs.waitingAlerts
        prefs.waitingAlerts = emptyList()
        val db = Db.get(context)
        post(context, ids.mapNotNull { db.story(it) }.filter { !it.read })
    }

    /** For the emulator test: an alert for a story that mentions an alert word. */
    fun testKeywordAlert(context: Context) {
        val words = Prefs(context).alertMatcher()
        val s = Db.get(context).stories(Filter.UNREAD).firstOrNull { words(muteText(it)) != null } ?: return
        post(context, listOf(s))
    }

    /** For the emulator test: an alert for one story. */
    fun testAlert(context: Context) {
        val s = Db.get(context).stories(Filter.UNREAD).firstOrNull { it.feedPinned && it.imageUrl == null } ?: return
        post(context, listOf(s))
    }

    private fun post(context: Context, stories: List<Story>) {
        if (!allowed(context) || stories.isEmpty()) return
        val nm = NotificationManagerCompat.from(context)
        // A handful at most; more than that becomes one summary
        val words = Prefs(context).alertMatcher()
        for (s in stories.take(4)) {
            val id = 1000 + (s.id % 100_000).toInt()
            val text = plainText(s.summary ?: s.content)?.take(300)
            val word = words(muteText(s))
            val n = NotificationCompat.Builder(context, ALERTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(context.getColor(R.color.notification))
                .setSubText(if (word != null) "${s.feedTitle} · mentions “$word”" else s.feedTitle)
                .setContentTitle(s.title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setWhen(s.published).setShowWhen(true)
                .setGroup("alerts")
                .setContentIntent(openStory(context, s.id, longArrayOf(s.id)))
                .setAutoCancel(true)
                .addAction(0, "Mark read", action(context, ACTION_READ, longArrayOf(s.id), id))
                .addAction(0, "Save", action(context, ACTION_SAVE, longArrayOf(s.id), id))
                .build()
            nm.notify(id, n)
        }
        if (stories.size > 4) {
            nm.notify(999, NotificationCompat.Builder(context, ALERTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(context.getColor(R.color.notification))
                .setContentTitle("${stories.size} new stories")
                .setContentText(stories.map { it.feedTitle }.distinct().joinToString(", "))
                .setGroup("alerts").setGroupSummary(true)
                .setContentIntent(openToday(context)).setAutoCancel(true)
                .build())
        }
    }

    /** The buttons on notifications. */
    suspend fun handle(context: Context, intent: Intent) = withContext(Dispatchers.IO) {
        val ids = intent.getLongArrayExtra("ids")?.toList() ?: return@withContext
        val db = Db.get(context)
        when (intent.action) {
            ACTION_READ, ACTION_READ_ALL -> db.setRead(ids, true)
            ACTION_SAVE -> ids.forEach { db.setSaved(it, true) }
        }
        NotificationManagerCompat.from(context).cancel(intent.getIntExtra("notification", 0))
        Widgets.update(context)
    }
}

class NotifyActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            try { Notify.handle(context, intent) } catch (e: Exception) {} finally { pending.finish() }
        }
    }
}

class DigestWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Fresh stories first, if it's been a while
        if (System.currentTimeMillis() - (Db.get(applicationContext).feeds().maxOfOrNull { it.lastFetch } ?: 0) > 30 * 60_000) {
            try { Refresher.refresh(applicationContext) } catch (e: Exception) {}
        }
        withContext(Dispatchers.IO) { Notify.postDigest(applicationContext) }
        Notify.scheduleDigest(applicationContext)
        return Result.success()
    }
}

class WaitingAlertsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        withContext(Dispatchers.IO) { Notify.postWaiting(applicationContext) }
        return Result.success()
    }
}
