package com.feedglance.app

import android.content.Intent
import android.os.Bundle
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), StoryList.Host, ReaderPane.Host {

    enum class Tab(val label: String, val icon: Int) {
        TODAY("Today", R.drawable.ic_today), DISCOVER("Discover", R.drawable.ic_discover),
        FEEDS("Feeds", R.drawable.ic_feeds), SAVED("Saved", R.drawable.ic_saved)
    }

    private lateinit var pages: FrameLayout
    private lateinit var navBar: LinearLayout
    private lateinit var addFeed: ExtendedFloatingActionButton
    private val navItems = HashMap<Tab, View>()
    private val pageViews = HashMap<Tab, View>()
    private var tab = Tab.TODAY

    private var today: StoryList? = null
    private var saved: StoryList? = null
    private var discover: DiscoverPage? = null
    private var feeds: FeedsPage? = null
    /** On wide screens, the story beside the list. */
    private var pane: ReaderPane? = null
    private var speaker: Speaker? = null
    private var episode: EpisodePlayer? = null
    private val rail get() = pane != null
    override val sideBySide get() = true

    private val backToToday = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { show(Tab.TODAY) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("smokeTest", false)) {
            Refresher.offline = true
            Demo.seed(this)
            // The test can ask for a list style, page colour or mute word; otherwise everything is as new
            val prefs = Prefs(this)
            prefs.listStyle = intent.getStringExtra("style") ?: "cards"
            prefs.readerTheme = intent.getStringExtra("page") ?: "app"
            prefs.muteWords = listOfNotNull(intent.getStringExtra("mute"))
            prefs.muteDim = intent.getBooleanExtra("muteDim", false)
            prefs.favouritesFirst = true
            prefs.oldestFirst = intent.getBooleanExtra("oldest", false)
            prefs.readOnScroll = intent.getBooleanExtra("readOnScroll", false)
            prefs.alertWords = listOfNotNull(intent.getStringExtra("alertWord"))
        }
        setContentView(R.layout.activity_main)
        pages = findViewById(R.id.pages)
        navBar = findViewById(R.id.navBar)
        addFeed = findViewById(R.id.addFeed)
        addFeed.setOnClickListener { show(Tab.DISCOVER) }
        val player = Podcasts.Mini(findViewById(R.id.mini)) { s -> ArticleActivity.open(this, s.id, longArrayOf(s.id)) }
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                Podcasts.now.collect { n ->
                    player.show(n)
                    today?.playerShown(n != null); saved?.playerShown(n != null)
                }
            }
        }
        Motion.press(addFeed)

        findViewById<View>(R.id.readerHost)?.let { host ->
            val p = ReaderPane(this, host.findViewById(R.id.articleRoot), this)
            pane = p
            p.root.visibility = View.GONE
            (findViewById<View>(R.id.mini).layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(16)
            speaker = Speaker(p)
            episode = EpisodePlayer(this, p)
            p.onStoryShown = { s ->
                speaker?.storyChanged()
                val isEpisode = episode?.storyChanged(s) == true
                p.listen.visibility = if (isEpisode) View.GONE else View.VISIBLE
            }
        }

        for (t in Tab.values()) {
            if (rail) { addRailItem(t); continue }
            val item = LayoutInflater.from(this).inflate(R.layout.nav_item, navBar, false)
            item.findViewById<ImageView>(R.id.navIcon).setImageResource(t.icon)
            item.findViewById<TextView>(R.id.navLabel).text = t.label
            item.contentDescription = t.label
            item.setOnClickListener { if (tab == t) reselect(t) else show(t) }
            Motion.press(item)
            navBar.addView(item)
            navItems[t] = item
        }

        // Back from another tab returns to Today; back on Today leaves the app as usual
        onBackPressedDispatcher.addCallback(this, backToToday)

        val start = when (intent.getStringExtra("open")) {
            "discover" -> Tab.DISCOVER; "feeds" -> Tab.FEEDS; "saved" -> Tab.SAVED; else -> Tab.TODAY
        }
        show(start, animate = false)
        handleShare(intent)
        when (intent.getStringExtra("open")) {
            "settings" -> openSettings()
            "search" -> SearchActivity.open(this, intent.getStringExtra("q"))
            "mute" -> MuteActivity.open(this)
            "notifications" -> NotifySettingsActivity.open(this)
            "offline" -> OfflineActivity.open(this)
            "sync" -> SyncActivity.open(this)
            "widgets" -> startActivity(Intent(this, WidgetPreviewActivity::class.java))
            "digest" -> lifecycleScope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    Prefs(this@MainActivity).lastDigest = 0
                    Notify.postDigest(this@MainActivity)
                    Notify.testAlert(this@MainActivity)
                    Notify.testKeywordAlert(this@MainActivity)
                }
            }
        }

        // First launch with feeds: fetch straight away rather than waiting for the background check
        if (savedInstanceState == null && !Refresher.offline) lifecycleScope.launch {
            val db = Db.get(this@MainActivity)
            if (db.counts().feeds > 0) Refresher.refresh(this@MainActivity)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.getStringExtra("open")) {
            "discover" -> show(Tab.DISCOVER); "feeds" -> show(Tab.FEEDS); "saved" -> show(Tab.SAVED); "today" -> show(Tab.TODAY)
        }
        handleShare(intent)
    }

    /** Something shared from a browser: look for that site's feed. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val url = Regex("https?://\\S+").find(text)?.value ?: text.trim()
        show(Tab.DISCOVER)
        discover?.search(url)
    }

    override fun onStop() {
        pane?.savePosition()
        super.onStop()
        Widgets.update(this)
    }

    override fun onResume() {
        super.onResume()
        when (tab) {
            Tab.TODAY -> today?.syncStates()
            Tab.SAVED -> saved?.syncStates()
            Tab.FEEDS -> feeds?.reload()
            Tab.DISCOVER -> discover?.refreshFollowing()
        }
    }

    private fun page(t: Tab): View = pageViews.getOrPut(t) {
        val inf = LayoutInflater.from(this)
        val v = when (t) {
            Tab.TODAY -> inf.inflate(R.layout.page_stories, pages, false).also { today = StoryList(this, it, StoryList.Mode.TODAY, host = this) }
            Tab.SAVED -> inf.inflate(R.layout.page_stories, pages, false).also { saved = StoryList(this, it, StoryList.Mode.SAVED, host = this) }
            Tab.DISCOVER -> inf.inflate(R.layout.page_discover, pages, false).also { discover = DiscoverPage(this, it) }
            Tab.FEEDS -> inf.inflate(R.layout.page_feeds, pages, false).also { feeds = FeedsPage(this, it, this) }
        }
        pages.addView(v)
        today?.playerShown(Podcasts.now.value != null); saved?.playerShown(Podcasts.now.value != null)
        v
    }

    fun show(t: Tab, animate: Boolean = true) {
        val previous = tab
        tab = t
        val v = page(t)
        for ((k, pv) in pageViews) pv.visibility = if (k == t) View.VISIBLE else View.GONE
        if (animate && previous != t) Motion.enter(v)
        when (t) {
            Tab.TODAY -> today?.reload()
            Tab.SAVED -> saved?.reload()
            Tab.FEEDS -> feeds?.reload()
            Tab.DISCOVER -> discover?.refreshFollowing()
        }
        addFeed.visibility = if (t == Tab.FEEDS) View.VISIBLE else View.GONE
        backToToday.isEnabled = t != Tab.TODAY
        updateNav(animate)
    }

    private fun reselect(t: Tab) {
        when (t) {
            Tab.TODAY -> today?.scrollToTop()
            Tab.SAVED -> saved?.scrollToTop()
            Tab.FEEDS -> feeds?.scrollToTop()
            Tab.DISCOVER -> discover?.focusSearch()
        }
    }

    /** A tab in the side rail: its icon in a pill, with its name below. */
    private fun addRailItem(t: Tab) {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
            isClickable = true; isFocusable = true
            setPadding(0, dp(6), 0, dp(10))
            contentDescription = t.label
            setOnClickListener { if (tab == t) reselect(t) else show(t) }
        }
        val icon = ImageView(this).apply {
            id = R.id.navIcon
            setImageResource(t.icon); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = getDrawable(R.drawable.pill)
            setPadding(dp(16), dp(5), dp(16), dp(5))
        }
        item.addView(icon, LinearLayout.LayoutParams(dp(56), dp(32)))
        item.addView(TextView(this).apply {
            id = R.id.navLabel
            text = t.label; textSize = 12f; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(0, dp(4), 0, 0)
        })
        Motion.press(icon)
        navBar.addView(item, LinearLayout.LayoutParams(dp(80), LinearLayout.LayoutParams.WRAP_CONTENT))
        navItems[t] = item
    }

    private fun updateRail() {
        for ((t, item) in navItems) {
            val selected = t == tab
            val icon = item.findViewById<ImageView>(R.id.navIcon)
            icon.backgroundTintList = android.content.res.ColorStateList.valueOf(if (selected) attrColor("colorSecondaryContainer") else 0)
            icon.setColorFilter(attrColor(if (selected) "colorOnSecondaryContainer" else "colorOnSurfaceVariant"))
            item.findViewById<TextView>(R.id.navLabel).apply {
                setTextColor(attrColor(if (selected) "colorOnSurface" else "colorOnSurfaceVariant"))
                typeface = android.graphics.Typeface.create("sans-serif-medium", if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
            item.isSelected = selected
            item.contentDescription = t.label + if (selected) ", selected" else ""
        }
    }

    // ReaderPane.Host (wide screens)
    override fun openStory(id: Long, ids: LongArray, from: View?): Boolean {
        val p = pane ?: return false
        findViewById<View>(R.id.readerEmpty).visibility = View.GONE
        if (p.root.visibility != View.VISIBLE) { p.root.visibility = View.VISIBLE; Motion.enter(p.root) }
        p.ids = ids
        p.load(id, markRead = true)
        today?.select(id); saved?.select(id)
        return true
    }

    override fun closeReader() {
        val p = pane ?: return
        speaker?.stop()
        p.root.visibility = View.GONE
        findViewById<View>(R.id.readerEmpty).visibility = View.VISIBLE
        today?.select(null); saved?.select(null)
    }

    override fun storyChanged(story: Story) {
        today?.storyChanged(story); saved?.storyChanged(story)
        today?.select(story.id); saved?.select(story.id)
    }

    override fun onDestroy() {
        speaker?.release()
        pane?.destroy()
        super.onDestroy()
    }

    private fun updateNav(animate: Boolean) {
        if (rail) { updateRail(); return }
        if (animate && Motion.on()) {
            TransitionManager.beginDelayedTransition(navBar, ChangeBounds().apply {
                duration = 450; interpolator = Motion.SpringInterpolator()
            })
        }
        val primary = attrColor("colorPrimary")
        val onPrimary = attrColor("colorOnPrimary")
        val muted = attrColor("colorOnSurfaceVariant")
        for ((t, item) in navItems) {
            val selected = t == tab
            val lp = item.layoutParams as LinearLayout.LayoutParams
            lp.weight = if (selected) 1.8f else 1f
            item.layoutParams = lp
            ViewCompat.setBackgroundTintList(item, android.content.res.ColorStateList.valueOf(if (selected) primary else 0))
            item.findViewById<ImageView>(R.id.navIcon).setColorFilter(if (selected) onPrimary else muted)
            val label = item.findViewById<TextView>(R.id.navLabel)
            label.setTextColor(onPrimary)
            label.visibility = if (selected) View.VISIBLE else View.GONE
            item.isSelected = selected
            item.contentDescription = t.label + if (selected) ", selected" else ""
        }
    }

    // StoryList.Host
    override fun snackbarAnchor(): View = navBar
    override fun openDiscover() = show(Tab.DISCOVER)
    override fun openSettings() { startActivity(Intent(this, SettingsActivity::class.java)) }
    override fun openFeedMenu(feed: Feed) { FeedMenu.show(this, feed) { today?.reload() } }
    fun openFeed(feed: Feed) { FeedActivity.open(this, feed.id) }
}
