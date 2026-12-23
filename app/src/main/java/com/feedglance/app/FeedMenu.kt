package com.feedglance.app

import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What you can do with one feed: mark read, rename, file in a folder, choose when it's marked read, unfollow. */
object FeedMenu {
    private val afterOptions = listOf(-1 to "Same as the app setting", 0 to "Never", 1 to "After 1 day", 7 to "After 1 week", 30 to "After 1 month")

    fun show(activity: AppCompatActivity, feed: Feed, changed: (removed: Boolean) -> Unit) {
        val db = Db.get(activity)
        val sheet = BottomSheetDialog(activity)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(28))
        }
        val ui = SettingsUi(activity, content)
        ui.title(feed.title)
        ui.note(listOfNotNull(feed.siteUrl?.let { FeedParser.hostOf(it) } ?: FeedParser.hostOf(feed.url),
            if (feed.unread > 0) "${feed.unread} unread" else null).joinToString(" · "))
        if (feed.unread > 0) ui.row(R.drawable.ic_read, "Mark all as read", null, chevron = false) {
            activity.lifecycleScope.launch {
                withContext(Dispatchers.IO) { db.setRead(db.unreadIds(feed.id), true) }
                sheet.dismiss(); changed(false)
            }
        }
        ui.row(if (feed.pinned) R.drawable.ic_pin_filled else R.drawable.ic_pin,
            if (feed.pinned) "Remove from favourites" else "Add to favourites", if (feed.pinned) null else "Shows at the top of Today", chevron = false) {
            activity.lifecycleScope.launch {
                withContext(Dispatchers.IO) { db.setPinned(feed.id, !feed.pinned) }
                sheet.dismiss(); changed(false)
            }
        }
        ui.row(R.drawable.ic_bell, if (feed.alert) "Stop alerts" else "Alert me about new stories",
            if (feed.alert) "New stories notify you straight away" else "Otherwise they wait for the digest", chevron = false) {
            sheet.dismiss()
            if (!feed.alert && !Notify.allowed(activity)) NotifySettingsActivity.open(activity)
            else activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.setAlert(feed.id, !feed.alert) }; changed(false) }
        }
        if (feed.lastError != null) ui.row(R.drawable.ic_search, "Find its new address", "It isn't working: ${feed.lastError}", chevron = false) {
            sheet.dismiss(); FeedFixer.fix(activity, listOf(feed)) { changed(false) }
        }
        ui.row(R.drawable.ic_edit, "Rename", feed.title) {
            sheet.dismiss()
            ask(activity, "Rename feed", feed.title) { name ->
                if (name.isNotBlank()) activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.renameFeed(feed.id, name.trim()) }; changed(false) }
            }
        }
        ui.row(R.drawable.ic_folder, "Folder", feed.folder.ifBlank { "Not in a folder" }) {
            sheet.dismiss()
            chooseFolder(activity, feed) { changed(false) }
        }
        val current = afterOptions.firstOrNull { it.first == feed.markReadAfter }?.second ?: "Same as the app setting"
        ui.row(R.drawable.ic_clock, "Mark unread stories as read", current) {
            sheet.dismiss()
            val labels = afterOptions.map { it.second }.toTypedArray()
            MaterialAlertDialogBuilder(activity)
                .setTitle("Mark unread stories as read")
                .setSingleChoiceItems(labels, afterOptions.indexOfFirst { it.first == feed.markReadAfter }.coerceAtLeast(0)) { d, which ->
                    activity.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { db.setMarkReadAfter(feed.id, afterOptions[which].first); db.autoMarkRead(Prefs(activity).markReadAfter) }
                        changed(false)
                    }
                    d.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        if (feed.siteUrl != null) ui.row(R.drawable.ic_globe, "Open website", FeedParser.hostOf(feed.siteUrl)) { openLink(activity, feed.siteUrl) }
        ui.switch("Open stories in the browser", "For sites that read better on their own pages", feed.openExternal) { on ->
            activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.setOpenExternal(feed.id, on) } }
        }
        ui.row(R.drawable.ic_chart, "Insights", "How often it posts, and how much you read") { sheet.dismiss(); InsightsActivity.open(activity, feed.id) }
        ui.row(R.drawable.ic_trash, "Unfollow", null, chevron = false, danger = true) {
            sheet.dismiss()
            confirmUnfollow(activity, feed) { changed(true) }
        }
        sheet.setContentView(NestedScrollView(activity).apply { addView(content) })
        sheet.show()
    }

    fun confirmUnfollow(activity: AppCompatActivity, feed: Feed, done: () -> Unit) {
        val db = Db.get(activity)
        MaterialAlertDialogBuilder(activity)
            .setTitle("Unfollow ${feed.title}?")
            .setMessage("Its stories leave your lists. Stories you saved from it are removed too.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Unfollow") { _, _ ->
                activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.deleteFeed(feed.id) }; done() }
            }
            .show()
    }

    /** Tick the feeds to keep at the top of Today. */
    fun pickFavourites(activity: AppCompatActivity, done: () -> Unit) {
        val db = Db.get(activity)
        activity.lifecycleScope.launch {
            val feeds = withContext(Dispatchers.IO) { db.feeds() }.sortedBy { it.title.lowercase() }
            if (feeds.isEmpty()) return@launch
            val checked = feeds.map { it.pinned }.toBooleanArray()
            MaterialAlertDialogBuilder(activity)
                .setTitle("Favourite feeds")
                .setMultiChoiceItems(feeds.map { it.title }.toTypedArray(), checked) { _, which, on -> checked[which] = on }
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Done") { _, _ ->
                    activity.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { feeds.forEachIndexed { i, f -> if (f.pinned != checked[i]) db.setPinned(f.id, checked[i]) } }
                        done()
                    }
                }
                .show()
        }
    }

    private fun chooseFolder(activity: AppCompatActivity, feed: Feed, done: () -> Unit) {
        val db = Db.get(activity)
        val folders = db.folders()
        val labels = (listOf("Not in a folder") + folders + "New folder…").toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle("Folder for ${feed.title}")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.setFolder(feed.id, "") }; done() }
                    labels.size - 1 -> ask(activity, "New folder", "") { name ->
                        if (name.isNotBlank()) activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.setFolder(feed.id, name) }; done() }
                    }
                    else -> activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.setFolder(feed.id, folders[which - 1]) }; done() }
                }
            }
            .show()
    }

    fun ask(activity: AppCompatActivity, title: String, start: String, done: (String) -> Unit) {
        val field = EditText(activity).apply { setText(start); setSelection(start.length); isSingleLine = true }
        val box = FrameLayout(activity).apply {
            setPadding(activity.dp(24), activity.dp(8), activity.dp(24), 0)
            addView(field)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ -> done(field.text.toString()) }
            .show()
    }
}
