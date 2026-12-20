package com.feedglance.app

import android.content.Context
import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Finding new feeds: paste an address, search by name, or browse a topic. */
class DiscoverPage(private val activity: MainActivity, root: View) {
    private val input: EditText = root.findViewById(R.id.discoverInput)
    private val clear: ImageButton = root.findViewById(R.id.discoverClear)
    private val topics: ChipGroup = root.findViewById(R.id.discoverTopics)
    private val progress: View = root.findViewById(R.id.discoverProgress)
    private val status: TextView = root.findViewById(R.id.discoverStatus)
    private val pick: MaterialCardView = root.findViewById(R.id.discoverPick)
    private val listTitle: TextView = root.findViewById(R.id.discoverListTitle)
    private val list: LinearLayout = root.findViewById(R.id.discoverList)
    private val scroll: androidx.core.widget.NestedScrollView = root.findViewById(R.id.discoverScroll)
    private val db = Db.get(activity)
    private var following: Set<String> = emptySet()
    private val busy = HashSet<String>()
    private var shown: List<FeedSuggestion> = emptyList()
    private var searchJob: Job? = null
    private var lastQuery: String? = null

    init {
        val all = Discovery.topics(activity)
        for (t in all) {
            topics.addView(Chip(activity).apply {
                text = t.name; isCheckable = true; isCheckedIconVisible = true
                setEnsureMinTouchTargetSize(false); id = View.generateViewId(); tag = t.name
            })
        }
        topics.setOnCheckedStateChangeListener { group, ids ->
            val name = ids.firstOrNull()?.let { group.findViewById<Chip>(it)?.tag as? String } ?: return@setOnCheckedStateChangeListener
            showTopic(name)
        }
        input.setOnEditorActionListener { _, actionId, event ->
            // The keyboard's search key, or Enter on a hardware keyboard (which also sends a key-up: ignore that)
            when {
                actionId == EditorInfo.IME_ACTION_SEARCH -> { search(input.text.toString()); true }
                event?.keyCode == KeyEvent.KEYCODE_ENTER -> { if (event.action == KeyEvent.ACTION_DOWN) search(input.text.toString()); true }
                else -> false
            }
        }
        input.doAfterTextChanged { clear.visibility = if (it.isNullOrEmpty()) View.GONE else View.VISIBLE }
        clear.setOnClickListener {
            input.setText("")
            searchJob?.cancel()
            status.visibility = View.GONE; progress.visibility = View.GONE
            showTopic(selectedTopic() ?: all.first().name)
        }
        refreshFollowing()
        (topics.getChildAt(0) as? Chip)?.isChecked = true
    }

    private fun selectedTopic(): String? = topics.checkedChipId.takeIf { it != View.NO_ID }?.let { topics.findViewById<Chip>(it)?.tag as? String }

    /** Re-reads which feeds you follow, so the buttons are right after following or unfollowing elsewhere. */
    fun refreshFollowing() {
        activity.lifecycleScope.launch {
            following = withContext(Dispatchers.IO) { db.feedUrls() }
            val rec = withContext(Dispatchers.IO) { try { Discovery.recommendation(activity) } catch (e: Exception) { null } }
            bindPick(rec)
            renderList()
        }
    }

    fun focusSearch() {
        input.requestFocus()
        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0)
    }

    private fun hideKeyboard() {
        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }

    private fun showTopic(name: String) {
        val t = Discovery.topics(activity).firstOrNull { it.name == name } ?: return
        if (input.text.isNotEmpty()) input.setText("")
        status.visibility = View.GONE
        listTitle.text = "Popular in ${t.name}"
        shown = t.feeds
        renderList()
    }

    /** Looks up what was typed, or pasted, or shared from a browser. */
    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        // The same search already under way: let it finish
        if (q == lastQuery && searchJob?.isActive == true) return
        lastQuery = q
        if (input.text.toString() != q) input.setText(q)
        hideKeyboard()
        topics.clearCheck()
        searchJob?.cancel()
        progress.visibility = View.VISIBLE
        status.visibility = View.GONE
        val address = Discovery.looksLikeAddress(q)
        listTitle.text = if (address) "Feeds on this site" else "Results for “$q”"
        shown = emptyList(); renderList()
        searchJob = activity.lifecycleScope.launch {
            try {
                val found = Discovery.find(q)
                shown = found
                if (found.isEmpty()) showStatus("No feeds found for “$q”. Try other words, or paste the site's address.")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showStatus(if (address) "Couldn't find a feed at that address (${Net.describe(e).replaceFirstChar { it.lowercase() }}). Try the site's home page, or search for it by name."
                    else "Search isn't working right now (${Net.describe(e).replaceFirstChar { it.lowercase() }}). You can still paste a site's address.")
            }
            progress.visibility = View.GONE
            renderList()
            // Bring the results (or the message) into view, below the search box
            val target = if (status.visibility == View.VISIBLE) status else listTitle
            scroll.post { scroll.smoothScrollTo(0, maxOf(0, target.top - activity.dp(12))) }
        }
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }

    private fun bindPick(rec: Pair<FeedSuggestion, String?>?) {
        if (rec == null) { pick.visibility = View.GONE; return }
        val (s, because) = rec
        pick.visibility = View.VISIBLE
        pick.findViewById<TextView>(R.id.pickReason).text = if (because != null) "Because you read $because" else "You might like"
        pick.findViewById<TextView>(R.id.pickTitle).text = s.title
        pick.findViewById<TextView>(R.id.pickAbout).text = s.description ?: s.siteUrl?.let { FeedParser.hostOf(it) } ?: ""
        val badge = pick.findViewById<TextView>(R.id.pickBadge)
        badge.text = initial(s.title)
        badge.backgroundTintList = ColorStateList.valueOf(activity.attrColor("colorSurface"))
        badge.setTextColor(activity.attrColor("colorOnTertiaryContainer"))
        val button = pick.findViewById<MaterialButton>(R.id.pickFollow)
        Motion.press(button)
        button.setOnClickListener {
            button.isEnabled = false
            follow(s) { ok -> button.isEnabled = true; if (ok) refreshFollowing() }
        }
    }

    private fun renderList() {
        list.removeAllViews()
        listTitle.visibility = if (shown.isEmpty() && listTitle.text.startsWith("Popular").not()) View.GONE else View.VISIBLE
        val inf = LayoutInflater.from(activity)
        shown.forEachIndexed { i, s ->
            if (i > 0) list.addView(inf.inflate(R.layout.item_divider, list, false))
            val row = inf.inflate(R.layout.item_suggestion, list, false)
            row.findViewById<TextView>(R.id.sugTitle).text = s.title
            row.findViewById<TextView>(R.id.sugAbout).text = s.description?.take(140) ?: s.siteUrl?.let { FeedParser.hostOf(it) } ?: FeedParser.hostOf(s.url)
            val badge = row.findViewById<TextView>(R.id.sugBadge)
            val (bg, fg) = badgeColours(activity, s.title)
            badge.text = initial(s.title)
            badge.backgroundTintList = ColorStateList.valueOf(bg)
            badge.setTextColor(fg)
            bindFollow(row, s)
            list.addView(row)
        }
    }

    private fun bindFollow(row: View, s: FeedSuggestion) {
        val button = row.findViewById<ImageButton>(R.id.sugFollow)
        val spinner = row.findViewById<View>(R.id.sugBusy)
        val followed = s.url in following
        val isBusy = s.url in busy
        spinner.visibility = if (isBusy) View.VISIBLE else View.GONE
        button.visibility = if (isBusy) View.INVISIBLE else View.VISIBLE
        button.setImageResource(if (followed) R.drawable.ic_check else R.drawable.ic_plus)
        button.backgroundTintList = ColorStateList.valueOf(activity.attrColor(if (followed) "colorPrimary" else "colorSecondaryContainer"))
        button.imageTintList = ColorStateList.valueOf(activity.attrColor(if (followed) "colorOnPrimary" else "colorOnSecondaryContainer"))
        button.contentDescription = if (followed) "Following ${s.title}. Open it" else "Follow ${s.title}"
        Motion.press(button)
        button.setOnClickListener {
            if (followed) {
                val id = db.feedIdByUrl(s.url)
                if (id != null) FeedActivity.open(activity, id)
            } else {
                busy += s.url; bindFollow(row, s)
                follow(s) { busy -= s.url; refreshFollowing() }
            }
        }
    }

    private fun follow(s: FeedSuggestion, done: (Boolean) -> Unit) {
        activity.lifecycleScope.launch {
            try {
                val id = Discovery.follow(activity, s)
                following = following + s.url
                val bar = Snackbar.make(list, "Following ${s.title}", Snackbar.LENGTH_LONG)
                bar.anchorView = activity.snackbarAnchor()
                bar.setAction("Open") { FeedActivity.open(activity, id) }
                bar.show()
                done(true)
            } catch (e: Exception) {
                val bar = Snackbar.make(list, "Couldn't follow ${s.title}: ${Net.describe(e).replaceFirstChar { it.lowercase() }}", Snackbar.LENGTH_LONG)
                bar.anchorView = activity.snackbarAnchor()
                bar.show()
                done(false)
            }
        }
    }
}
