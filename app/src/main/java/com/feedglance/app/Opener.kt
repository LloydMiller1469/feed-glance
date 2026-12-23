package com.feedglance.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Toast
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.launch

/** Where stories and links open: the Feed Glance reader, a browser tab inside the app, or the browser app. */
object Opener {
    /** A browser tab that sits inside Feed Glance, coloured to match. Falls back to the browser app. */
    fun inTab(context: Context, url: String?) {
        if (url.isNullOrBlank()) return
        try {
            val colours = CustomTabColorSchemeParams.Builder().setToolbarColor(context.attrColor("colorSurface")).build()
            CustomTabsIntent.Builder()
                .setDefaultColorSchemeParams(colours)
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_ON)
                .build()
                .launchUrl(context, Uri.parse(url))
        } catch (e: Exception) { inBrowser(context, url) }
    }

    /** The phone's browser app, even if another app (YouTube, say) claims the link. */
    fun inBrowser(context: Context, url: String?) {
        if (url.isNullOrBlank()) return
        val uri = Uri.parse(url)
        val pm = context.packageManager
        val browser = pm.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), 0)?.activityInfo?.packageName
            ?.takeIf { it != "android" }
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (browser != null) intent.setPackage(browser)
        try { context.startActivity(intent) } catch (e: Exception) { openLink(context, url) }
    }

    /** The name of the browser app, for menus ("Chrome"). */
    fun browserName(context: Context): String? = try {
        val pm = context.packageManager
        pm.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), 0)?.activityInfo
            ?.takeIf { it.packageName != "android" }?.loadLabel(pm)?.toString()
    } catch (e: Exception) { null }

    fun copy(context: Context, url: String?) {
        if (url.isNullOrBlank()) return
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Link", url))
        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
    }

    /** Where a story from this feed should open: null means the Feed Glance reader. */
    fun externalFor(context: Context, story: Story): String? {
        if (story.url == null || story.audioUrl != null) return null
        val choice = Prefs(context).openIn
        return when {
            choice == "browser" -> "browser"
            choice == "tab" -> "tab"
            story.feedExternal -> "tab"
            else -> null
        }
    }

    /** Opens a story in the browser (tab or app), and counts it as read and opened. Returns false if it belongs in the reader. */
    fun openStoryOutside(context: Context, story: Story): Boolean {
        val where = externalFor(context, story) ?: return false
        if (where == "browser") inBrowser(context, story.url) else inTab(context, story.url)
        val db = Db.get(context)
        story.read = true; story.openedAt = System.currentTimeMillis()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            db.setRead(listOf(story.id), true); db.setOpened(story.id)
        }
        return true
    }

    /** A link inside an article, pressed and held: choose where it goes. */
    fun chooser(context: Context, url: String, anchor: View? = null) {
        val browser = browserName(context)
        val items = arrayOf("Read it in Feed Glance", "Open in a browser tab", "Open in " + (browser ?: "your browser"), "Save to read later", "Copy link", "Share")
        com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
            .setTitle(Uri.parse(url).host?.removePrefix("www.") ?: url)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> ShareActivity.readNow(context, url)
                    1 -> inTab(context, url)
                    2 -> inBrowser(context, url)
                    3 -> ShareActivity.saveQuietly(context, url)
                    4 -> copy(context, url)
                    5 -> shareLink(context, "", url)
                }
            }
            .show()
    }
}
