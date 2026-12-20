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
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), StoryList.Host {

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
        }
        setContentView(R.layout.activity_main)
        pages = findViewById(R.id.pages)
        navBar = findViewById(R.id.navBar)
        addFeed = findViewById(R.id.addFeed)
        addFeed.setOnClickListener { show(Tab.DISCOVER) }
        Motion.press(addFeed)

        for (t in Tab.values()) {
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

    private fun updateNav(animate: Boolean) {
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
