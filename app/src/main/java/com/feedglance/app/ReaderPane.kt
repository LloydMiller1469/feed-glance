package com.feedglance.app

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.NestedScrollView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The article reader: the page, its top bar, the reading progress and the bottom bar with previous, mark read and next.
 * Lives in its own screen on phones and beside the list on tablets.
 */
class ReaderPane(private val activity: AppCompatActivity, val root: View, private val host: Host) {

    interface Host {
        /** Leave the reader: close its screen, or empty the pane. */
        fun closeReader()
        /** A story was opened, read or saved, so lists can update. */
        fun storyChanged(story: Story) {}
        /** True when the reader sits beside the list. */
        val sideBySide: Boolean get() = false
    }

    private val db = Db.get(activity)
    private val prefs = Prefs(activity)
    val web: WebView = root.findViewById(R.id.artWeb)
    private val progress: WavyProgress = root.findViewById(R.id.artProgress)
    private val loading: View = root.findViewById(R.id.artLoading)
    private val barTitle: TextView = root.findViewById(R.id.artBarTitle)
    private val back: ImageButton = root.findViewById(R.id.artBack)
    private val save: ImageButton = root.findViewById(R.id.artSave)
    private val share: ImageButton = root.findViewById(R.id.artShare)
    private val aa: TextView = root.findViewById(R.id.artText)
    val listen: ImageButton = root.findViewById(R.id.artListen)
    private val bar: View = root.findViewById(R.id.artBar)
    private val readButton: MaterialButton = root.findViewById(R.id.artRead)
    private val next: MaterialButton = root.findViewById(R.id.artNext)
    private val prev: ImageButton = root.findViewById(R.id.artPrev)
    private val fade: View = root.findViewById(R.id.artFade)
    private val fullscreen: FrameLayout = root.findViewById(R.id.artFullscreen)
    val playerSlot: FrameLayout = root.findViewById(R.id.artPlayerSlot)

    var ids: LongArray = LongArray(0)
    var story: Story? = null
        private set
    var page: Readable.Page? = null
        private set
    var palette: Palette = palette()
        private set
    private var fetchJob: Job? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var barShown = false
    /** How far through the story you are, 0 to 1000, kept for when you come back. */
    private var scrolledTo = 0
    private var restoreFor = -1L
    private val swipe = android.view.GestureDetector(activity, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null) return false
            val dx = e2.x - e1.x; val dy = e2.y - e1.y
            if (kotlin.math.abs(dx) < activity.dp(80) || kotlin.math.abs(dx) < kotlin.math.abs(dy) * 2 || kotlin.math.abs(vx) < 800) return false
            val dir = if (dx < 0) 1 else -1
            if (web.canScrollHorizontally(dir)) return false
            slide(dir)
            return true
        }
    })
    /** Called whenever a new story is on screen (Listen and the podcast player use it). */
    var onStoryShown: ((Story) -> Unit)? = null

    init { setUp() }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUp() {
        if (host.sideBySide) back.visibility = View.GONE
        back.setOnClickListener { host.closeReader() }
        share.setOnClickListener { showMore(it) }
        // Press and hold a link: choose where it opens
        web.setOnLongClickListener {
            val hit = web.hitTestResult
            val url = hit.extra
            if (prefs.linkChooser && hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE && url != null && url.startsWith("http")) {
                Haptics.tick(web); Opener.chooser(activity, url); true
            } else false
        }
        aa.setOnClickListener { showReadingPanel() }
        save.setOnClickListener { toggleSaved() }
        readButton.setOnClickListener { toggleRead() }
        next.setOnClickListener { step(1) }
        prev.setOnClickListener { step(-1) }
        listOf(next, readButton, save, listen).forEach { Motion.press(it) }
        Motion.press(prev)

        web.settings.apply {
            // JavaScript runs only the page's own little script (pictures, videos and highlighting while reading
            // aloud). The page can't call into the app: it asks for things by loading feedglance:// links.
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(false)
            textZoom = prefs.textSize
            mediaPlaybackRequiresUserGesture = !(prefs.videosAutoplay && !prefs.metered())
            loadsImagesAutomatically = true
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (Demo.isDemo(url)) return Demo.webResponse(activity, url)
                return Offline.response(activity, request)
            }
            // If the page's renderer stops (low memory, a bad page), start again instead of closing the app
            override fun onPageFinished(view: WebView, url: String?) { restorePosition() }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                activity.recreate()
                return true
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                handleLink(request.url)
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                customView = view; customCallback = callback
                fullscreen.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                fullscreen.visibility = View.VISIBLE
                onFullscreenChanged?.invoke(true)
                WindowInsetsControllerCompat(activity.window, fullscreen).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
            override fun onHideCustomView() { leaveFullscreen() }
        }
        web.setOnScrollChangeListener { _, _, y, _, _ -> onScrolled(y) }
        fitBar()
        // Swipe sideways for the next or previous story
        web.setOnTouchListener { _, e -> swipe.onTouchEvent(e); pullAtEnd(e); false }
        applyPalette()
    }

    /** What a tap on a link in the page does. */
    private fun handleLink(uri: Uri) {
        when (uri.scheme) {
            "feedglance" -> if (uri.host == "picture") {
                val index = uri.lastPathSegment?.toIntOrNull() ?: return
                val pics = page?.pictures.orEmpty()
                if (pics.isEmpty()) return
                // Where the picture sits on screen, so the viewer can zoom out of it
                val d = activity.resources.displayMetrics.density
                val loc = IntArray(2).also { web.getLocationOnScreen(it) }
                fun q(name: String) = (uri.getQueryParameter(name)?.toFloatOrNull() ?: 0f) * d
                val rect = android.graphics.Rect((loc[0] + q("x")).toInt(), (loc[1] + q("y")).toInt(),
                    (loc[0] + q("x") + q("w")).toInt(), (loc[1] + q("y") + q("h")).toInt())
                ViewerActivity.open(activity, pics, index, story?.feedTitle, story?.title, rect)
            }
            // Links in an article open in a browser tab over the reader, so back brings you straight back
            "http", "https" -> Opener.inTab(activity, uri.toString())
            "mailto" -> openLink(activity, uri.toString())
        }
    }

    /** A video went full screen, or came back (the screen uses it to decide what Back does). */
    var onFullscreenChanged: ((Boolean) -> Unit)? = null

    /** The ⋮ menu: open in the browser, copy the link, share, mark unread, go to the feed. */
    private fun showMore(anchor: View) {
        val s = story ?: return
        val menu = androidx.appcompat.widget.PopupMenu(activity, anchor)
        val browser = Opener.browserName(activity)
        if (s.url != null) {
            menu.menu.add(0, 1, 1, "Open in " + (browser ?: "browser"))
            menu.menu.add(0, 2, 2, "Open in a browser tab")
            menu.menu.add(0, 3, 3, "Copy link")
            menu.menu.add(0, 4, 4, "Share")
        }
        menu.menu.add(1, 5, 5, if (s.read) "Mark unread" else "Mark read")
        if (!host.sideBySide && s.feedTitle.isNotBlank() && s.feedUrl != Db.LINKS) menu.menu.add(1, 6, 6, "Go to ${s.feedTitle}")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> Opener.inBrowser(activity, s.url)
                2 -> Opener.inTab(activity, s.url)
                3 -> Opener.copy(activity, s.url)
                4 -> shareLink(activity, s.title, s.url)
                5 -> toggleRead()
                6 -> FeedActivity.open(activity, s.feedId)
            }
            true
        }
        menu.show()
    }

    fun leaveFullscreen(): Boolean {
        val v = customView ?: return false
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        customView = null
        customCallback?.onCustomViewHidden(); customCallback = null
        onFullscreenChanged?.invoke(false)
        WindowInsetsControllerCompat(activity.window, fullscreen).show(WindowInsetsCompat.Type.systemBars())
        return true
    }

    fun load(id: Long, markRead: Boolean = true) {
        savePosition()
        fetchJob?.cancel()
        loading.visibility = View.GONE
        activity.lifecycleScope.launch {
            val s = withContext(Dispatchers.IO) { db.story(id) } ?: run { host.closeReader(); return@launch }
            s.openedAt = System.currentTimeMillis()
            withContext(Dispatchers.IO) { db.setOpened(s.id) }
            if (markRead && prefs.readOnOpen && !s.read) {
                s.read = true
                withContext(Dispatchers.IO) { db.setRead(listOf(s.id), true) }
            }
            story = s
            bottomSince = 0L
            scrolledTo = s.readPos
            restoreFor = s.id
            activity.intent.putExtra("id", s.id)
            barTitle.text = s.title
            barTitle.alpha = 0f
            progress.progress = 0f
            updateButtons()
            render(s)
            riseBar()
            host.storyChanged(s)
            onStoryShown?.invoke(s)
            maybeFetchFull(s)
        }
    }

    /** The reading bar rises into place with a small bounce. */
    /** On wide screens the reading bar keeps a phone-like width, centred. */
    private fun fitBar() {
        root.post {
            val lp = bar.layoutParams as? FrameLayout.LayoutParams ?: return@post
            val wide = root.width > activity.dp(640)
            val want = if (wide) activity.dp(440) else ViewGroup.LayoutParams.MATCH_PARENT
            if (lp.width != want) { lp.width = want; lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; bar.layoutParams = lp }
        }
    }

    private fun riseBar() {
        if (barShown) return
        barShown = true
        if (!Motion.on()) return
        bar.translationY = activity.dp(110).toFloat()
        bar.postDelayed({ Motion.spring(bar, DynamicAnimation.TRANSLATION_Y, 0f, 0.6f, 380f) }, 180)
    }

    private fun bodyOf(s: Story): String? {
        val content = s.content
        val summary = s.summary
        val best = if (Readable.textLength(content) >= Readable.textLength(summary)) content ?: summary else summary
        val full = s.fullContent
        return if (full != null && Readable.textLength(full) > Readable.textLength(best)) full else best
    }

    fun render(story: Story? = this.story) {
        val s = story ?: return
        val p = palette
        val colours = Readable.Colours(text = hex(p.text), muted = hex(p.muted), background = hex(p.background),
            accent = hex(p.accent), card = hex(p.card), quote = hex(p.quote), onQuote = hex(p.onQuote),
            divider = hex(p.divider), highlight = hex(p.highlight))
        val lineHeight = when (prefs.lineSpacing) { "compact" -> 1.45; "airy" -> 1.9; else -> 1.65 }
        val margin = when (prefs.margins) { "narrow" -> 14; "wide" -> 32; else -> 20 }
        val built = Readable.build(s, bodyOf(s), prefs.picturesAllowed(), prefs.videosInline,
            prefs.videosAutoplay && !prefs.metered(), prefs.serif, colours, lineHeight, margin)
        page = built
        web.settings.textZoom = prefs.textSize
        web.loadDataWithBaseURL(s.url ?: "https://feedglance.app/", built.html, "text/html", "utf-8", null)
    }

    /** Feeds that only send a summary: fetch the article from its web page, once, and keep it. */
    private fun maybeFetchFull(s: Story) {
        val url = s.url ?: return
        if (!prefs.fullArticle || Refresher.offline || s.fullContent != null) return
        if (Readable.textLength(bodyOf(s)) > 900) return
        loading.visibility = View.VISIBLE
        fetchJob = activity.lifecycleScope.launch {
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
        val total = web.contentHeight * activity.resources.displayMetrics.density - web.height
        progress.progress = if (total > 0) y / total else 1f
        if (restoreFor == -1L) scrolledTo = (progress.progress * 1000).toInt().coerceIn(0, 1000)
        val atEnd = !web.canScrollVertically(1)
        if (!atEnd) bottomSince = 0L else if (bottomSince == 0L) bottomSince = System.currentTimeMillis()
        val target = if (y > activity.dp(160)) 1f else 0f
        if (barTitle.alpha != target) barTitle.animate().alpha(target).setDuration(150).start()
    }

    /** Back to where you'd got to in a long story, with a way to start from the top. */
    private fun restorePosition() {
        val s = story ?: return
        if (restoreFor != s.id) return
        val target = s.readPos
        if (target !in 40..940) { restoreFor = -1; return }
        web.postDelayed({
            if (story?.id != s.id) return@postDelayed
            val total = web.contentHeight * activity.resources.displayMetrics.density - web.height
            if (total > 0) web.scrollTo(0, (total * target / 1000f).toInt())
            restoreFor = -1
            com.google.android.material.snackbar.Snackbar.make(root, "Picked up where you left off", com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                .setAnchorView(bar)
                .setAction("Start over") { web.scrollTo(0, 0) }
                .show()
        }, 300)
    }

    /** Keeps how far you'd read; a story read to the end starts from the top next time. */
    fun savePosition() {
        val s = story ?: return
        if (restoreFor == s.id) return
        val pos = if (scrolledTo > 950) 0 else scrolledTo
        if (pos == s.readPos) return
        s.readPos = pos
        val db = this.db
        activity.lifecycleScope.launch(Dispatchers.IO) { db.setReadPos(s.id, pos) }
    }

    /** Slides the page away and brings in the next (or previous) story; at either end it just bounces. */
    private fun slide(dir: Int) {
        val target = position() + dir
        val w = web.width.toFloat()
        if (target < 0 || target >= ids.size) {
            if (!Motion.on()) return
            web.translationX = -dir * activity.dp(40).toFloat()
            Motion.spring(web, DynamicAnimation.TRANSLATION_X, 0f, 0.4f, 500f)
            return
        }
        if (!Motion.on()) { step(dir); return }
        web.animate().translationX(-dir * w * 0.35f).alpha(0f).setDuration(140).withEndAction {
            step(dir)
            web.translationX = dir * w * 0.35f
            web.animate().translationX(0f).alpha(1f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }.start()
    }

    private fun position() = ids.indexOf(story?.id ?: -1L)

    private fun updateButtons() {
        val s = story ?: return
        val p = palette
        save.setImageResource(if (s.saved) R.drawable.ic_saved_filled else R.drawable.ic_saved)
        save.backgroundTintList = ColorStateList.valueOf(if (s.saved) p.chip else 0)
        save.imageTintList = ColorStateList.valueOf(if (s.saved) p.onChip else p.muted)
        save.contentDescription = if (s.saved) "Saved. Tap to remove from Saved" else "Save for later"
        readButton.text = if (s.read) "Mark unread" else "Mark read"
        val pos = position()
        prev.isEnabled = pos > 0
        prev.alpha = if (pos > 0) 1f else 0.38f
        val hasNext = pos >= 0 && pos < ids.size - 1
        next.text = if (hasNext) "Next" else "Done"
        if (hasNext) next.setIconResource(R.drawable.ic_next) else next.setIconResource(R.drawable.ic_check)
    }

    // ---------------- Pull up at the end ----------------

    /** The card that rises from under the reading bar while you pull up at the end of a story. */
    private val pullCard: TextView by lazy {
        TextView(activity).apply {
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = activity.dp(8)
            setPadding(activity.dp(16), 0, activity.dp(20), 0)
            background = activity.getDrawable(R.drawable.pill)
            elevation = activity.dp(3).toFloat()
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            (bar.parent as ViewGroup).addView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, activity.dp(44),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = activity.dp(96) })
        }
    }
    private var pullStartY = -1f
    private var pullArmed = false
    private var pullReady = false
    private var pulling = false
    private var pullPast = false
    private var pullMode = "close"
    /** When the page reached its end (0 while it isn't there). */
    private var bottomSince = 0L
    /** Far enough has to be held for a moment before letting go acts, so a quick flick never does. */
    private val pullHold = Runnable {
        if (pulling && pullPast) { pullReady = true; Haptics.tick(web); showPull(1f, true, pullMode) }
    }

    /**
     * Only a fresh pull that starts when you're already at the bottom counts, so scrolling quickly
     * through the end of a story never closes it by accident.
     */
    private fun pullAtEnd(e: android.view.MotionEvent) {
        val mode = prefs.pullAtEnd
        if (mode == "off") return
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                // Only once the end has been on screen for a moment: flicking down through a story never arms it
                val atEnd = !web.canScrollVertically(1) && web.contentHeight > 0
                if (atEnd && bottomSince == 0L) bottomSince = System.currentTimeMillis()
                pullArmed = atEnd && System.currentTimeMillis() - bottomSince > 500
                pullStartY = e.rawY; pulling = false; pullReady = false; pullPast = false; pullMode = mode
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!pullArmed || e.pointerCount > 1) return
                val dy = pullStartY - e.rawY
                if (!pulling && dy > activity.dp(12)) pulling = true
                if (!pulling) return
                val goal = activity.dp(110).toFloat()
                val f = (dy / goal).coerceIn(0f, 1.3f)
                val past = f >= 1f
                if (past != pullPast) {
                    pullPast = past
                    web.removeCallbacks(pullHold)
                    if (past) web.postDelayed(pullHold, 220) else pullReady = false
                }
                showPull(f, pullReady, mode)
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                web.removeCallbacks(pullHold)
                val act = pulling && pullReady && pullPast && e.actionMasked == android.view.MotionEvent.ACTION_UP
                pulling = false; pullArmed = false; pullReady = false; pullPast = false
                if (act) finishPull(mode) else hidePull()
            }
        }
    }

    private fun showPull(f: Float, ready: Boolean, mode: String) {
        val card = pullCard
        val p = palette
        val last = position() >= ids.size - 1
        val closing = mode == "close" || last
        card.text = if (ready) (if (closing) "Let go to close" else "Let go for the next story") else (if (closing) "Pull up to close" else "Pull up for the next story")
        val icon = activity.getDrawable(if (closing) R.drawable.ic_close else R.drawable.ic_next)?.mutate()
        val fg = if (ready) p.onAccent else p.onChip
        icon?.setTint(fg); icon?.setBounds(0, 0, activity.dp(18), activity.dp(18))
        card.setCompoundDrawables(icon, null, null, null)
        card.setTextColor(fg)
        card.backgroundTintList = ColorStateList.valueOf(if (ready) p.accent else p.chip)
        // Above the podcast or Listen player, when one is showing
        (card.layoutParams as FrameLayout.LayoutParams).let { lp ->
            val want = activity.dp(96) + if (playerSlot.visibility == View.VISIBLE) playerSlot.height + activity.dp(8) else 0
            if (lp.bottomMargin != want) { lp.bottomMargin = want; card.layoutParams = lp }
        }
        card.visibility = View.VISIBLE
        card.alpha = (f * 1.6f).coerceAtMost(1f)
        card.translationY = (1f - f.coerceAtMost(1f)) * activity.dp(40)
        val s = if (ready) 1.04f else 0.9f + 0.1f * f.coerceAtMost(1f)
        card.scaleX = s; card.scaleY = s
    }

    private fun hidePull() {
        val card = pullCard
        if (card.visibility != View.VISIBLE) return
        card.animate().alpha(0f).translationY(activity.dp(40).toFloat()).setDuration(160).withEndAction { card.visibility = View.GONE }.start()
    }

    private fun finishPull(mode: String) {
        Haptics.confirm(web)
        pullCard.visibility = View.GONE
        val s = story ?: return
        if (mode == "next" && position() < ids.size - 1) { step(1); return }
        // Closing counts as finishing the story
        if (!s.read) toggleRead()
        host.closeReader()
    }

    fun step(dir: Int) {
        val target = position() + dir
        if (target < 0) return
        if (target >= ids.size) { host.closeReader(); return }
        load(ids[target], markRead = true)
    }

    private fun toggleSaved() {
        Haptics.confirm(save)
        val s = story ?: return
        s.saved = !s.saved
        activity.lifecycleScope.launch(Dispatchers.IO) { db.setSaved(s.id, s.saved) }
        updateButtons()
        host.storyChanged(s)
    }

    private fun toggleRead() {
        val s = story ?: return
        s.read = !s.read
        activity.lifecycleScope.launch(Dispatchers.IO) { db.setRead(listOf(s.id), s.read) }
        updateButtons()
        host.storyChanged(s)
    }

    // ---------------- Page colours ----------------

    /** The reader's colours: the app's own, or a light, paper or black page. The bars follow the page. */
    class Palette(val background: Int, val text: Int, val muted: Int, val accent: Int, val onAccent: Int, val card: Int,
                  val bar: Int, val chip: Int, val onChip: Int, val divider: Int, val quote: Int, val onQuote: Int,
                  val highlight: Int, val track: Int, val dark: Boolean)

    private fun palette(): Palette {
        val c = activity
        return when (prefs.readerTheme) {
            "light" -> Palette(0xFFFAFDFB.toInt(), 0xFF171D1C.toInt(), 0xFF3F4947.toInt(), 0xFF006A63.toInt(), Color.WHITE,
                0xFFEAEFED.toInt(), 0xFFE4E9E7.toInt(), 0xFFCCE8E3.toInt(), 0xFF051F1C.toInt(), 0xFFBEC9C6.toInt(),
                0xFFFFDDB3.toInt(), 0xFF291800.toInt(), 0xFFA0F2E7.toInt(), 0xFFCCE8E3.toInt(), false)
            "paper" -> Palette(0xFFF6EEDC.toInt(), 0xFF3A2F1F.toInt(), 0xFF76664D.toInt(), 0xFF8A5A1C.toInt(), Color.WHITE,
                0xFFEDE2C9.toInt(), 0xFFEADCBE.toInt(), 0xFFE6D3AC.toInt(), 0xFF3A2F1F.toInt(), 0xFFD9C8A6.toInt(),
                0xFFF0D9A8.toInt(), 0xFF3A2F1F.toInt(), 0xFFF2DC9C.toInt(), 0xFFE2D2B0.toInt(), false)
            "black" -> Palette(Color.BLACK, 0xFFD8E2E0.toInt(), 0xFF8A9996.toInt(), 0xFF7FD5CB.toInt(), 0xFF00201D.toInt(),
                0xFF121817.toInt(), 0xFF161C1B.toInt(), 0xFF1F3532.toInt(), 0xFFA0F2E7.toInt(), 0xFF2A3331.toInt(),
                0xFF3D2E12.toInt(), 0xFFF2D9AE.toInt(), 0xFF1F4A45.toInt(), 0xFF1F3532.toInt(), true)
            else -> {
                val night = (c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                Palette(c.attrColor("colorSurface"), c.attrColor("colorOnSurface"), c.attrColor("colorOnSurfaceVariant"),
                    c.attrColor("colorPrimary"), c.attrColor("colorOnPrimary"), c.attrColor("colorSurfaceContainer"),
                    c.attrColor("colorSurfaceContainerHigh"), c.attrColor("colorSecondaryContainer"), c.attrColor("colorOnSecondaryContainer"),
                    c.attrColor("colorOutlineVariant"), ContextCompat.getColor(c, R.color.amber), ContextCompat.getColor(c, R.color.on_amber),
                    c.attrColor("colorPrimaryContainer"), c.attrColor("colorSecondaryContainer"), night)
            }
        }
    }

    private fun applyPalette() {
        val p = palette()
        palette = p
        root.setBackgroundColor(p.background)
        web.setBackgroundColor(p.background)
        fade.background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(p.background, p.background, p.background and 0x00FFFFFF))
        barTitle.setTextColor(p.text)
        back.imageTintList = ColorStateList.valueOf(p.text)
        listOf(share, listen).forEach { it.imageTintList = ColorStateList.valueOf(p.muted) }
        aa.setTextColor(p.muted)
        progress.setColours(p.accent, p.track)
        bar.backgroundTintList = ColorStateList.valueOf(p.bar)
        prev.imageTintList = ColorStateList.valueOf(p.muted)
        readButton.setTextColor(p.text)
        next.backgroundTintList = ColorStateList.valueOf(p.accent)
        next.setTextColor(p.onAccent)
        next.iconTint = ColorStateList.valueOf(p.onAccent)
        if (!host.sideBySide) {
            val apply = {
                // The bars take the page's colour (newer Android draws the page behind them anyway)
                @Suppress("DEPRECATION")
                activity.window.statusBarColor = p.background
                @Suppress("DEPRECATION")
                activity.window.navigationBarColor = p.background
                val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                bars.isAppearanceLightStatusBars = !p.dark
                bars.isAppearanceLightNavigationBars = !p.dark
            }
            apply()
            // Again once the window is showing, or the theme's own setting can win
            activity.window.decorView.post { apply() }
        }
        updateButtons()
    }

    // ---------------- Aa panel ----------------

    /** "Aa": page colour, text size, spacing, margins and font, then pictures and video. */
    private fun showReadingPanel() {
        val sheet = BottomSheetDialog(activity)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(28))
        }
        val ui = SettingsUi(activity, content)
        val rerender = { story?.let { render(it) }; Unit }
        ui.title("Reading")

        ui.section("Page colour")
        content.addView(pageColours { applyPalette(); rerender() })

        ui.section("Text size")
        content.addView(textSizeSlider())

        val spacings = listOf("compact", "normal", "airy")
        ui.choice("Line spacing", listOf("Compact", "Normal", "Airy"), spacings.indexOf(prefs.lineSpacing).coerceAtLeast(0)) {
            prefs.lineSpacing = spacings[it]; rerender()
        }
        val margins = listOf("narrow", "normal", "wide")
        ui.choice("Margins", listOf("Narrow", "Normal", "Wide"), margins.indexOf(prefs.margins).coerceAtLeast(0)) {
            prefs.margins = margins[it]; rerender()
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
        ui.row(R.drawable.ic_settings, "All settings", null) { sheet.dismiss(); activity.startActivity(Intent(activity, SettingsActivity::class.java)) }
        sheet.setContentView(NestedScrollView(activity).apply { addView(content) })
        sheet.show()
    }

    /** Four round swatches: Match app, Light, Paper, Black. */
    private fun pageColours(onChange: () -> Unit): View {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, activity.dp(8), 0, activity.dp(4)) }
        val options = listOf(
            Triple("app", "Match app", activity.attrColor("colorSurface") to activity.attrColor("colorOnSurface")),
            Triple("light", "Light", 0xFFFAFDFB.toInt() to 0xFF171D1C.toInt()),
            Triple("paper", "Paper", 0xFFF6EEDC.toInt() to 0xFF3A2F1F.toInt()),
            Triple("black", "Black", Color.BLACK to 0xFFD8E2E0.toInt()))
        val swatches = mutableListOf<TextView>()
        fun refresh() {
            options.forEachIndexed { i, (key, _, colours) ->
                val selected = prefs.readerTheme == key
                (swatches[i].background as GradientDrawable).apply {
                    setColor(colours.first)
                    setStroke(activity.dp(if (selected) 3 else 1), if (selected) activity.attrColor("colorPrimary") else activity.attrColor("colorOutlineVariant"))
                }
                swatches[i].isSelected = selected
            }
        }
        options.forEach { (key, label, colours) ->
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val swatch = TextView(activity).apply {
                text = "Aa"; gravity = Gravity.CENTER; textSize = 17f; setTextColor(colours.second)
                typeface = android.graphics.Typeface.create("serif", android.graphics.Typeface.NORMAL)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
                layoutParams = LinearLayout.LayoutParams(activity.dp(56), activity.dp(56))
                contentDescription = "$label page"
                setOnClickListener { prefs.readerTheme = key; refresh(); onChange() }
            }
            Motion.press(swatch)
            swatches += swatch
            cell.addView(swatch)
            cell.addView(TextView(activity).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER
                setTextColor(activity.attrColor("colorOnSurfaceVariant"))
                setPadding(0, activity.dp(6), 0, 0)
            })
            row.addView(cell)
        }
        refresh()
        return row
    }

    private fun textSizeSlider(): View {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun letter(size: Float) = TextView(activity).apply {
            text = "A"; textSize = size; setTextColor(activity.attrColor("colorOnSurfaceVariant"))
            setPadding(activity.dp(6), 0, activity.dp(6), 0)
        }
        val slider = Slider(activity).apply {
            valueFrom = 80f; valueTo = 160f; stepSize = 10f
            value = prefs.textSize.toFloat().coerceIn(80f, 160f).let { (Math.round(it / 10f) * 10).toFloat() }
            setLabelFormatter { "${it.toInt()}%" }
            isTickVisible = false
            contentDescription = "Text size"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addOnChangeListener { _, v, fromUser -> if (fromUser) { prefs.textSize = v.toInt(); web.settings.textZoom = v.toInt() } }
        }
        row.addView(letter(14f)); row.addView(slider); row.addView(letter(22f))
        return row
    }

    fun destroy() {
        savePosition()
        fetchJob?.cancel()
        try { web.destroy() } catch (e: Exception) {}
    }
}
