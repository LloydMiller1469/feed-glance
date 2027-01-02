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
import android.widget.Toast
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
            prefs.todayFolder = intent.getStringExtra("folder")
            prefs.lengthFilter = intent.getStringExtra("length") ?: "any"
            prefs.openIn = intent.getStringExtra("openIn") ?: "reader"
            prefs.pullAtEnd = intent.getStringExtra("pullAtEnd") ?: "close"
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
            "discover" -> Tab.DISCOVER; "feeds" -> Tab.FEEDS; "saved", "history" -> Tab.SAVED; else -> Tab.TODAY
        }
        show(start, animate = false)
        if (savedInstanceState == null) handleOpen(intent)
        when (intent.getStringExtra("open")) {
            "settings" -> openSettings()
            "search" -> SearchActivity.open(this, intent.getStringExtra("q"))
            "mute" -> MuteActivity.open(this)
            "notifications" -> NotifySettingsActivity.open(this)
            "offline" -> OfflineActivity.open(this)
            "sync" -> SyncActivity.open(this)
            "opening" -> OpeningActivity.open(this)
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
            "discover" -> show(Tab.DISCOVER); "feeds" -> show(Tab.FEEDS); "saved", "history" -> show(Tab.SAVED); "today" -> show(Tab.TODAY)
        }
        handleOpen(intent)
    }

    /** Shortcuts from the app icon, and searches handed over from the share sheet. */
    private fun handleOpen(intent: Intent) {
        when (intent.getStringExtra("open")) {
            "discover" -> intent.getStringExtra("q")?.takeIf { it.isNotBlank() }?.let { q -> page(Tab.DISCOVER); discover?.search(q) }
            "history" -> saved?.showHistory(true)
            "refresh" -> { show(Tab.TODAY); today?.refreshFromNetwork() }
            "continue" -> lifecycleScope.launch {
                val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Db.get(this@MainActivity).lastOpened() }
                if (id != null) { if (!openStory(id, longArrayOf(id), null)) ArticleActivity.open(this@MainActivity, id, longArrayOf(id)) }
                else Toast.makeText(this@MainActivity, "Nothing to carry on with yet", Toast.LENGTH_SHORT).show()
            }
        }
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
        setNavHidden(false)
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
        showBadge()
    }

    // ---------------- Unread badge, and the tab bar stepping aside ----------------

    private var unread = 0

    override fun unreadChanged(count: Int) { unread = count; showBadge() }

    /** The unread count sits on Today's icon while you're on another tab. */
    private fun showBadge() {
        val badge = navItems[Tab.TODAY]?.findViewById<TextView>(R.id.navBadge) ?: return
        val show = !rail && tab != Tab.TODAY && unread > 0
        badge.visibility = if (show) View.VISIBLE else View.GONE
        badge.text = if (unread > 99) "99+" else unread.toString()
        // The count is read out as the tab's state, so its name stays simply "Today"
        navItems[Tab.TODAY]?.let { ViewCompat.setStateDescription(it, if (unread > 0) "$unread unread" else null) }
    }

    private var navHidden = false
    private var scrollSum = 0

    /** Scrolling down slides the tab bar away; scrolling up (or reaching the top) brings it back. */
    override fun listScrolled(dy: Int, atTop: Boolean) {
        if (rail) return
        if (atTop) { setNavHidden(false); return }
        scrollSum = if ((dy > 0) == (scrollSum > 0)) scrollSum + dy else dy
        if (scrollSum > dp(24)) setNavHidden(true) else if (scrollSum < -dp(16)) setNavHidden(false)
    }

    private fun setNavHidden(hide: Boolean) {
        if (hide == navHidden) return
        navHidden = hide
        val distance = (navBar.height + dp(24)).toFloat()
        val mini = findViewById<View>(R.id.mini)
        for ((v, by) in listOf(navBar to distance, mini to dp(70).toFloat())) {
            val target = if (hide) by else 0f
            if (Motion.on()) Motion.spring(v, androidx.dynamicanimation.animation.DynamicAnimation.TRANSLATION_Y, target, if (hide) 1f else 0.7f, 500f)
            else v.translationY = target
        }
    }

    // StoryList.Host
    override fun snackbarAnchor(): View? = if (navHidden) null else navBar
    override fun openDiscover() = show(Tab.DISCOVER)
    override fun openSettings() { startActivity(Intent(this, SettingsActivity::class.java)) }
    override fun openFeedMenu(feed: Feed) { FeedMenu.show(this, feed) { today?.reload() } }
    fun openFeed(feed: Feed) { FeedActivity.open(this, feed.id) }
}
