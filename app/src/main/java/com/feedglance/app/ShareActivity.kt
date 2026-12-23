package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.progressindicator.CircularProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

/**
 * A web page shared to Feed Glance from another app: save it to read later, follow the site, or read it now.
 */
class ShareActivity : AppCompatActivity() {

    /** What Feed Glance found on the page. */
    class Page(val url: String, val title: String, val site: String?, val html: String?, val image: String?)

    companion object {
        fun fetch(url: String): Page {
            val res = Net.get(url, accept = "text/html,application/xhtml+xml")
            val doc = Jsoup.parse(res.text(), res.url)
            fun meta(vararg names: String) = names.firstNotNullOfOrNull { n ->
                doc.selectFirst("meta[property=$n], meta[name=$n]")?.attr("content")?.trim()?.ifBlank { null }
            }
            val title = meta("og:title", "twitter:title") ?: doc.title().ifBlank { null } ?: res.url
            val site = meta("og:site_name") ?: FeedParser.hostOf(res.url)
            val image = meta("og:image", "twitter:image")?.let { FeedParser.absolute(res.url, it) }
            return Page(res.url, title, site, Readable.extract(res.text(), res.url), image)
        }

        /** Opens a link in the Feed Glance reader. */
        fun readNow(context: Context, url: String) {
            val app = context.applicationContext
            Toast.makeText(context, "Getting the page…", Toast.LENGTH_SHORT).show()
            CoroutineScope(Dispatchers.Main).launch {
                val id = withContext(Dispatchers.IO) {
                    try { val p = fetch(url); Db.get(app).addLink(p.url, p.title, p.site, p.html, p.image, saved = false) } catch (e: Exception) { null }
                }
                if (id == null) Opener.inTab(context, url) else ArticleActivity.open(context, id, longArrayOf(id))
            }
        }

        /** Saves a link to Saved, without asking anything. */
        fun saveQuietly(context: Context, url: String) {
            val app = context.applicationContext
            CoroutineScope(Dispatchers.Main).launch {
                val ok = withContext(Dispatchers.IO) {
                    try { val p = fetch(url); Db.get(app).addLink(p.url, p.title, p.site, p.html, p.image, saved = true); true }
                    catch (e: Exception) { Db.get(app).addLink(url, url, FeedParser.hostOf(url), null, null, saved = true); true }
                }
                if (ok) Toast.makeText(app, "Saved to read later", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private lateinit var page: Deferred<Page?>
    private lateinit var feeds: Deferred<List<FeedSuggestion>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = Regex("https?://\\S+").find(text)?.value?.trimEnd('.', ',', ')', '"')
        if (url == null) {
            // Not a link: look for it in Discover instead
            startActivity(Intent(this, MainActivity::class.java).putExtra("open", "discover").putExtra("q", text.trim()))
            finish(); return
        }
        page = lifecycleScope.async(Dispatchers.IO) { try { fetch(url) } catch (e: Exception) { null } }
        feeds = lifecycleScope.async(Dispatchers.IO) { try { Discovery.fromAddress(url) } catch (e: Exception) { emptyList() } }
        show(url, intent.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    private fun show(url: String, subject: String?) {
        val sheet = BottomSheetDialog(this)
        sheet.setOnDismissListener { if (!isChangingConfigurations) finish() }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(28)) }

        // What was shared
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), dp(12)) }
        top.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply { text = "Shared to Feed Glance"; textSize = 13f; setTextColor(attrColor("colorOnSurfaceVariant")) })
        val title = TextView(this).apply {
            text = subject?.takeIf { it.isNotBlank() } ?: url; textSize = 16f; maxLines = 3
            setTextColor(attrColor("colorOnSurface")); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        texts.addView(title)
        texts.addView(TextView(this).apply { text = FeedParser.hostOf(url); textSize = 13f; setTextColor(attrColor("colorOnSurfaceVariant")) })
        top.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(top)

        fun option(icon: Int, label: String, sub: String, primary: Boolean, click: (View) -> Unit): Pair<View, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = getDrawable(R.drawable.rounded_20)
                backgroundTintList = ColorStateList.valueOf(attrColor(if (primary) "colorPrimary" else "colorSurfaceContainerHigh"))
                isClickable = true; isFocusable = true
                setOnClickListener(click)
            }
            val fg = attrColor(if (primary) "colorOnPrimary" else "colorOnSurface")
            row.addView(ImageView(this).apply {
                setImageResource(icon); imageTintList = ColorStateList.valueOf(fg)
                background = getDrawable(R.drawable.circle)
                backgroundTintList = ColorStateList.valueOf(if (primary) 0x33FFFFFF else attrColor("colorSecondaryContainer"))
                setPadding(dp(11), dp(11), dp(11), dp(11))
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })
            val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            t.addView(TextView(this).apply { text = label; textSize = 16f; setTextColor(fg); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) })
            val s = TextView(this).apply { text = sub; textSize = 13f; setTextColor(fg); alpha = 0.85f }
            t.addView(s)
            row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            Motion.press(row)
            col.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            return row to s
        }

        option(R.drawable.ic_saved, "Save to read later", "Kept in Saved, with the full article, even offline", true) { v ->
            Haptics.confirm(v)
            busy(v)
            lifecycleScope.launch {
                val p = page.await()
                withContext(Dispatchers.IO) { Db.get(this@ShareActivity).addLink(p?.url ?: url, p?.title ?: subject ?: url, p?.site ?: FeedParser.hostOf(url), p?.html, p?.image, saved = true) }
                Toast.makeText(this@ShareActivity, "Saved to read later", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        }
        val (followRow, followSub) = option(R.drawable.ic_feeds, "Follow " + FeedParser.hostOf(url), "Looking for its feed…", false) { }
        followRow.isEnabled = false; followRow.alpha = 0.6f
        option(R.drawable.ic_today, "Read it now", "Opens in the Feed Glance reader", false) { v ->
            busy(v)
            lifecycleScope.launch {
                val p = page.await()
                if (p == null) { Opener.inTab(this@ShareActivity, url); sheet.dismiss(); return@launch }
                val id = withContext(Dispatchers.IO) { Db.get(this@ShareActivity).addLink(p.url, p.title, p.site, p.html, p.image, saved = false) }
                ArticleActivity.open(this@ShareActivity, id, longArrayOf(id))
                sheet.dismiss()
            }
        }

        sheet.setContentView(col)
        sheet.show()

        lifecycleScope.launch {
            page.await()?.let { p -> title.text = p.title }
            val found = feeds.await()
            val known = withContext(Dispatchers.IO) { Db.get(this@ShareActivity).feedUrls() }
            val f = found.firstOrNull()
            val name = page.await()?.site ?: f?.title ?: FeedParser.hostOf(url)
            (followRow as LinearLayout).let { ((it.getChildAt(1) as LinearLayout).getChildAt(0) as TextView).text = "Follow $name" }
            when {
                f == null -> followSub.text = "This site doesn't seem to have a feed"
                f.url in known -> followSub.text = "You already follow it"
                else -> {
                    followSub.text = "Found its feed" + (f.description?.let { ": " + it.take(60) } ?: "")
                    followRow.isEnabled = true; followRow.alpha = 1f
                    followRow.setOnClickListener { v ->
                        Haptics.confirm(v); busy(v)
                        lifecycleScope.launch {
                            try { Discovery.follow(this@ShareActivity, f); Toast.makeText(this@ShareActivity, "Following $name", Toast.LENGTH_SHORT).show() }
                            catch (e: Exception) { Toast.makeText(this@ShareActivity, Net.describe(e), Toast.LENGTH_LONG).show() }
                            sheet.dismiss()
                        }
                    }
                }
            }
        }
    }

    /** A small spinner on the chosen option while it works. */
    private fun busy(v: View) {
        val row = v as? LinearLayout ?: return
        row.isEnabled = false
        row.addView(CircularProgressIndicator(this).apply { isIndeterminate = true; indicatorSize = dp(22); trackThickness = dp(3) })
    }
}
