package com.feedglance.app

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

/**
 * Feeds that have stopped working, usually because the site moved its feed. Looks on the site for the
 * feed's new address and switches to it.
 */
object FeedFixer {
    sealed class Result {
        object Working : Result()
        class Moved(val url: String) : Result()
        class NotFound(val reason: String) : Result()
    }

    /** Tries the feed again, then looks on its site (and the site's home page) for a feed that works. */
    fun find(db: Db, feed: Feed): Result {
        // Sometimes a site was only down for a while
        try {
            val r = Net.get(feed.url)
            if (FeedParser.looksLikeFeed(r.body)) { FeedParser.parse(r.body, r.url); return Result.Working }
        } catch (e: Exception) {}
        val followed = db.feedUrls()
        // The site's page, then its home page
        val places = listOfNotNull(feed.siteUrl, try { URL(feed.siteUrl ?: feed.url).let { "${it.protocol}://${it.host}/" } } catch (e: Exception) { null }).distinct()
        var reason = "The site didn't answer"
        for (place in places) {
            val found = try { Discovery.fromAddress(place) } catch (e: Exception) { reason = if (e is java.io.IOException && e.message?.startsWith("No feed") == true) "The site no longer has a feed" else Net.describe(e); continue }
            for (s in found) {
                if (s.url == feed.url || s.url in followed) continue
                try {
                    val r = Net.get(s.url)
                    if (FeedParser.parse(r.body, r.url).stories.isNotEmpty()) return Result.Moved(r.url)
                } catch (e: Exception) {}
            }
            reason = "The site no longer has a feed"
        }
        return Result.NotFound(reason)
    }

    /** Fixes the feeds it can, then says what happened. */
    fun fix(activity: AppCompatActivity, feeds: List<Feed>, done: () -> Unit) {
        if (feeds.isEmpty()) return
        val db = Db.get(activity)
        val progress = MaterialAlertDialogBuilder(activity)
            .setTitle(if (feeds.size == 1) "Looking for ${feeds[0].title}'s feed…" else "Looking for ${feeds.size} feeds…")
            .setView(CircularProgressIndicator(activity).apply { isIndeterminate = true; setPadding(0, activity.dp(20), 0, activity.dp(20)) })
            .setCancelable(false)
            .show()
        activity.lifecycleScope.launch {
            val results = withContext(Dispatchers.IO) {
                feeds.map { f ->
                    val r = find(db, f)
                    when (r) {
                        is Result.Moved -> db.setFeedUrl(f.id, r.url)
                        is Result.Working -> db.recordFetch(f.id, null, null, null)
                        else -> {}
                    }
                    f to r
                }
            }
            progress.dismiss()
            val stillBroken = results.filter { it.second is Result.NotFound }.map { it.first }
            val lines = results.joinToString("\n\n") { (f, r) ->
                f.title + "\n" + when (r) {
                    is Result.Moved -> "Moved. Now following ${FeedParser.hostOf(r.url)}${URL(r.url).path}"
                    is Result.Working -> "Working again"
                    is Result.NotFound -> r.reason
                }
            }
            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle(if (stillBroken.isEmpty()) "All fixed" else if (stillBroken.size == results.size) "Couldn't fix " + (if (results.size == 1) "it" else "them") else "Some fixed")
                .setMessage(lines)
                .setPositiveButton(if (stillBroken.isEmpty()) "Done" else "Keep trying") { _, _ -> }
            if (stillBroken.isNotEmpty()) dialog.setNegativeButton(if (stillBroken.size == 1) "Unfollow it" else "Unfollow these") { _, _ ->
                activity.lifecycleScope.launch { withContext(Dispatchers.IO) { stillBroken.forEach { db.deleteFeed(it.id) } }; done() }
            }
            dialog.setOnDismissListener { done() }
            dialog.show()
            if (results.any { it.second !is Result.NotFound }) activity.lifecycleScope.launch { Refresher.refresh(activity); done() }
        }
    }
}
