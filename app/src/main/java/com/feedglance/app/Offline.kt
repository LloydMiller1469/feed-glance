package com.feedglance.app

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

/**
 * Reading without a connection: new stories' full articles (and, if you like, their pictures) are downloaded
 * ahead, on Wi‑Fi while the phone charges. The reader then takes pictures from the download cache.
 */
object Offline {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    /** Sets up (or cancels) downloading ahead. */
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        if (!Prefs(context).downloadAhead) { wm.cancelUniqueWork("offline"); return }
        val req = PeriodicWorkRequestBuilder<OfflineWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build())
            .build()
        wm.enqueueUniquePeriodicWork("offline", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** "Download now": any connection, straight away. */
    fun now(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork("offline-now", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<OfflineWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }

    /** Downloads what's worth having offline. Returns how many stories were fetched. */
    suspend fun download(context: Context): Int = withContext(Dispatchers.IO) {
        if (Refresher.offline) return@withContext 0
        _running.value = true
        try {
            val prefs = Prefs(context)
            val db = Db.get(context)
            var fetched = 0
            for (s in db.toDownload(prefs.downloadDays)) {
                var body = listOfNotNull(s.fullContent, s.content, s.summary).maxByOrNull { Readable.textLength(it) }
                if (s.fullContent == null && Readable.textLength(body) < 900 && s.url != null) {
                    try {
                        val res = Net.get(s.url, accept = "text/html,application/xhtml+xml")
                        val full = Readable.extract(res.text(), res.url)
                        if (full != null && Readable.textLength(full) > Readable.textLength(body) + 200) {
                            db.setFullContent(s.id, full); body = full; fetched++
                        }
                    } catch (e: Exception) {}
                }
                if (prefs.downloadPictures) {
                    val pictures = listOfNotNull(s.imageUrl) + picturesIn(body, s.url)
                    for (url in pictures.distinct().take(8)) {
                        try {
                            context.imageLoader.execute(ImageRequest.Builder(context).data(url)
                                .memoryCachePolicy(CachePolicy.DISABLED).size(1600).build())
                        } catch (e: Exception) {}
                    }
                }
            }
            prefs.lastDownload = System.currentTimeMillis()
            fetched
        } finally { _running.value = false }
    }

    private fun picturesIn(html: String?, base: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        return try {
            Jsoup.parseBodyFragment(html, base ?: "").select("img[src]").map { it.absUrl("src").ifBlank { it.attr("src") } }
                .filter { it.startsWith("http") }
        } catch (e: Exception) { emptyList() }
    }

    /** A picture for the reader from the download cache, so articles you downloaded show their pictures offline. */
    @OptIn(ExperimentalCoilApi::class)
    fun response(context: Context, request: WebResourceRequest): WebResourceResponse? {
        if (request.method != "GET") return null
        val url = request.url.toString()
        if (!url.startsWith("http")) return null
        val accept = request.requestHeaders["Accept"] ?: ""
        val looksLikePicture = accept.startsWith("image/") || Regex("\\.(jpe?g|png|webp|gif|avif)(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)
        if (!looksLikePicture) return null
        val cache = context.imageLoader.diskCache ?: return null
        return try {
            cache.openSnapshot(url)?.use { snap ->
                val bytes = snap.data.toFile().readBytes()
                val type = when {
                    url.contains(".png", true) -> "image/png"; url.contains(".webp", true) -> "image/webp"
                    url.contains(".gif", true) -> "image/gif"; else -> "image/jpeg"
                }
                WebResourceResponse(type, null, bytes.inputStream())
            }
        } catch (e: Exception) { null }
    }

    /** Stories readable offline and the space their text and the picture cache take. */
    fun stats(context: Context): Triple<Int, Long, Long> {
        val (count, textBytes) = Db.get(context).offlineStats()
        val pictures = context.imageLoader.diskCache?.size ?: 0L
        return Triple(count, textBytes, pictures)
    }

    @OptIn(ExperimentalCoilApi::class)
    fun clear(context: Context) {
        Db.get(context).clearDownloads()
        context.imageLoader.diskCache?.clear()
    }
}

class OfflineWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Offline.download(applicationContext)
        return Result.success()
    }
}
