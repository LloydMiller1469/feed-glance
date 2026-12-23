package com.feedglance.app

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil.load
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A list of stories: Today, Saved, or one feed's stories. Handles opening, swiping,
 * marking read (including as you scroll past) and "Mark all read" with Undo.
 */
class StoryList(
    private val activity: AppCompatActivity,
    root: View,
    private val mode: Mode,
    private val feedId: Long? = null,
    private val host: Host,
) {
    enum class Mode { TODAY, SAVED, FEED }

    interface Host {
        /** Where the Undo message sits (above the tab bar). */
        fun snackbarAnchor(): View?
        fun openDiscover()
        fun openSettings()
        fun openFeedMenu(feed: Feed) {}
        /** Opens a story beside the list (tablets). False to open it in its own screen. */
        fun openStory(id: Long, ids: LongArray, from: View?): Boolean = false
        /** The list scrolled by [dy] (positive is down), or [atTop]: the tab bar steps aside and comes back. */
        fun listScrolled(dy: Int, atTop: Boolean) {}
        /** Today's unread count changed (for the badge on the tab bar). */
        fun unreadChanged(count: Int) {}
    }

    private sealed class Row {
        object Header : Row()
        object Favourites : Row()
        class Hero(val story: Story) : Row()
        class Section(val label: String, val markAll: Boolean) : Row()
        class Item(val story: Story) : Row()
        object Empty : Row()
        /** A feed you rarely read: offer to unfollow it. */
        class Insight(val insight: Db.Insight) : Row()
        /** The bottom of the list: "That's everything", with Mark all read. */
        object End : Row()
    }

    private val db = Db.get(activity)
    private val prefs = Prefs(activity)
    private val swipe: SwipeRefreshLayout = root.findViewById(R.id.swipe)
    val list: RecyclerView = root.findViewById(R.id.list)
    private val adapter = Adapter()
    private var rows: List<Row> = listOf(Row.Header)
    private var stories: List<Story> = emptyList()
    private var filter: Filter = if (mode == Mode.SAVED) Filter.SAVED else Filter.UNREAD
    private var counts = Db.Counts(0, 0, 0)
    private var feedsWithUnread = 0
    private var feed: Feed? = null
    private var loaded = false
    private var spinner: ObjectAnimator? = null
    private var refreshIcon: ImageButton? = null
    /** The story in the big card, kept there while you read and come back. */
    private var heroId: Long? = null
    /** Stories already marked read by scrolling past them, so each is only marked once. */
    private val scrolledPast = HashSet<Long>()
    /** Whether you've scrolled down since the list loaded (reaching the bottom only counts then). */
    private var scrolledDown = false
    /** Favourite feeds, for the row at the top of Today. */
    private var pinned: List<Feed> = emptyList()
    /** Stories that mention a mute word, shown dimmed (when they aren't hidden altogether). */
    private var muted: Set<Long> = emptySet()
    /** A row that was just swiped, to give it a little springy nudge as it settles back. */
    private var nudge: Pair<Long, Int>? = null
    private var style = prefs.listStyle
    /** On Saved: the History tab instead of saved stories. */
    private var history = false
    /** Unread stories per folder, for the folder chips on Today. */
    private var folderCounts: Map<String, Int> = emptyMap()
    private var folders: List<String> = emptyList()
    /** A suggestion about this feed (only on a feed's own list). */
    private var insight: Db.Insight? = null
    private val pill: MaterialButton? = root.findViewById(R.id.newPill)
    /** The settings the list was built with; if they change while you're away, it's loaded afresh. */
    private var loadedWith = ""
    private fun listSettings() = listOf(prefs.listStyle, prefs.favouritesFirst, prefs.muteWords, prefs.muteDim, prefs.muteWholeWords, prefs.oldestFirst,
        prefs.todayFolder, prefs.lengthFilter, prefs.openIn).toString()

    /** Shows Saved or History (on the Saved tab). */
    fun showHistory(on: Boolean) {
        if (mode != Mode.SAVED || on == history) return
        history = on
        reload()
        list.scrollToPosition(0)
    }

    /** The folder Today shows, if any. */
    private fun folder(): String? = if (mode == Mode.TODAY) prefs.todayFolder?.takeIf { it.isNotEmpty() && it in folders } else null

    /** Keeps stories of the chosen length: short is under 4 minutes, long is 10 or more. Unknown lengths are left out. */
    private fun byLength(all: List<Story>): List<Story> = when (if (mode == Mode.SAVED && history) "any" else prefs.lengthFilter) {
        "short" -> all.filter { it.words in 150 until 920 }
        "long" -> all.filter { it.words >= 2300 }
        else -> all
    }

    private val basePadding = list.paddingBottom
    private var playerShown = false

    /** Makes room at the bottom of the list for the podcast mini player. */
    fun playerShown(shown: Boolean, extra: Int = 0) {
        if (shown == playerShown) return
        playerShown = shown
        list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, basePadding + if (shown) activity.dp(76) + extra else 0)
    }

    /** The story open beside the list (wide screens), shown highlighted. */
    private var selectedId: Long? = null

    fun select(id: Long?) {
        if (id == selectedId) return
        val old = selectedId
        selectedId = id
        for (sid in listOfNotNull(old, id)) stories.firstOrNull { it.id == sid }?.let { s ->
            val pos = positionOf(s); if (pos >= 0) adapter.notifyItemChanged(pos)
        }
    }

    /** Oldest at the top? Today and Saved follow the app setting; a feed can have its own. */
    private fun oldestFirst(f: Feed? = feed) = when {
        mode == Mode.FEED && f != null && f.sortOrder >= 0 -> f.sortOrder == 1
        else -> prefs.oldestFirst
    }

    /** True when every story in this feed is an episode. */
    private fun isPodcast() = mode == Mode.FEED && stories.isNotEmpty() && stories.all { it.audioUrl != null }

    init {
        list.layoutManager = LinearLayoutManager(activity)
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Keep "18 min left" and the play buttons current
                var playingId: Long? = null
                Podcasts.now.collect { n ->
                    val id = n?.story?.id
                    if (id != playingId) {
                        listOfNotNull(playingId, id).forEach { sid -> stories.firstOrNull { it.id == sid }?.let { s ->
                            if (n != null && s.id == n.story.id) s.audioPosition = n.position
                            val pos = positionOf(s); if (pos >= 0) adapter.notifyItemChanged(pos)
                        } }
                        playingId = id
                    }
                }
            }
        }
        list.adapter = adapter
        list.itemAnimator?.changeDuration = 120
        list.addItemDecoration(Dividers(activity))
        swipe.setColorSchemeColors(activity.attrColor("colorPrimary"))
        swipe.setProgressBackgroundColorSchemeColor(activity.attrColor("colorSurfaceContainerHigh"))
        swipe.setOnRefreshListener { Haptics.tick(swipe); refreshFromNetwork() }
        pill?.setOnClickListener {
            hidePill()
            list.scrollToPosition(0)
            reload()
        }
        if (mode == Mode.SAVED) swipe.isEnabled = false
        ItemTouchHelper(SwipeActions()).attachToRecyclerView(list)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0) { scrolledDown = true; markScrolledPast() }
                val atTop = !rv.canScrollVertically(-1)
                host.listScrolled(dy, atTop)
                if (atTop) hidePill()
            }
            // The last few stories can never scroll off the top, so reaching the bottom counts for them
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                if (state == RecyclerView.SCROLL_STATE_IDLE && scrolledDown && !rv.canScrollVertically(1)) markRestAtBottom()
            }
        })
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var was = false
                Refresher.running.collect { running ->
                    setSpinning(running)
                    if (was && !running) {
                        // A refresh finished: show new stories if the list is at the top; otherwise offer them in a pill
                        if (!list.canScrollVertically(-1) || stories.isEmpty()) reload() else { reloadCounts(); offerNewStories() }
                    }
                    was = running
                }
            }
        }
    }

    // ---------------- Loading ----------------

    /** Loads the list afresh. Read stories leave the Unread list here, when you come back to it. */
    fun reload() {
        activity.lifecycleScope.launch {
            if (mode == Mode.TODAY) {
                folderCounts = withContext(Dispatchers.IO) { db.unreadByFolder() }
                folders = withContext(Dispatchers.IO) { db.folders() }
            }
            val result = withContext(Dispatchers.IO) {
                val f = feedId?.let { db.feed(it) }
                val list = if (mode == Mode.SAVED && history) db.history() else db.stories(filter, feedId, oldestFirst = oldestFirst(f), folder = folder())
                Triple(byLength(list), db.counts(), f)
            }
            insight = if (mode == Mode.FEED) withContext(Dispatchers.IO) { suggestion() } else null
            val unreadFeeds = withContext(Dispatchers.IO) { db.feedsWithUnread() }
            pinned = if (mode == Mode.TODAY) withContext(Dispatchers.IO) { db.pinnedFeeds() } else emptyList()
            val (kept, dimmed) = withContext(Dispatchers.Default) { applyMuteWords(result.first) }
            stories = kept; muted = dimmed; counts = result.second; feed = result.third; feedsWithUnread = unreadFeeds
            style = prefs.listStyle
            loadedWith = listSettings()
            if (mode == Mode.FEED && !loaded && filter == Filter.UNREAD && stories.isEmpty() && (feed?.unread ?: 0) == 0) {
                // A feed with nothing unread opens on All
                loaded = true; filter = Filter.ALL; reload(); return@launch
            }
            loaded = true
            scrolledPast.clear()
            scrolledDown = false
            heroId = null
            build()
        }
    }

    private fun reloadCounts() {
        activity.lifecycleScope.launch {
            counts = withContext(Dispatchers.IO) { db.counts() }
            feedsWithUnread = withContext(Dispatchers.IO) { db.feedsWithUnread() }
            adapter.notifyItemChanged(0)
        }
    }

    /** After the reader: picks up what was read or saved there, without reshuffling the list. */
    fun syncStates() {
        if (!loaded || listSettings() != loadedWith) { reload(); return }
        activity.lifecycleScope.launch {
            if (mode == Mode.TODAY) pinned = withContext(Dispatchers.IO) { db.pinnedFeeds() }
            val states = withContext(Dispatchers.IO) { db.states(stories.map { it.id }) }
            counts = withContext(Dispatchers.IO) { db.counts() }
            for (s in stories) states[s.id]?.let { (r, sv) -> s.read = r; s.saved = sv }
            if (hidesReadNow()) stories = stories.filter { !it.read }
            if (mode == Mode.SAVED && !history) stories = stories.filter { it.saved }
            build()
        }
    }

    private fun hidesReadNow() = prefs.hideReadNow && filter == Filter.UNREAD

    /** Leaves out (or dims) stories that mention a mute word. Saved stories are never hidden. */
    private fun applyMuteWords(all: List<Story>): Pair<List<Story>, Set<Long>> {
        if (mode == Mode.SAVED || prefs.muteWords.isEmpty()) return all to emptySet()
        val matcher = prefs.muteMatcher()
        val hits = all.filter { !it.saved && matcher(muteText(it)) != null }.map { it.id }.toHashSet()
        if (hits.isEmpty()) return all to emptySet()
        return if (prefs.muteDim) all to hits else all.filter { it.id !in hits } to emptySet()
    }

    private fun build() {
        val out = mutableListOf<Row>(Row.Header)
        if (mode == Mode.TODAY && pinned.isNotEmpty() && folder() == null) out += Row.Favourites
        insight?.let { out += Row.Insight(it) }
        if (stories.isEmpty()) {
            out += Row.Empty
        } else if (history) {
            // History: grouped by the day you opened each story
            var lastLabel: String? = null
            for (s in stories) {
                val label = dayLabel(s.openedAt, afterHero = false)
                if (label != lastLabel) { out += Row.Section(label, false); lastLabel = label }
                out += Row.Item(s)
            }
        } else {
            var rest = stories
            if (mode == Mode.TODAY && style == "cards" && !oldestFirst() && prefs.lengthFilter == "any") {
                val pictures = prefs.picturesAllowed()
                val hero = stories.firstOrNull { it.id == heroId }
                    ?: stories.take(12).firstOrNull { !it.read && pictures && it.imageUrl != null }
                    ?: stories.firstOrNull { !it.read } ?: stories.first()
                heroId = hero.id
                out += Row.Hero(hero)
                rest = stories - hero
            }
            val canMarkAll = filter != Filter.SAVED && stories.any { !it.read }
            val fromFavourites = if (mode == Mode.TODAY && prefs.favouritesFirst && folder() == null) rest.filter { it.feedPinned } else emptyList()
            if (fromFavourites.isNotEmpty() && fromFavourites.size < rest.size) {
                out += Row.Section("From your favourites", canMarkAll)
                fromFavourites.forEach { out += Row.Item(it) }
                out += Row.Section("Everything else", false)
                rest.filter { !it.feedPinned }.forEach { out += Row.Item(it) }
            } else {
                var lastLabel: String? = null
                var first = true
                for (s in rest) {
                    val label = dayLabel(s.published, afterHero = out.any { it is Row.Hero })
                    if (label != lastLabel) {
                        out += Row.Section(label, first && canMarkAll)
                        lastLabel = label; first = false
                    }
                    out += Row.Item(s)
                }
            }
        }
        if (stories.isNotEmpty() && ((mode != Mode.SAVED && filter != Filter.SAVED) || history)) out += Row.End
        rows = out
        adapter.notifyDataSetChanged()
        swipe.isRefreshing = false
    }

    fun refreshFromNetwork() {
        activity.lifecycleScope.launch {
            swipe.isRefreshing = true
            Refresher.refresh(activity, feedId)
            swipe.isRefreshing = false
            reload()
        }
    }

    fun scrollToTop() { list.smoothScrollToPosition(0) }

    private fun setSpinning(on: Boolean) {
        val icon = refreshIcon ?: return
        if (on && Motion.on()) {
            if (spinner == null) spinner = ObjectAnimator.ofFloat(icon, View.ROTATION, 0f, 360f).apply {
                duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator(); start()
            }
        } else {
            spinner?.cancel(); spinner = null; icon.rotation = 0f
        }
    }

    // ---------------- Actions ----------------

    private fun open(story: Story, from: View? = null) {
        // Feeds (or a setting) that open in the browser
        if (Opener.openStoryOutside(activity, story)) {
            counts = counts.copy(unread = (counts.unread - 1).coerceAtLeast(0))
            positionOf(story).let { if (it >= 0) adapter.notifyItemChanged(it) }
            adapter.notifyItemChanged(0)
            return
        }
        val ids = rows.mapNotNull { when (it) { is Row.Hero -> it.story.id; is Row.Item -> it.story.id; else -> null } }.toLongArray()
        // The article grows out of the story's picture, when it has one on screen
        val pic = from?.findViewById<View>(R.id.storyPicture)?.takeIf { it.isShown && it.width > 0 }
            ?: from?.findViewById<View>(R.id.heroPicture)?.takeIf { it.isShown && it.width > 0 }
        if (!host.openStory(story.id, ids, from)) ArticleActivity.open(activity, story.id, ids, pic ?: from)
    }

    // ---------------- New stories pill ----------------

    /** New stories arrived while you were scrolled down: offer them, rather than moving the list under you. */
    private fun offerNewStories() {
        if (mode != Mode.TODAY || pill == null) return
        activity.lifecycleScope.launch {
            val known = stories.map { it.id }.toHashSet()
            val fresh = withContext(Dispatchers.IO) { db.stories(Filter.UNREAD, null, folder = folder()) }.count { it.id !in known }
            if (fresh == 0) return@launch
            pill.text = if (fresh == 1) "1 new story" else "$fresh new stories"
            pill.contentDescription = pill.text.toString() + ". Tap to go to the top"
            if (pill.visibility != View.VISIBLE) {
                pill.visibility = View.VISIBLE
                Motion.enter(pill)
            }
        }
    }

    private fun hidePill() {
        val p = pill ?: return
        if (p.visibility == View.VISIBLE) p.animate().alpha(0f).setDuration(150).withEndAction { p.visibility = View.GONE; p.alpha = 1f }.start()
    }

    // ---------------- Feed insights ----------------

    /** Suggests unfollowing a feed you've stopped reading (only once Feed Glance has watched for three weeks). */
    private fun suggestion(): Db.Insight? {
        val f = db.feed(feedId ?: return null) ?: return null
        val since = System.currentTimeMillis() - 21 * Db.DAY
        if (f.addedAt > since || prefs.historySince > since || prefs.insightDismissed(f.id)) return null
        val i = db.insights(f.id).firstOrNull() ?: return null
        return i.takeIf { it.posted >= 20 && it.share < 0.1 && it.lastOpened < System.currentTimeMillis() - 14 * Db.DAY }
    }

    private fun bindInsight(v: View, i: Db.Insight) {
        v.findViewById<TextView>(R.id.insightTitle).text = "You skip most of ${i.title}"
        val weeks = Math.round(i.perWeek).toInt()
        v.findViewById<TextView>(R.id.insightText).text = "It posts about $weeks " + (if (weeks == 1) "story" else "stories") + " a week. " +
            "You've opened ${i.opened} of the last ${i.posted}" + (if (i.lastOpened == 0L) "." else ", none in " + sinceSpan(i.lastOpened) + ".")
        v.findViewById<View>(R.id.insightUnfollow).setOnClickListener { feed?.let { f -> FeedMenu.confirmUnfollow(activity, f) { activity.finish() } } }
        v.findViewById<View>(R.id.insightLess).setOnClickListener { b ->
            Haptics.confirm(b)
            activity.lifecycleScope.launch {
                withContext(Dispatchers.IO) { db.setMarkReadAfter(i.feedId, 1); prefs.dismissInsight(i.feedId) }
                insight = null; build()
                snackbar("Its stories now count as read after a day", null)
            }
        }
        v.findViewById<View>(R.id.insightKeep).setOnClickListener { prefs.dismissInsight(i.feedId); insight = null; build() }
        v.findViewById<View>(R.id.insightMore).setOnClickListener { InsightsActivity.open(activity, i.feedId) }
    }

    /** The story with this id is on screen elsewhere (the reader beside the list) and changed. */
    fun storyChanged(changed: Story) {
        val s = stories.firstOrNull { it.id == changed.id } ?: return
        val unreadBefore = !s.read
        s.read = changed.read; s.saved = changed.saved
        if (unreadBefore != !s.read) counts = counts.copy(unread = (counts.unread + if (s.read) -1 else 1).coerceAtLeast(0))
        val pos = positionOf(s)
        if (pos >= 0) adapter.notifyItemChanged(pos)
        adapter.notifyItemChanged(0)
    }

    private fun positionOf(story: Story) = rows.indexOfFirst { (it is Row.Item && it.story.id == story.id) || (it is Row.Hero && it.story.id == story.id) }

    private fun setRead(story: Story, read: Boolean, fromSwipe: Boolean) {
        story.read = read
        activity.lifecycleScope.launch(Dispatchers.IO) { db.setRead(listOf(story.id), read) }
        counts = counts.copy(unread = (counts.unread + if (read) -1 else 1).coerceAtLeast(0))
        if (read && fromSwipe && hidesReadNow()) {
            stories = stories.filter { it.id != story.id }
            build()
        } else {
            val pos = positionOf(story)
            if (pos >= 0) adapter.notifyItemChanged(pos)
            adapter.notifyItemChanged(0)
        }
    }

    private fun setSaved(story: Story, saved: Boolean) {
        story.saved = saved
        activity.lifecycleScope.launch(Dispatchers.IO) { db.setSaved(story.id, saved) }
        counts = counts.copy(saved = (counts.saved + if (saved) 1 else -1).coerceAtLeast(0))
        if (mode == Mode.SAVED && !saved) {
            stories = stories.filter { it.id != story.id }
            build()
            snackbar("Removed from Saved") { setSaved(story, true); stories = (stories + story).sortedByDescending { it.published }; build() }
        } else {
            val pos = positionOf(story)
            if (pos >= 0) adapter.notifyItemChanged(pos)
            if (saved && mode != Mode.SAVED) snackbar("Saved for later", null)
        }
    }

    private fun markAllRead() {
        Haptics.confirm(list)
        activity.lifecycleScope.launch {
            val ids = withContext(Dispatchers.IO) { db.unreadIds(feedId).also { db.setRead(it, true) } }
            if (ids.isEmpty()) return@launch
            val idSet = ids.toHashSet()
            for (s in stories) if (s.id in idSet) s.read = true
            counts = withContext(Dispatchers.IO) { db.counts() }
            feedsWithUnread = withContext(Dispatchers.IO) { db.feedsWithUnread() }
            if (hidesReadNow()) stories = emptyList()
            build()
            val n = ids.size
            snackbar(if (n == 1) "1 story marked read" else "$n stories marked read") {
                activity.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { db.setRead(ids, false) }
                    reload()
                }
            }
        }
    }

    private fun markScrolledPast() {
        if (!prefs.readOnScroll || filter == Filter.SAVED) return
        val lm = list.layoutManager as LinearLayoutManager
        val firstVisible = lm.findFirstVisibleItemPosition()
        if (firstVisible <= 0) return
        val newlyRead = mutableListOf<Story>()
        for (i in 0 until firstVisible) {
            val s = when (val r = rows.getOrNull(i)) { is Row.Item -> r.story; is Row.Hero -> r.story; else -> null } ?: continue
            if (!s.read && scrolledPast.add(s.id)) { s.read = true; newlyRead += s }
        }
        if (newlyRead.isEmpty()) return
        activity.lifecycleScope.launch(Dispatchers.IO) { db.setRead(newlyRead.map { it.id }, true) }
        counts = counts.copy(unread = (counts.unread - newlyRead.size).coerceAtLeast(0))
        list.post { adapter.notifyItemChanged(0) }
    }

    /** At the bottom, with "mark read as you scroll" on: the stories still on screen count as read too. */
    private fun markRestAtBottom() {
        if (!prefs.readOnScroll || filter == Filter.SAVED || mode == Mode.SAVED) return
        val rest = rows.mapNotNull { when (it) { is Row.Item -> it.story; is Row.Hero -> it.story; else -> null } }
            .filter { !it.read && scrolledPast.add(it.id) }
        if (rest.isEmpty()) return
        rest.forEach { it.read = true }
        val ids = rest.map { it.id }
        activity.lifecycleScope.launch(Dispatchers.IO) { db.setRead(ids, true) }
        counts = counts.copy(unread = (counts.unread - rest.size).coerceAtLeast(0))
        // Redraw every row on screen, so none is left showing as unread
        list.post { adapter.notifyItemRangeChanged(0, rows.size) }
        snackbar(if (rest.size == 1) "Last story marked read" else "Last ${rest.size} stories marked read") {
            activity.lifecycleScope.launch {
                withContext(Dispatchers.IO) { db.setRead(ids, false) }
                rest.forEach { it.read = false; scrolledPast.remove(it.id) }
                scrolledDown = false
                counts = counts.copy(unread = counts.unread + rest.size)
                adapter.notifyItemRangeChanged(0, rows.size)
            }
        }
    }

    private fun bindEnd(v: View) {
        val button = v.findViewById<MaterialButton>(R.id.endMarkAll)
        if (history) {
            v.findViewById<TextView>(R.id.endTitle).text = "That's the last 30 days"
            v.findViewById<TextView>(R.id.endText).text = "Stories you open stay here for 30 days."
            button.visibility = View.VISIBLE
            button.text = "Clear history"; button.setIconResource(R.drawable.ic_close)
            button.setOnClickListener {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                    .setTitle("Clear history?")
                    .setMessage("Stories stay where they are; this only empties the History list.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ -> activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.clearHistory() }; reload() } }
                    .show()
            }
            return
        }
        button.text = "Mark all read"; button.setIconResource(R.drawable.ic_check)
        val unread = stories.count { !it.read }
        v.findViewById<TextView>(R.id.endTitle).text = if (unread == 0) "You're all caught up" else "That's everything"
        v.findViewById<TextView>(R.id.endText).text = when {
            unread == 0 -> "New stories will show up here."
            unread == 1 -> "1 story here is still unread."
            else -> "$unread stories here are still unread."
        }
        v.findViewById<View>(R.id.endMarkAll).apply {
            visibility = if (unread > 0) View.VISIBLE else View.GONE
            setOnClickListener { markAllRead() }
        }
    }

    private fun snackbar(text: String, undo: (() -> Unit)?) {
        val bar = Snackbar.make(list, text, if (undo != null) 5000 else Snackbar.LENGTH_SHORT)
        host.snackbarAnchor()?.let { bar.anchorView = it }
        if (undo != null) bar.setAction("Undo") { undo() }
        bar.setActionTextColor(ContextCompat.getColor(activity, R.color.snackbar_action))
        bar.show()
    }

    // ---------------- Header text ----------------

    private fun sentence(): CharSequence = when (mode) {
        Mode.SAVED -> if (history) (if (stories.isEmpty()) "Stories you open will show up here." else "Stories you've opened in the last 30 days.") else when (counts.saved) {
            0 -> "Nothing saved yet."
            1 -> "1 story saved for later."
            else -> "${counts.saved} stories saved for later."
        }
        Mode.FEED -> {
            val f = feed
            when {
                f == null -> ""
                isPodcast() -> "Podcast · " + (if (f.unread == 0) "all played" else "${f.unread} new")
                f.lastError != null -> "${f.unread} unread · ${f.lastError}"
                f.lastFetch > 0 -> "${f.unread} unread · updated ${agoPhrase(f.lastFetch).lowercase()}"
                else -> "${f.unread} unread"
            }
        }
        Mode.TODAY -> when {
            counts.feeds == 0 -> "Follow a few feeds to get started."
            folder() != null -> (folderCounts[folder()] ?: 0).let { n -> if (n == 0) highlight("", "All caught up", " in ${folder()}.") else highlight("", "$n new", " in ${folder()}.") }
            counts.unread == 0 -> highlight("You're ", "all caught up", ".")
            else -> highlight("", "${counts.unread} new", " " + (if (counts.unread == 1) "story" else "stories") +
                " from $feedsWithUnread " + (if (feedsWithUnread == 1) "feed." else "feeds."))
        }
    }

    private fun highlight(before: String, bold: String, after: String): CharSequence {
        val sb = android.text.SpannableStringBuilder(before)
        val start = sb.length
        sb.append(bold)
        sb.setSpan(android.text.style.ForegroundColorSpan(activity.attrColor("colorPrimary")), start, sb.length, 0)
        sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), start, sb.length, 0)
        sb.append(after)
        return sb
    }

    // ---------------- Adapter ----------------

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Header -> 0; is Row.Hero -> 1; is Row.Section -> 2; is Row.Empty -> 4; is Row.Favourites -> 7; is Row.End -> 8; is Row.Insight -> 9
            is Row.Item -> when (style) { "compact" -> 5; "magazine" -> 6; else -> 3 }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            val layout = when (viewType) {
                0 -> R.layout.item_header; 1 -> R.layout.item_hero; 2 -> R.layout.item_section
                3 -> R.layout.item_story; 5 -> R.layout.item_compact; 6 -> R.layout.item_magazine
                7 -> R.layout.item_favourites; 8 -> R.layout.item_end; 9 -> R.layout.item_insight; else -> R.layout.item_empty
            }
            val v = inf.inflate(layout, parent, false)
            if (viewType == 1) Motion.press(v)
            if (viewType == 6) Motion.press(v.findViewById(R.id.magCard))
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView
            when (val row = rows[position]) {
                is Row.Header -> bindHeader(v)
                is Row.Hero -> bindHero(v, row.story)
                is Row.Section -> bindSection(v, row)
                is Row.Item -> bindStory(v, row.story)
                is Row.Empty -> bindEmpty(v)
                is Row.End -> bindEnd(v)
                is Row.Insight -> bindInsight(v, row.insight)
                is Row.Favourites -> bindFavourites(v)
            }
        }
    }

    private fun bindHeader(v: View) {
        val title = v.findViewById<TextView>(R.id.headTitle)
        val back = v.findViewById<ImageButton>(R.id.headBack)
        val action = v.findViewById<ImageButton>(R.id.headAction)
        val action2 = v.findViewById<ImageButton>(R.id.headAction2)
        val chips = v.findViewById<ChipGroup>(R.id.headChips)
        // The sort order shows in the sentence, which keeps the button short
        val sentence = android.text.SpannableStringBuilder(sentence())
        if (!history) when (prefs.lengthFilter) { "short" -> sentence.append(" Short reads only."); "long" -> sentence.append(" Long reads only.") }
        if (oldestFirst() && !history) sentence.append(" Oldest first.")
        v.findViewById<TextView>(R.id.headSentence).text = sentence
        bindFolders(v)
        when (mode) {
            Mode.TODAY -> {
                host.unreadChanged(counts.unread)
                title.text = "Today"
                v.findViewById<ImageButton>(R.id.headSearch).apply {
                    visibility = View.VISIBLE
                    setOnClickListener { SearchActivity.open(activity) }
                }
                action2.visibility = View.VISIBLE
                action2.setImageResource(R.drawable.ic_settings); action2.contentDescription = "Settings"
                action2.setOnClickListener { host.openSettings() }
            }
            Mode.SAVED -> { title.text = "Saved"; action.visibility = View.GONE }
            Mode.FEED -> {
                title.text = feed?.title ?: ""
                title.textSize = 24f
                back.visibility = View.VISIBLE
                back.setOnClickListener { activity.finish() }
                action2.visibility = View.VISIBLE
                action2.setImageResource(R.drawable.ic_more); action2.contentDescription = "More for this feed"
                action2.setOnClickListener { feed?.let { host.openFeedMenu(it) } }
            }
        }
        if (action.visibility == View.VISIBLE) {
            refreshIcon = action
            action.setOnClickListener { refreshFromNetwork() }
            setSpinning(Refresher.running.value)
        }
        if (mode == Mode.SAVED && chips.childCount == 0) {
            // Saved, or History: the stories you've opened
            chips.visibility = View.VISIBLE
            for ((label, h) in listOf("Saved" to false, "History" to true)) {
                chips.addView(Chip(v.context).apply {
                    text = label; isCheckable = true; isCheckedIconVisible = true; setEnsureMinTouchTargetSize(false)
                    tag = h; id = View.generateViewId()
                })
            }
            chips.setOnCheckedStateChangeListener { group, ids ->
                val h = ids.firstOrNull()?.let { group.findViewById<Chip>(it)?.tag as? Boolean } ?: return@setOnCheckedStateChangeListener
                showHistory(h)
            }
        }
        if (mode == Mode.SAVED) for (i in 0 until chips.childCount) {
            val chip = chips.getChildAt(i) as Chip
            if ((chip.tag == history) != chip.isChecked) chip.isChecked = chip.tag == history
        }
        if (mode != Mode.SAVED && chips.childCount == 0) {
            chips.visibility = View.VISIBLE
            for ((label, f) in listOf((if (isPodcast()) "Unplayed" else "Unread") to Filter.UNREAD, "All" to Filter.ALL)) {
                val chip = Chip(v.context).apply {
                    text = label
                    isCheckable = true
                    isCheckedIconVisible = true
                    setEnsureMinTouchTargetSize(false)
                    tag = f
                    id = View.generateViewId()
                }
                chips.addView(chip)
            }
            chips.setOnCheckedStateChangeListener { group, ids ->
                val chosen = ids.firstOrNull()?.let { group.findViewById<Chip>(it)?.tag as? Filter } ?: return@setOnCheckedStateChangeListener
                if (chosen != filter) { filter = chosen; reload() }
            }
        }
        if (mode != Mode.SAVED) for (i in 0 until chips.childCount) {
            val chip = chips.getChildAt(i) as Chip
            if ((chip.tag == filter) != chip.isChecked) chip.isChecked = chip.tag == filter
        }
        val styleButton = v.findViewById<MaterialButton>(R.id.headStyle)
        styleButton.visibility = if (history) View.GONE else View.VISIBLE
        styleButton.text = when (style) { "compact" -> "Compact"; "magazine" -> "Magazine"; else -> "Cards" }
        styleButton.contentDescription = "List style: ${styleButton.text}"
        styleButton.setOnClickListener { chooseStyle(it) }
    }

    /** Folder chips on Today: All, then each folder with its unread count. */
    private fun bindFolders(v: View) {
        val scroller = v.findViewById<View>(R.id.headFolderScroll) ?: return
        val group = v.findViewById<ChipGroup>(R.id.headFolders)
        if (mode != Mode.TODAY || folders.isEmpty()) { scroller.visibility = View.GONE; return }
        scroller.visibility = View.VISIBLE
        group.setOnCheckedStateChangeListener(null)
        group.removeAllViews()
        val current = folder()
        val all = folderCounts.values.sum()
        for (name in listOf<String?>(null) + folders) {
            val n = if (name == null) all else folderCounts[name] ?: 0
            group.addView(Chip(v.context).apply {
                text = (name ?: "All") + if (n > 0) "  $n" else ""
                isCheckable = true; isCheckedIconVisible = true; setEnsureMinTouchTargetSize(false)
                isChecked = name == current
                tag = name ?: ""
                id = View.generateViewId()
                contentDescription = (name ?: "All folders") + ", $n unread"
            })
        }
        group.setOnCheckedStateChangeListener { g, ids ->
            val chosen = ids.firstOrNull()?.let { g.findViewById<Chip>(it)?.tag as? String } ?: ""
            if (chosen != (current ?: "")) {
                prefs.todayFolder = chosen
                heroId = null
                reload(); list.scrollToPosition(0)
            }
        }
    }

    /** Cards, Compact or Magazine, and (on Today) whether favourites come first. */
    private fun chooseStyle(anchor: View) {
        val menu = androidx.appcompat.widget.PopupMenu(activity, anchor)
        val styles = listOf("cards" to "Cards", "compact" to "Compact", "magazine" to "Magazine")
        styles.forEachIndexed { i, (key, label) -> menu.menu.add(1, i, i, label).isChecked = key == style }
        menu.menu.setGroupCheckable(1, true, true)
        val oldest = oldestFirst()
        menu.menu.add(3, 20, 20, "Newest first").isChecked = !oldest
        menu.menu.add(3, 21, 21, "Oldest first").isChecked = oldest
        menu.menu.setGroupCheckable(3, true, true)
        val lengths = listOf("any" to "Any length", "short" to "Short reads (under 4 min)", "long" to "Long reads (10 min or more)")
        lengths.forEachIndexed { i, (key, label) -> menu.menu.add(4, 40 + i, 40 + i, label).isChecked = key == prefs.lengthFilter }
        menu.menu.setGroupCheckable(4, true, true)
        if (mode == Mode.TODAY) menu.menu.add(2, 10, 30, "Favourites first").apply { isCheckable = true; isChecked = prefs.favouritesFirst }
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                10 -> prefs.favouritesFirst = !prefs.favouritesFirst
                40, 41, 42 -> {
                    prefs.lengthFilter = lengths[item.itemId - 40].first
                    loadedWith = ""; heroId = null
                    reload(); list.scrollToPosition(0)
                    return@setOnMenuItemClickListener true
                }
                20, 21 -> {
                    val wantOldest = item.itemId == 21
                    val f = feed
                    if (mode == Mode.FEED && f != null) {
                        // This feed only; back to "as the app" if it matches the app's setting
                        val order = if (wantOldest == prefs.oldestFirst) -1 else if (wantOldest) 1 else 0
                        activity.lifecycleScope.launch { withContext(Dispatchers.IO) { db.setSortOrder(f.id, order) }; reload(); list.scrollToPosition(0) }
                        return@setOnMenuItemClickListener true
                    }
                    prefs.oldestFirst = wantOldest
                    loadedWith = ""
                    reload(); list.scrollToPosition(0)
                    return@setOnMenuItemClickListener true
                }
                else -> { prefs.listStyle = styles[item.itemId].first; style = prefs.listStyle }
            }
            loadedWith = listSettings()
            heroId = null
            build()
            list.scrollToPosition(0)
            true
        }
        menu.show()
    }

    private fun bindFavourites(v: View) {
        val row = v.findViewById<android.widget.LinearLayout>(R.id.favRow)
        row.removeAllViews()
        val inf = LayoutInflater.from(activity)
        for (f in pinned) {
            val cell = inf.inflate(R.layout.item_favourite, row, false)
            cell.findViewById<SiteIconView>(R.id.favIcon).set(f.title, f.iconUrl, dim = f.unread == 0)
            cell.findViewById<TextView>(R.id.favName).text = f.title
            cell.findViewById<TextView>(R.id.favCount).apply {
                visibility = if (f.unread > 0) View.VISIBLE else View.INVISIBLE
                text = if (f.unread > 99) "99+" else f.unread.toString()
            }
            cell.contentDescription = "${f.title}, ${f.unread} unread"
            cell.setOnClickListener { FeedActivity.open(activity, f.id) }
            cell.setOnLongClickListener { host.openFeedMenu(f); true }
            Motion.press(cell)
            row.addView(cell)
        }
        // "Pin": choose favourites
        val add = inf.inflate(R.layout.item_favourite, row, false)
        add.findViewById<TextView>(R.id.favName).text = "Pin"
        add.findViewById<TextView>(R.id.favCount).visibility = View.INVISIBLE
        val icon = add.findViewById<SiteIconView>(R.id.favIcon)
        icon.visibility = View.INVISIBLE
        (icon.parent as ViewGroup).addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_plus)
            imageTintList = android.content.res.ColorStateList.valueOf(activity.attrColor("colorOnSurfaceVariant"))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = activity.dp(17).toFloat()
                setStroke(activity.dp(1), activity.attrColor("colorOutline"))
            }
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = android.widget.FrameLayout.LayoutParams(activity.dp(56), activity.dp(56), android.view.Gravity.BOTTOM or android.view.Gravity.START)
        })
        add.contentDescription = "Choose favourite feeds"
        add.setOnClickListener { FeedMenu.pickFavourites(activity) { reload() } }
        Motion.press(add)
        row.addView(add)
    }

    private fun bindHero(v: View, s: Story) {
        val box = v.findViewById<View>(R.id.heroPictureBox)
        val pic = v.findViewById<ImageView>(R.id.heroPicture)
        if (s.imageUrl != null && prefs.picturesAllowed()) {
            box.visibility = View.VISIBLE
            pic.load(s.imageUrl) { listener(onError = { _, _ -> box.visibility = View.GONE }) }
        } else box.visibility = View.GONE
        v.findViewById<View>(R.id.heroVideo).visibility = if (s.videoUrl != null) View.VISIBLE else View.GONE
        v.findViewById<TextView>(R.id.heroSource).text = "${s.feedTitle} · ${shortAge(s.published)}"
        v.findViewById<TextView>(R.id.heroTitle).text = s.title
        v.findViewById<TextView>(R.id.heroNote).text = listOfNotNull(if (s.read) "Read" else null, s.author).joinToString(" · ")
        val save = v.findViewById<ImageButton>(R.id.heroSave)
        save.setImageResource(if (s.saved) R.drawable.ic_saved_filled else R.drawable.ic_saved)
        save.contentDescription = if (s.saved) "Saved. Tap to remove from Saved" else "Save for later"
        save.setOnClickListener { setSaved(s, !s.saved) }
        v.setOnClickListener { open(s, v) }
    }

    private fun bindSection(v: View, row: Row.Section) {
        v.findViewById<TextView>(R.id.sectionTitle).text = row.label
        val b = v.findViewById<MaterialButton>(R.id.sectionAction)
        b.visibility = if (row.markAll) View.VISIBLE else View.GONE
        b.text = "Mark all read"
        b.setOnClickListener { markAllRead() }
    }

    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun bindStory(v: View, s: Story) {
        val dimmed = s.id in muted
        v.findViewById<View>(R.id.storyDot).visibility = if (s.read) (if (style == "compact") View.INVISIBLE else View.GONE) else View.VISIBLE
        v.findViewById<SiteIconView>(R.id.storyIcon)?.let { icon ->
            icon.visibility = if (mode == Mode.FEED && style == "cards") View.GONE else View.VISIBLE
            icon.set(s.feedTitle, s.feedIcon, dim = s.read && style == "compact")
        }
        val episode = Podcasts.lengthLabel(s)
        val length = if (episode == null) readingTime(s.words) else null
        val sourceName = if (s.feedUrl == Db.LINKS) (s.author ?: FeedParser.hostOf(s.url ?: "")) else s.feedTitle
        val source = when {
            history -> listOfNotNull(sourceName, "read " + agoPhrase(s.openedAt).lowercase()).joinToString(" · ")
            mode == Mode.FEED -> listOfNotNull(episode, shortAge(s.published), length, if (episode == null && length == null) s.author else null).joinToString(" · ")
            else -> listOfNotNull(sourceName, episode, shortAge(s.published), length).joinToString(" · ")
        }
        v.findViewById<ImageButton>(R.id.storyPlay)?.let { play ->
            play.visibility = if (s.audioUrl != null) View.VISIBLE else View.GONE
            if (s.audioUrl != null) {
                val now = Podcasts.now.value
                val playing = now != null && now.story.id == s.id && now.playing
                play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
                play.contentDescription = (if (playing) "Pause " else "Play ") + s.title
                play.setOnClickListener {
                    if (Podcasts.now.value?.story?.id == s.id) Podcasts.toggle() else Podcasts.play(activity, s)
                    play.postDelayed({ val pos = positionOf(s); if (pos >= 0) adapter.notifyItemChanged(pos) }, 400)
                }
                Motion.press(play)
            }
        }
        v.findViewById<TextView>(R.id.storySource).text = if (dimmed) "$source · Muted" else source
        val title = v.findViewById<TextView>(R.id.storyTitle)
        title.text = s.title
        title.typeface = if (s.read) Typeface.DEFAULT else medium
        title.setTextColor(activity.attrColor(if (s.read) "colorOnSurfaceVariant" else "colorOnSurface"))
        val box = v.findViewById<View>(R.id.storyPictureBox)
        val pic = v.findViewById<ImageView>(R.id.storyPicture)
        if (box != null && pic != null) {
            if (s.imageUrl != null && prefs.picturesAllowed() && !(style == "cards" && s.audioUrl != null)) {
                box.visibility = View.VISIBLE
                pic.alpha = if (s.read) 0.75f else 1f
                pic.load(s.imageUrl) { listener(onError = { _, _ -> box.visibility = View.GONE }) }
            } else box.visibility = View.GONE
            v.findViewById<View>(R.id.storyVideo)?.visibility = if (s.videoUrl != null) View.VISIBLE else View.GONE
        }
        v.findViewById<TextView>(R.id.storySnippet)?.let { snip ->
            // Magazine cards without a picture show a line or two of the story instead
            val text = if (box?.visibility == View.VISIBLE) null else plainText(s.summary)?.take(220)
            snip.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
            snip.text = text
        }
        v.alpha = if (dimmed) 0.45f else 1f
        if (style != "magazine") v.setBackgroundColor(activity.attrColor(if (s.id == selectedId) "colorSecondaryContainer" else "colorSurface"))
        val target = v.findViewById<View>(R.id.magCard) ?: v
        target.contentDescription = (if (s.read) "" else "Unread. ") + (if (dimmed) "Muted. " else "") + "${s.title}. ${s.feedTitle}, ${shortAge(s.published)}"
        target.setOnClickListener { open(s, target) }
        // A swiped row springs back into place with a little overshoot
        val n = nudge
        if (n != null && n.first == s.id) {
            nudge = null
            if (Motion.on()) {
                v.translationX = n.second * v.dp(56).toFloat()
                v.post { Motion.spring(v, androidx.dynamicanimation.animation.DynamicAnimation.TRANSLATION_X, 0f, 0.42f, 420f) }
            }
        } else if (v.translationX != 0f && nudge == null) v.translationX = 0f
    }

    private fun bindEmpty(v: View) {
        val title = v.findViewById<TextView>(R.id.emptyTitle)
        val text = v.findViewById<TextView>(R.id.emptyText)
        val button = v.findViewById<MaterialButton>(R.id.emptyButton)
        val icon = v.findViewById<ImageView>(R.id.emptyIcon)
        button.visibility = View.GONE
        when {
            mode == Mode.TODAY && counts.feeds == 0 -> {
                icon.setImageResource(R.drawable.ic_feeds)
                title.text = "Nothing to read yet"
                text.text = "Follow a few sites and their new stories will land here."
                button.visibility = View.VISIBLE; button.text = "Find feeds"
                button.setOnClickListener { host.openDiscover() }
            }
            mode == Mode.SAVED -> {
                icon.setImageResource(R.drawable.ic_saved)
                title.text = "Nothing saved"
                text.text = "Tap the bookmark on a story, or swipe it, to keep it here for later."
            }
            filter == Filter.UNREAD -> {
                icon.setImageResource(R.drawable.ic_read)
                title.text = "All caught up"
                text.text = "New stories will appear here as your feeds update."
                button.visibility = View.VISIBLE; button.text = "Show all stories"
                button.setOnClickListener { filter = Filter.ALL; reload() }
            }
            else -> {
                icon.setImageResource(R.drawable.ic_feeds)
                title.text = "No stories yet"
                text.text = feed?.lastError ?: "Pull down to check for new stories."
            }
        }
    }

    // ---------------- Dividers between stories ----------------

    private inner class Dividers(context: Context) : RecyclerView.ItemDecoration() {
        private val paint = Paint().apply { color = context.attrColor("colorOutlineVariant") }
        override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i)
                val pos = parent.getChildAdapterPosition(child)
                if (pos <= 0 || pos >= rows.size) continue
                if (style != "magazine" && rows[pos] is Row.Item && rows[pos - 1] is Row.Item) {
                    val y = child.top + child.translationY
                    c.drawRect(child.left.toFloat(), y, child.right.toFloat(), y + 1.5f, paint)
                }
            }
        }
    }

    // ---------------- Swipe actions ----------------

    private inner class SwipeActions : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 14 * activity.resources.displayMetrics.scaledDensity
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        private fun action(dir: Int) = if (dir == ItemTouchHelper.RIGHT) prefs.swipeRight else prefs.swipeLeft

        override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
            val pos = vh.bindingAdapterPosition
            if (pos < 0 || rows.getOrNull(pos) !is Row.Item) return 0
            var dirs = 0
            if (prefs.swipeRight != "none") dirs = dirs or ItemTouchHelper.RIGHT
            if (prefs.swipeLeft != "none") dirs = dirs or ItemTouchHelper.LEFT
            return dirs
        }

        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
        override fun getSwipeThreshold(vh: RecyclerView.ViewHolder) = 0.3f
        override fun getSwipeEscapeVelocity(defaultValue: Float) = defaultValue * 3

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
            val pos = vh.bindingAdapterPosition
            val story = (rows.getOrNull(pos) as? Row.Item)?.story ?: return
            nudge = story.id to (if (direction == ItemTouchHelper.RIGHT) 1 else -1)
            adapter.notifyItemChanged(pos)   // springs the row back into place
            when (action(direction)) {
                "read" -> setRead(story, !story.read, fromSwipe = true)
                "save" -> setSaved(story, !story.saved)
            }
        }

        /** The row last past the point where letting go acts, so the tick happens once each time. */
        private var pastThreshold: Long? = null

        override fun onChildDraw(c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, state: Int, active: Boolean) {
            val v = vh.itemView
            if (active) {
                val past = kotlin.math.abs(dX) > v.width * getSwipeThreshold(vh)
                val id = vh.itemId.takeIf { it != RecyclerView.NO_ID } ?: vh.bindingAdapterPosition.toLong()
                if (past && pastThreshold != id) { pastThreshold = id; Haptics.tick(v) }
                if (!past && pastThreshold == id) pastThreshold = null
            }
            val pos = vh.bindingAdapterPosition
            val story = (rows.getOrNull(pos) as? Row.Item)?.story
            if (dX != 0f && story != null) {
                val right = dX > 0
                val act = action(if (right) ItemTouchHelper.RIGHT else ItemTouchHelper.LEFT)
                val (bg, fg, label, iconRes) = when (act) {
                    "read" -> Quad(activity.attrColor("colorPrimary"),
                        activity.attrColor("colorOnPrimary"),
                        if (story.read) "Mark unread" else "Mark read", if (story.read) R.drawable.ic_unread else R.drawable.ic_read)
                    else -> Quad(ContextCompat.getColor(activity, R.color.amber), ContextCompat.getColor(activity, R.color.on_amber),
                        if (story.saved) "Remove" else "Save", R.drawable.ic_saved)
                }
                val r = v.dp(20).toFloat()
                val rect = RectF(v.left.toFloat(), v.top.toFloat() + v.dp(4), v.right.toFloat(), v.bottom.toFloat() - v.dp(4))
                paint.color = bg
                c.drawRoundRect(rect, r, r, paint)
                val icon = ContextCompat.getDrawable(activity, iconRes)?.mutate()
                val size = v.dp(22)
                textPaint.color = fg
                val textW = textPaint.measureText(label)
                val cy = rect.centerY()
                val pad = v.dp(20)
                val iconLeft = if (right) v.left + pad else (v.right - pad - textW - v.dp(8) - size).toInt()
                icon?.setTint(fg)
                icon?.setBounds(iconLeft, (cy - size / 2).toInt(), iconLeft + size, (cy + size / 2).toInt())
                icon?.draw(c)
                c.drawText(label, (iconLeft + size + v.dp(8)).toFloat(), cy + textPaint.textSize / 3, textPaint)
            }
            super.onChildDraw(c, rv, vh, dX, dY, state, active)
        }
    }

    private data class Quad(val a: Int, val b: Int, val c: String, val d: Int)
}

/** The words a mute word is checked against: the title and the start of the story. */
fun muteText(s: Story): String = s.title + " " + (plainText(s.summary)?.take(600) ?: "")

/** Text without markup, roughly, for snippets and matching. */
fun plainText(html: String?): String? {
    if (html.isNullOrBlank()) return null
    return html.replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace(Regex("\\s+"), " ").trim().ifBlank { null }
}

/** "3 min" for stories long enough for it to mean something. */
fun readingTime(words: Int): String? = if (words < 150) null else "${maxOf(1, Math.round(words / 230f))} min"
