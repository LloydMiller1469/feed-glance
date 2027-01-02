package com.feedglance.app

import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {
    private val prefs by lazy { Prefs(this) }
    private val db by lazy { Db.get(this) }

    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importFeeds(uri) }
    private val backupWriter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) backUp(uri) }
    private val backupReader = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) restore(uri) }
    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri -> if (uri != null) exportFeeds(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(attrColor("colorSurface"))
        }
        val bar = LinearLayout(this).apply { setPadding(dp(8), dp(8), dp(8), 0) }
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = android.content.res.ColorStateList.valueOf(attrColor("colorOnSurface"))
            val tv = TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            setBackgroundResource(tv.resourceId)
            contentDescription = "Back"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(bar)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(40))
        }
        root.addView(NestedScrollView(this).apply { addView(content) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        build(SettingsUi(this, content))
    }

    private fun build(ui: SettingsUi) {
        ui.title("Settings", 28f)

        ui.section("Appearance")
        val themes = listOf("system", "light", "dark")
        ui.choice("Theme", listOf("Match phone", "Light", "Dark"), themes.indexOf(prefs.appTheme).coerceAtLeast(0)) {
            prefs.appTheme = themes[it]; FeedApp.applyTheme(themes[it])
        }
        if (Build.VERSION.SDK_INT >= 31) {
            ui.switch("Wallpaper colours", "Use your wallpaper's colours instead of Feed Glance teal", prefs.wallpaperColours) {
                prefs.wallpaperColours = it; recreate()
            }
        }

        val styles = listOf("cards", "compact", "magazine")
        ui.choice("Story list", listOf("Cards", "Compact", "Magazine"), styles.indexOf(prefs.listStyle).coerceAtLeast(0)) { prefs.listStyle = styles[it] }
        ui.switch("Favourites first", "Stories from your favourite feeds lead Today", prefs.favouritesFirst) { prefs.favouritesFirst = it }

        ui.section("Reading")
        val pages = listOf("app", "light", "paper", "black")
        ui.choice("Page colour", listOf("App", "Light", "Paper", "Black"), pages.indexOf(prefs.readerTheme).coerceAtLeast(0)) { prefs.readerTheme = pages[it] }
        ui.choice("Font", listOf("Serif", "Sans serif"), if (prefs.serif) 0 else 1) { prefs.serif = it == 0 }
        ui.note("Text size, spacing and margins are in the Aa panel while you read.")
        val pulls = listOf("close", "next", "off")
        ui.choice("Pull up at the end of a story", listOf("Close it", "Next story", "Off"), pulls.indexOf(prefs.pullAtEnd).coerceAtLeast(0)) { prefs.pullAtEnd = pulls[it] }
        var muteSub: TextView? = null
        muteSub = ui.row(R.drawable.ic_mute, "Mute words", muteSummary()) { MuteActivity.open(this) }
        muteRow = muteSub

        ui.section("Marking as read")
        ui.switch("When I open a story", "Mark it as read", prefs.readOnOpen) { prefs.readOnOpen = it }
        ui.switch("As I scroll past", "Stories you scroll by count as read", prefs.readOnScroll) { prefs.readOnScroll = it }
        ui.choice("Hide read stories", listOf("When I leave the list", "Straight away"), if (prefs.hideReadNow) 1 else 0) { prefs.hideReadNow = it == 1 }
        val actions = listOf("read" to "Mark read or unread", "save" to "Save for later", "none" to "Nothing")
        fun label(a: String) = actions.firstOrNull { it.first == a }?.second ?: "Nothing"
        var rightSub: TextView? = null
        var leftSub: TextView? = null
        rightSub = ui.row(R.drawable.ic_read, "Swipe right", label(prefs.swipeRight)) {
            pick("Swipe right", actions.map { it.second }, actions.indexOfFirst { it.first == prefs.swipeRight }) { i ->
                prefs.swipeRight = actions[i].first; rightSub?.text = actions[i].second
            }
        }
        leftSub = ui.row(R.drawable.ic_saved, "Swipe left", label(prefs.swipeLeft)) {
            pick("Swipe left", actions.map { it.second }, actions.indexOfFirst { it.first == prefs.swipeLeft }) { i ->
                prefs.swipeLeft = actions[i].first; leftSub?.text = actions[i].second
            }
        }
        val after = listOf(0, 1, 7, 30)
        ui.choice("Mark unread stories as read after", listOf("Never", "1 day", "1 week", "1 month"), after.indexOf(prefs.markReadAfter).coerceAtLeast(0)) {
            prefs.markReadAfter = after[it]
            lifecycleScope.launch(Dispatchers.IO) { db.autoMarkRead(after[it]) }
        }
        ui.note("Saved stories are never marked read. To set this for one feed, hold it in Your feeds.")

        ui.section("Pictures and video")
        val modes = listOf("always", "wifi", "never")
        ui.choice("Load pictures", listOf("Always", "On Wi‑Fi", "Never"), modes.indexOf(prefs.loadPictures).coerceAtLeast(0)) { prefs.loadPictures = modes[it] }
        ui.note("On mobile data with “On Wi‑Fi”, pictures show as a box you tap to load.")
        ui.switch("Play videos in the article", "Or open them in their own app", prefs.videosInline) { prefs.videosInline = it }
        ui.switch("Start videos by themselves", "Muted, only on Wi‑Fi", prefs.videosAutoplay) { prefs.videosAutoplay = it }
        ui.switch("Fetch the full article", "For feeds that only send a summary", prefs.fullArticle) { prefs.fullArticle = it }

        ui.section("Notifications and widgets")
        ui.row(R.drawable.ic_bell, "Notifications", "A daily digest, and alerts for feeds you choose") { NotifySettingsActivity.open(this) }
        ui.row(R.drawable.ic_widget, "Home screen widgets", "Today's headlines, or the top story with its picture") { addWidget() }

        ui.section("Updating")
        val hours = listOf(1, 3, 6, 0)
        ui.choice("Check for new stories", listOf("Hourly", "3 hours", "6 hours", "Manually"), hours.indexOf(prefs.refreshHours).coerceAtLeast(0)) {
            prefs.refreshHours = hours[it]; Refresher.schedule(this)
        }
        val keep = listOf(7, 30, 90)
        ui.choice("Keep stories for", listOf("1 week", "1 month", "3 months"), keep.indexOf(prefs.keepDays).let { if (it < 0) 1 else it }) { prefs.keepDays = keep[it] }
        ui.note("Saved stories are kept until you remove them. Stories and pictures you've opened stay readable offline.")

        ui.row(R.drawable.ic_external, "Opening stories", when (prefs.openIn) { "tab" -> "In a browser tab"; "browser" -> "In your browser app"; else -> "In the Feed Glance reader" }) { OpeningActivity.open(this) }
        ui.row(R.drawable.ic_offline, "Offline reading", "Download stories ahead, on Wi‑Fi") { OfflineActivity.open(this) }

        ui.section("Your feeds")
        ui.row(R.drawable.ic_sync, "Sync", Sync.account(this)?.let { a -> "With " + (Sync.services.firstOrNull { it.first == a.service }?.second ?: a.service) }
            ?: "FreshRSS, Miniflux or Feedbin") { SyncActivity.open(this) }
        ui.row(R.drawable.ic_download, "Back up", "Your feeds and saved stories, in one file") {
            backupWriter.launch("Feed Glance backup " + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + ".json")
        }
        ui.row(R.drawable.ic_upload, "Restore a backup", "On a new phone, or after starting over") { backupReader.launch(arrayOf("application/json", "application/octet-stream", "*/*")) }
        ui.row(R.drawable.ic_upload, "Import feeds", "From another reader (an OPML file)") { importer.launch(arrayOf("*/*")) }
        ui.row(R.drawable.ic_download, "Export feeds", "Save your list as an OPML file") { exporter.launch("Feed Glance feeds.opml") }

        ui.section("About and updates")
        val info = packageManager.getPackageInfo(packageName, 0)
        val build = PackageInfoCompat.getLongVersionCode(info)
        var aboutSub: TextView? = null
        var newer: Int? = null
        aboutSub = ui.row(R.drawable.ic_info, "Feed Glance", "Version ${info.versionName} · Tap to check for updates") {
            val n = newer
            if (n != null) openLink(this, UpdateCheck.DOWNLOAD)
            else {
                aboutSub?.text = "Checking…"
                lifecycleScope.launch {
                    newer = UpdateCheck.newerBuild(this@SettingsActivity)
                    aboutSub?.text = newer?.let { "Build $it is ready (you have $build) · Tap to download" } ?: "You have the latest version (build $build)"
                }
            }
        }
        ui.row(R.drawable.ic_globe, "Project page", "How it works, and what's new") { openLink(this, UpdateCheck.PAGE) }
    }

    private var muteRow: TextView? = null

    /** Asks the home screen to add a widget, where the launcher allows; otherwise explains how. */
    private fun addWidget() {
        val wm = android.appwidget.AppWidgetManager.getInstance(this)
        val options = listOf("Today's headlines" to HeadlinesWidget::class.java, "Top story" to TopStoryWidget::class.java)
        MaterialAlertDialogBuilder(this)
            .setTitle("Add a widget")
            .setItems(options.map { it.first }.toTypedArray()) { _, i ->
                val ok = wm.isRequestPinAppWidgetSupported &&
                    wm.requestPinAppWidget(android.content.ComponentName(this, options[i].second), null, null)
                if (!ok) MaterialAlertDialogBuilder(this)
                    .setMessage("Touch and hold an empty part of your home screen, choose Widgets, then find Feed Glance.")
                    .setPositiveButton("OK", null).show()
            }
            .show()
    }

    private fun muteSummary(): String = prefs.muteWords.let { w ->
        when (w.size) { 0 -> "Hide stories about things you'd rather not see"; 1 -> "Muting “${w[0]}”"; else -> "Muting ${w.size} words and phrases" }
    }

    override fun onResume() {
        super.onResume()
        muteRow?.text = muteSummary()
    }

    private fun pick(title: String, options: List<String>, selected: Int, done: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), selected) { d, which -> done(which); d.dismiss() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun backUp(uri: Uri) {
        lifecycleScope.launch {
            val problem = withContext(Dispatchers.IO) { try { Backup.write(this@SettingsActivity, uri); null } catch (e: Exception) { e.message } }
            Toast.makeText(this@SettingsActivity, problem ?: "Backed up your feeds and saved stories", Toast.LENGTH_SHORT).show()
        }
    }

    private fun restore(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { try { Backup.read(this@SettingsActivity, uri) } catch (e: Exception) { e } }
            val message = when (result) {
                is Backup.Restored -> "Restored " + (if (result.feeds == 1) "1 feed" else "${result.feeds} feeds") + " and " +
                    (if (result.saved == 1) "1 saved story" else "${result.saved} saved stories")
                is Exception -> result.message ?: "Couldn't restore that file"
                else -> ""
            }
            Toast.makeText(this@SettingsActivity, message, Toast.LENGTH_LONG).show()
            if (result is Backup.Restored && result.feeds > 0) Refresher.refresh(this@SettingsActivity)
        }
    }

    private fun importFeeds(uri: Uri) {
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) {
                try {
                    val entries = contentResolver.openInputStream(uri)?.use { Opml.read(it) } ?: emptyList()
                    val before = db.feedUrls()
                    entries.filter { it.url !in before }.onEach { db.addFeed(it.url, it.title, it.siteUrl, it.folder) }.size
                } catch (e: Exception) { -1 }
            }
            when {
                added < 0 -> Toast.makeText(this@SettingsActivity, "That file isn't an OPML list of feeds", Toast.LENGTH_LONG).show()
                added == 0 -> Toast.makeText(this@SettingsActivity, "No new feeds in that file", Toast.LENGTH_SHORT).show()
                else -> {
                    Toast.makeText(this@SettingsActivity, if (added == 1) "Imported 1 feed" else "Imported $added feeds", Toast.LENGTH_SHORT).show()
                    Refresher.refresh(this@SettingsActivity)
                }
            }
        }
    }

    private fun exportFeeds(uri: Uri) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(uri)?.use { it.write(Opml.write(db.feeds()).toByteArray()) }
                    true
                } catch (e: Exception) { false }
            }
            Toast.makeText(this@SettingsActivity, if (ok) "Exported your feeds" else "Couldn't save the file", Toast.LENGTH_SHORT).show()
        }
    }
}
