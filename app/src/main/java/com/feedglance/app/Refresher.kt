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
                val feeds = db.feeds().filter { only == null || it.id == only }
                val gate = Semaphore(4)
                val added = coroutineScope {
                    feeds.map { f -> async { gate.withPermit { refreshOne(db, f) } } }.awaitAll().sum()
                }
                db.autoMarkRead(prefs.markReadAfter)
                db.prune(prefs.keepDays)
                added
            } finally {
                _running.value = false
            }
        }
    }

    private fun refreshOne(db: Db, f: Feed): Int = try {
        val (etag, lastModified) = db.fetchInfo(f.id)
        val res = Net.get(f.url, etag, lastModified)
        if (res.notModified) {
            db.recordFetch(f.id, etag, lastModified, null)
            0
        } else {
            val parsed = FeedParser.parse(res.body, res.url)
            val n = db.insertStories(f.id, parsed.stories.take(200), firstFetch = f.lastFetch == 0L)
            db.recordFetch(f.id, res.etag, res.lastModified, null, if (f.siteUrl == null) parsed.siteUrl else null)
            n
        }
    } catch (e: Exception) {
        db.recordFetch(f.id, null, null, Net.describe(e))
        0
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
