package com.feedglance.app

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Your feeds, in folders, with how many unread stories each has. */
class FeedsPage(private val activity: MainActivity, root: View, private val host: StoryList.Host) {
    private sealed class Row {
        object Header : Row()
        class Broken(val feeds: List<Feed>) : Row()
        class Folder(val name: String, val count: Int) : Row()
        class Item(val feed: Feed) : Row()
        object Empty : Row()
    }

    private val list: RecyclerView = root.findViewById(R.id.feedList)
    private val db = Db.get(activity)
    private var feeds: List<Feed> = emptyList()
    private var counts = Db.Counts(0, 0, 0)
    private var rows: List<Row> = listOf(Row.Header)
    private var query = ""
    private var searching = false
    private val adapter = Adapter()

    init {
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        list.addItemDecoration(object : RecyclerView.ItemDecoration() {
            private val paint = android.graphics.Paint().apply { color = activity.attrColor("colorOutlineVariant") }
            override fun onDraw(c: android.graphics.Canvas, parent: RecyclerView, state: RecyclerView.State) {
                for (i in 0 until parent.childCount) {
                    val child = parent.getChildAt(i)
                    val pos = parent.getChildAdapterPosition(child)
                    if (pos <= 0 || pos >= rows.size) continue
                    if (rows[pos] is Row.Item && rows[pos - 1] is Row.Item) {
                        val y = child.top.toFloat()
                        c.drawRect(child.left + activity.dp(60).toFloat(), y, child.right.toFloat(), y + 1.5f, paint)
                    }
                }
            }
        })
    }

    fun reload() {
        activity.lifecycleScope.launch {
            val (f, c) = withContext(Dispatchers.IO) { db.feeds() to db.counts() }
            feeds = f; counts = c
            build()
        }
    }

    fun scrollToTop() = list.smoothScrollToPosition(0)

    private fun build() {
        val out = mutableListOf<Row>(Row.Header)
        // Feeds that haven't worked for three days
        val broken = feeds.filter { it.errorSince > 0 && it.errorSince < System.currentTimeMillis() - 3 * Db.DAY }
        if (broken.isNotEmpty() && query.isBlank()) out += Row.Broken(broken)
        val shown = if (query.isBlank()) feeds else feeds.filter { it.title.contains(query, true) || it.url.contains(query, true) }
        if (feeds.isEmpty()) out += Row.Empty
        // Folders first (A to Z), then feeds that aren't in a folder
        val groups = shown.groupBy { it.folder }.toSortedMap(compareBy<String> { it.isEmpty() }.thenBy { it.lowercase() })
        for ((folder, list) in groups) {
            out += Row.Folder(folder.ifEmpty { if (groups.size == 1) "All feeds" else "Not in a folder" }, list.size)
            list.forEach { out += Row.Item(it) }
        }
        val old = rows.size
        rows = out
        if (searching) {
            // Leave the header (and the search field you're typing in) alone
            val common = minOf(old, out.size)
            if (common > 1) adapter.notifyItemRangeChanged(1, common - 1)
            if (out.size > old) adapter.notifyItemRangeInserted(old, out.size - old)
            else if (old > out.size) adapter.notifyItemRangeRemoved(out.size, old - out.size)
        } else adapter.notifyDataSetChanged()
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount(): Int = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Header -> 0; is Row.Folder -> 1; is Row.Item -> 2; is Row.Empty -> 3; is Row.Broken -> 4
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val layout = when (viewType) { 0 -> R.layout.item_feeds_header; 1 -> R.layout.item_folder; 2 -> R.layout.item_feed
                4 -> R.layout.item_broken; else -> R.layout.item_empty }
            val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
            if (viewType == 0) setUpHeader(v)
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView
            when (val row = rows[position]) {
                is Row.Header -> bindHeader(v)
                is Row.Folder -> {
                    v.findViewById<TextView>(R.id.folderName).text = row.name
                    v.findViewById<TextView>(R.id.folderCount).text = if (row.count == 1) "1 feed" else "${row.count} feeds"
                }
                is Row.Item -> bindFeed(v, row.feed)
                is Row.Broken -> {
                    val n = row.feeds.size
                    v.findViewById<TextView>(R.id.brokenTitle).text = if (n == 1) "${row.feeds[0].title} hasn't worked for a few days"
                        else "$n feeds haven't worked for a few days"
                    v.findViewById<TextView>(R.id.brokenText).text = (if (n == 1) "" else row.feeds.joinToString(", ") { it.title } + ". ") +
                        "Sites sometimes move their feed. Feed Glance can look for the new address."
                    v.findViewById<View>(R.id.brokenFix).setOnClickListener { FeedFixer.fix(activity, row.feeds) { reload() } }
                }
                is Row.Empty -> {
                    v.findViewById<TextView>(R.id.emptyTitle).text = "No feeds yet"
                    v.findViewById<TextView>(R.id.emptyText).text = "Find sites to follow in Discover, or bring your list from another reader (Settings, then Import feeds)."
                    v.findViewById<com.google.android.material.button.MaterialButton>(R.id.emptyButton).apply {
                        visibility = View.VISIBLE; text = "Find feeds"; setOnClickListener { host.openDiscover() }
                    }
                }
            }
        }
    }

    private fun setUpHeader(v: View) {
        val filter = v.findViewById<EditText>(R.id.feedsFilter)
        v.findViewById<View>(R.id.feedsSearch).setOnClickListener {
            searching = !searching
            filter.visibility = if (searching) View.VISIBLE else View.GONE
            if (searching) filter.requestFocus() else { filter.setText(""); query = ""; build() }
        }
        v.findViewById<View>(R.id.feedsSettings).setOnClickListener { host.openSettings() }
        filter.doAfterTextChanged { query = it?.toString().orEmpty(); build() }
        v.findViewById<View>(R.id.tileUnread).setOnClickListener { activity.show(MainActivity.Tab.TODAY) }
        v.findViewById<View>(R.id.tileSaved).setOnClickListener { activity.show(MainActivity.Tab.SAVED) }
        v.findViewById<View>(R.id.tileFeeds).setOnClickListener { activity.show(MainActivity.Tab.DISCOVER) }
        listOf(R.id.tileUnread, R.id.tileFeeds, R.id.tileSaved).forEach { Motion.press(v.findViewById(it)) }
    }

    private fun bindHeader(v: View) {
        v.findViewById<TextView>(R.id.tileUnreadValue).text = counts.unread.toString()
        v.findViewById<TextView>(R.id.tileFeedsValue).text = counts.feeds.toString()
        v.findViewById<TextView>(R.id.tileSavedValue).text = counts.saved.toString()
    }

    private fun bindFeed(v: View, f: Feed) {
        v.findViewById<SiteIconView>(R.id.feedBadge).set(f.title, f.iconUrl, dim = f.unread == 0)
        v.findViewById<TextView>(R.id.feedTitle).text = f.title
        val sub = v.findViewById<TextView>(R.id.feedSub)
        sub.text = when {
            f.lastError != null -> f.lastError
            f.lastFetch == 0L -> "Not checked yet"
            f.unread == 0 -> "All read"
            f.newest > 0 -> "New post " + agoPhrase(f.newest).lowercase()
            else -> "${f.unread} unread"
        }
        sub.setTextColor(activity.attrColor(if (f.lastError != null) "colorError" else "colorOnSurfaceVariant"))
        val count = v.findViewById<TextView>(R.id.feedCount)
        count.visibility = if (f.unread > 0) View.VISIBLE else View.GONE
        count.text = if (f.unread > 999) "999+" else f.unread.toString()
        v.contentDescription = "${f.title}, ${f.unread} unread"
        v.setOnClickListener { FeedActivity.open(activity, f.id) }
        v.setOnLongClickListener { FeedMenu.show(activity, f) { reload() }; true }
    }
}
