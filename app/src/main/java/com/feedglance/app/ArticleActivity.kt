package com.feedglance.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reading one story, with previous and next. */
class ArticleActivity : AppCompatActivity() {

    companion object {
        fun open(context: Context, id: Long, ids: LongArray) {
            context.startActivity(Intent(context, ArticleActivity::class.java).putExtra("id", id).putExtra("ids", ids))
        }
    }

    private val db by lazy { Db.get(this) }
    private val prefs by lazy { Prefs(this) }
    private lateinit var web: WebView
    private lateinit var progress: WavyProgress
    private lateinit var loading: View
    private lateinit var barTitle: TextView
    private lateinit var save: ImageButton
    private lateinit var readButton: MaterialButton
    private lateinit var next: MaterialButton
    private lateinit var prev: ImageButton
    private lateinit var fullscreen: FrameLayout
    private var ids: LongArray = LongArray(0)
    private var story: Story? = null
    private var pictures: List<Readable.Picture> = emptyList()
    private var fetchJob: Job? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_article)
        ids = intent.getLongArrayExtra("ids") ?: LongArray(0)
        web = findViewById(R.id.artWeb)
        progress = findViewById(R.id.artProgress)
        loading = findViewById(R.id.artLoading)
        barTitle = findViewById(R.id.artBarTitle)
        save = findViewById(R.id.artSave)
        readButton = findViewById(R.id.artRead)
        next = findViewById(R.id.artNext)
        prev = findViewById(R.id.artPrev)
        fullscreen = findViewById(R.id.artFullscreen)

        findViewById<View>(R.id.artBack).setOnClickListener { finish() }
        findViewById<View>(R.id.artShare).setOnClickListener { story?.let { shareLink(this, it.title, it.url) } }
        findViewById<View>(R.id.artText).setOnClickListener { showReadingPanel() }
        save.setOnClickListener { toggleSaved() }
        readButton.setOnClickListener { toggleRead() }
        next.setOnClickListener { step(1) }
        prev.setOnClickListener { step(-1) }
        listOf(next, readButton, save).forEach { Motion.press(it) }
        Motion.press(prev)

        web.setBackgroundColor(attrColor("colorSurface"))
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            textZoom = prefs.textSize
            mediaPlaybackRequiresUserGesture = !(prefs.videosAutoplay && !prefs.metered())
            loadsImagesAutomatically = true
        }
        web.addJavascriptInterface(Bridge(), "FG")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                val url = request.url.toString()
                return if (Demo.isDemo(url)) Demo.webResponse(this@ArticleActivity, url) else null
            }
            // If the page's renderer stops (low memory, a bad page), start the reader again instead of closing the app
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                recreate()
                return true
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                com.feedglance.app.openLink(this@ArticleActivity, request.url.toString())
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                customView = view; customCallback = callback
                fullscreen.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                fullscreen.visibility = View.VISIBLE
                WindowInsetsControllerCompat(window, fullscreen).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
            override fun onHideCustomView() { leaveFullscreen() }
        }
        web.setOnScrollChangeListener { _, _, y, _, _ -> onScrolled(y) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) leaveFullscreen() else finish()
            }
        })

        load(intent.getLongExtra("id", -1), markRead = true)
    }

    private fun leaveFullscreen() {
        val v = customView ?: return
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        customView = null
        customCallback?.onCustomViewHidden(); customCallback = null
        WindowInsetsControllerCompat(window, fullscreen).show(WindowInsetsCompat.Type.systemBars())
    }

    private fun load(id: Long, markRead: Boolean) {
        fetchJob?.cancel()
        loading.visibility = View.GONE
        lifecycleScope.launch {
            val s = withContext(Dispatchers.IO) { db.story(id) } ?: run { finish(); return@launch }
            if (markRead && prefs.readOnOpen && !s.read) {
                s.read = true
                withContext(Dispatchers.IO) { db.setRead(listOf(s.id), true) }
            }
            story = s
            intent.putExtra("id", s.id)
            barTitle.text = s.title
            progress.progress = 0f
            updateButtons()
            render(s)
            maybeFetchFull(s)
        }
    }

    private fun bodyOf(s: Story): String? {
        val content = s.content
        val summary = s.summary
        val best = if (Readable.textLength(content) >= Readable.textLength(summary)) content ?: summary else summary
        val full = s.fullContent
        return if (full != null && Readable.textLength(full) > Readable.textLength(best)) full else best
    }

    private fun render(s: Story) {
        val colours = Readable.Colours(
            text = hex(attrColor("colorOnSurface")), muted = hex(attrColor("colorOnSurfaceVariant")),
            background = hex(attrColor("colorSurface")), accent = hex(attrColor("colorPrimary")),
            card = hex(attrColor("colorSurfaceContainer")), quote = hex(ContextCompat.getColor(this, R.color.amber)),
            onQuote = hex(ContextCompat.getColor(this, R.color.on_amber)), divider = hex(attrColor("colorOutlineVariant")))
        val page = Readable.build(s, bodyOf(s), prefs.picturesAllowed(), prefs.videosInline,
            prefs.videosAutoplay && !prefs.metered(), prefs.serif, colours)
        pictures = page.pictures
        web.settings.textZoom = prefs.textSize
        web.loadDataWithBaseURL(s.url ?: "https://feedglance.app/", page.html, "text/html", "utf-8", null)
    }

    /** Feeds that only send a summary: fetch the article from its web page, once, and keep it. */
    private fun maybeFetchFull(s: Story) {
        val url = s.url ?: return
        if (!prefs.fullArticle || Refresher.offline || s.fullContent != null) return
        if (Readable.textLength(bodyOf(s)) > 900) return
        loading.visibility = View.VISIBLE
        fetchJob = lifecycleScope.launch {
            val full = withContext(Dispatchers.IO) {
                try {
                    val res = Net.get(url, accept = "text/html,application/xhtml+xml")
                    Readable.extract(res.text(), res.url)
                } catch (e: Exception) { null }
            }
            loading.visibility = View.GONE
            if (full != null && Readable.textLength(full) > Readable.textLength(bodyOf(s)) + 200 && story?.id == s.id) {
                withContext(Dispatchers.IO) { db.setFullContent(s.id, full) }
                val updated = s.copy(fullContent = full)
                story = updated
                render(updated)
            }
        }
    }

    private fun onScrolled(y: Int) {
        val total = web.contentHeight * resources.displayMetrics.density - web.height
        progress.progress = if (total > 0) y / total else 1f
        val showTitle = y > dp(160)
        val target = if (showTitle) 1f else 0f
        if (barTitle.alpha != target) barTitle.animate().alpha(target).setDuration(150).start()
    }

    private fun position() = ids.indexOf(story?.id ?: -1L)

    private fun updateButtons() {
        val s = story ?: return
        save.setImageResource(if (s.saved) R.drawable.ic_saved_filled else R.drawable.ic_saved)
        save.backgroundTintList = ColorStateList.valueOf(if (s.saved) attrColor("colorSecondaryContainer") else 0)
        save.imageTintList = ColorStateList.valueOf(attrColor(if (s.saved) "colorOnSecondaryContainer" else "colorOnSurfaceVariant"))
        save.contentDescription = if (s.saved) "Saved. Tap to remove from Saved" else "Save for later"
        readButton.text = if (s.read) "Mark unread" else "Mark read"
        val pos = position()
        prev.isEnabled = pos > 0
        prev.alpha = if (pos > 0) 1f else 0.38f
        val hasNext = pos >= 0 && pos < ids.size - 1
        next.text = if (hasNext) "Next" else "Done"
        if (hasNext) next.setIconResource(R.drawable.ic_next) else next.setIconResource(R.drawable.ic_check)
    }

    private fun step(dir: Int) {
        val pos = position()
        val target = pos + dir
        if (target < 0) return
        if (target >= ids.size) { finish(); return }
        load(ids[target], markRead = true)
    }

    private fun toggleSaved() {
        val s = story ?: return
        s.saved = !s.saved
        lifecycleScope.launch(Dispatchers.IO) { db.setSaved(s.id, s.saved) }
        updateButtons()
    }

    private fun toggleRead() {
        val s = story ?: return
        s.read = !s.read
        lifecycleScope.launch(Dispatchers.IO) { db.setRead(listOf(s.id), s.read) }
        updateButtons()
    }

    /** "Aa": text size and font, and the pictures and video settings. */
    private fun showReadingPanel() {
        val sheet = BottomSheetDialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(28))
        }
        val ui = SettingsUi(this, content)
        val rerender = { story?.let { render(it) }; Unit }
        ui.title("Reading")
        val sizes = listOf(90, 100, 115, 130)
        ui.choice("Text size", listOf("Small", "Default", "Large", "Larger"), sizes.indexOf(prefs.textSize).let { if (it < 0) 1 else it }) {
            prefs.textSize = sizes[it]; web.settings.textZoom = prefs.textSize
        }
        ui.choice("Font", listOf("Serif", "Sans serif"), if (prefs.serif) 0 else 1) { prefs.serif = it == 0; rerender() }
        ui.section("Pictures and video")
        val modes = listOf("always", "wifi", "never")
        ui.choice("Load pictures", listOf("Always", "On Wi‑Fi", "Never"), modes.indexOf(prefs.loadPictures).coerceAtLeast(0)) {
            prefs.loadPictures = modes[it]; rerender()
        }
        ui.note("On mobile data with “On Wi‑Fi”, pictures show as a box you tap to load.")
        ui.switch("Play videos in the article", "Or open them in their own app", prefs.videosInline) { prefs.videosInline = it; rerender() }
        ui.switch("Start videos by themselves", "Muted, only on Wi‑Fi", prefs.videosAutoplay) {
            prefs.videosAutoplay = it
            web.settings.mediaPlaybackRequiresUserGesture = !(it && !prefs.metered())
        }
        ui.switch("Fetch the full article", "For feeds that only send a summary", prefs.fullArticle) {
            prefs.fullArticle = it
            if (it) story?.let { s -> maybeFetchFull(s) }
        }
        ui.row(R.drawable.ic_settings, "All settings", null) { sheet.dismiss(); startActivity(Intent(this, SettingsActivity::class.java)) }
        sheet.setContentView(NestedScrollView(this).apply { addView(content) })
        sheet.show()
    }

    override fun onDestroy() {
        try { web.destroy() } catch (e: Exception) {}
        super.onDestroy()
    }

    /** What the article page can ask the app to do. */
    private inner class Bridge {
        @JavascriptInterface
        fun openPicture(index: Int) {
            runOnUiThread { if (pictures.isNotEmpty()) ViewerActivity.open(this@ArticleActivity, pictures, index, story?.feedTitle, story?.title) }
        }

        @JavascriptInterface
        fun openLink(url: String) {
            if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("mailto:")) {
                runOnUiThread { com.feedglance.app.openLink(this@ArticleActivity, url) }
            }
        }

        @JavascriptInterface
        fun videosInline(): Boolean = prefs.videosInline
    }
}
