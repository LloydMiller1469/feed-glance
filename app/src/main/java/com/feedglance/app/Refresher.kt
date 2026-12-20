package com.feedglance.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Checks every feed for new stories. */
object Refresher {
    private val lock = Mutex()
    private val _running = MutableStateFlow(false)
    /** True while a refresh is under way, for the spinning refresh button. */
    val running: StateFlow<Boolean> = _running

    /** Turned on by the emulator test so it never waits on the network. */
    @Volatile var offline = false

    /** Refreshes all feeds (or just [only]) and returns how many new stories arrived. */
    suspend fun refresh(context: Context, only: Long? = null): Int = withContext(Dispatchers.IO) {
        if (offline) return@withContext 0
        lock.withLock {
            _running.value = true
            try {
                val db = Db.get(context)
                val prefs = Prefs(context)
                val gate = Semaphore(4)
                val newIds = if (Sync.enabled(context)) {
                    // The sync service fetches the feeds; we bring in what it has
                    Sync.run(context)
                } else {
                    val feeds = db.feeds().filter { only == null || it.id == only }
                    coroutineScope {
                        feeds.map { f -> async { gate.withPermit { refreshOne(db, f) } } }.awaitAll().flatten()
                    }
                }
                db.autoMarkRead(prefs.markReadAfter)
                db.prune(prefs.keepDays)
                // Site icons for feeds that don't have one yet (a few at a time)
                coroutineScope {
                    db.feedsNeedingIcons().take(12).map { f -> async { gate.withPermit { db.setIcon(f.id, Icons.find(f)) } } }.awaitAll()
                }
                afterRefresh(context, newIds)
                newIds.size
            } finally {
                _running.value = false
            }
        }
    }

    /** What happens once new stories are in: alerts, widgets and downloads. */
    private suspend fun afterRefresh(context: Context, newIds: List<Long>) {
        try { Notify.alertFor(context, newIds) } catch (e: Exception) {}
        try { Widgets.updateNow(context) } catch (e: Exception) {}
    }

    private fun refreshOne(db: Db, f: Feed): List<Long> = try {
        val (etag, lastModified) = db.fetchInfo(f.id)
        val res = Net.get(f.url, etag, lastModified)
        if (res.notModified) {
            db.recordFetch(f.id, etag, lastModified, null)
            emptyList()
        } else {
            val parsed = FeedParser.parse(res.body, res.url)
            val ids = db.insertStories(f.id, parsed.stories.take(200), firstFetch = f.lastFetch == 0L)
            db.recordFetch(f.id, res.etag, res.lastModified, null, if (f.siteUrl == null) parsed.siteUrl else null)
            ids
        }
    } catch (e: Exception) {
        db.recordFetch(f.id, null, null, Net.describe(e))
        emptyList()
    }

    /** Sets up (or cancels) the background check, every [Prefs.refreshHours] hours. */
    fun schedule(context: Context) {
        val hours = Prefs(context).refreshHours
        val wm = WorkManager.getInstance(context)
        if (hours <= 0) { wm.cancelUniqueWork("refresh"); return }
        val req = PeriodicWorkRequestBuilder<RefreshWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Refresher.refresh(applicationContext)
        return Result.success()
    }
}
