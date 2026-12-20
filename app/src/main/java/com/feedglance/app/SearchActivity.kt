package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Search the stories you already have, and your feeds. Matches are highlighted. */
class SearchActivity : AppCompatActivity() {
    companion object {
        fun open(context: Context, query: String? = null) =
            context.startActivity(Intent(context, SearchActivity::class.java).putExtra("q", query))
    }

    private val db by lazy { Db.get(this) }
    private lateinit var field: EditText
    private lateinit var results: LinearLayout
    private var filter = Filter.ALL
    private var job: Job? = null
    private var ids: LongArray = LongArray(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(attrColor("colorSurface"))
        }
        // The search bar: back, field, clear
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.pill)
            backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorSurfaceContainerHigh"))
            setPadding(dp(4), 0, dp(4), 0)
        }
        fun iconButton(icon: Int, label: String, click: () -> Unit) = ImageButton(this).apply {
            setImageResource(icon); contentDescription = label
            imageTintList = android.content.res.ColorStateList.valueOf(attrColor("colorOnSurfaceVariant"))
            val tv = TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener { click() }
        }
        bar.addView(iconButton(R.drawable.ic_back, "Back") { finish() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        field = EditText(this).apply {
            hint = "Search your stories"
            background = null
            isSingleLine = true
            textSize = 17f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(attrColor("colorOnSurface"))
            setHintTextColor(attrColor("colorOnSurfaceVariant"))
        }
        bar.addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val clear = iconButton(R.drawable.ic_close, "Clear") { field.setText("") }
        bar.addView(clear, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { setMargins(dp(16), dp(8), dp(16), 0) })

        val chips = ChipGroup(this).apply {
            isSingleSelection = true; isSelectionRequired = true
            setPadding(dp(16), dp(10), dp(16), 0)
        }
        for ((label, f) in listOf("Everything" to Filter.ALL, "Unread" to Filter.UNREAD, "Saved" to Filter.SAVED)) {
            chips.addView(Chip(this).apply {
                text = label; isCheckable = true; isChecked = f == filter; id = View.generateViewId(); tag = f
                setEnsureMinTouchTargetSize(false)
            })
        }
        chips.setOnCheckedStateChangeListener { g, checked ->
            filter = (g.findViewById<Chip>(checked.firstOrNull() ?: return@setOnCheckedStateChangeListener).tag as Filter)
            search(0)
        }
        root.addView(chips)

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(40)) }
        root.addView(NestedScrollView(this).apply { addView(results) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        clear.visibility = View.INVISIBLE
        field.doAfterTextChanged { clear.visibility = if (it.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE; search(250) }
        field.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { search(0); hideKeyboard(); true } else false
        }
        intent.getStringExtra("q")?.let { field.setText(it); field.setSelection(it.length) }
        field.requestFocus()
        if (intent.getStringExtra("q") == null) field.post {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
        showHint()
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
    }

    override fun onResume() {
        super.onResume()
        // Reading a result changes whether it's unread; show that when coming back
        if (field.text.length >= 2) search(0)
    }

    private fun showHint() {
        results.removeAllViews()
        results.addView(label("Search the titles and text of every story Feed Glance has, and the names of your feeds.", 14f, "colorOnSurfaceVariant").apply {
            setPadding(dp(4), dp(20), dp(4), 0)
        })
    }

    private fun search(wait: Long) {
        job?.cancel()
        val q = field.text.toString().trim()
        if (q.length < 2) { showHint(); return }
        job = lifecycleScope.launch {
            if (wait > 0) delay(wait)
            val (feeds, stories) = withContext(Dispatchers.IO) { db.searchFeeds(q) to db.search(q, filter) }
            show(q, feeds, stories)
        }
    }

    private fun label(text: CharSequence, size: Float, colour: String, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(attrColor(colour))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun highlight(text: String, q: String): CharSequence {
        val sp = SpannableString(text)
        var i = text.indexOf(q, ignoreCase = true)
        while (i >= 0) {
            sp.setSpan(BackgroundColorSpan(attrColor("colorPrimaryContainer")), i, i + q.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(attrColor("colorOnPrimaryContainer")), i, i + q.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(StyleSpan(Typeface.BOLD), i, i + q.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = text.indexOf(q, i + q.length, ignoreCase = true)
        }
        return sp
    }

    private fun section(text: String) = label(text, 14f, "colorPrimary", bold = true).apply { setPadding(dp(4), dp(18), dp(4), dp(6)) }

    private fun show(q: String, feeds: List<Feed>, stories: List<Story>) {
        results.removeAllViews()
        ids = stories.map { it.id }.toLongArray()
        val parts = listOfNotNull(
            if (stories.size == 1) "1 story" else "${if (stories.size >= 80) "80+" else stories.size.toString()} stories",
            when (feeds.size) { 0 -> null; 1 -> "1 feed"; else -> "${feeds.size} feeds" })
        results.addView(label(parts.joinToString(" and "), 14f, "colorOnSurfaceVariant").apply { setPadding(dp(4), dp(14), dp(4), 0) })

        if (feeds.isNotEmpty()) {
            results.addView(section("Feeds"))
            for (f in feeds) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(8), dp(4), dp(8)); minimumHeight = dp(56)
                    val tv = TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                    setBackgroundResource(tv.resourceId)
                    setOnClickListener { FeedActivity.open(this@SearchActivity, f.id) }
                }
                row.addView(SiteIconView(this).apply { set(f.title, f.iconUrl) }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(16) })
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                col.addView(label(highlight(f.title, q), 16f, "colorOnSurface"))
                col.addView(label(if (f.unread > 0) "${f.unread} unread" else "All read", 13f, "colorOnSurfaceVariant"))
                row.addView(col)
                results.addView(row)
            }
        }
        if (stories.isNotEmpty()) {
            results.addView(section("Stories"))
            stories.forEachIndexed { i, s ->
                if (i > 0) results.addView(View(this).apply { setBackgroundColor(attrColor("colorOutlineVariant")) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                    val tv = TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                    setBackgroundResource(tv.resourceId)
                    contentDescription = (if (s.read) "" else "Unread. ") + "${s.title}. ${s.feedTitle}"
                }
                val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(SiteIconView(this).apply { set(s.feedTitle, s.feedIcon) }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) })
                top.addView(label("${s.feedTitle} · ${shortAge(s.published)}", 13f, "colorOnSurfaceVariant"))
                row.addView(top)
                row.addView(label(highlight(s.title, q), 16f, if (s.read) "colorOnSurfaceVariant" else "colorOnSurface", bold = !s.read).apply {
                    setPadding(0, dp(4), 0, 0); maxLines = 3
                })
                s.snippet?.let { snip ->
                    row.addView(label(highlight(snip, q), 14f, "colorOnSurfaceVariant").apply {
                        setPadding(dp(12), dp(8), dp(12), dp(8)); maxLines = 3
                        background = getDrawable(R.drawable.rounded_12)
                        backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorSurfaceContainer"))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
                }
                row.setOnClickListener { hideKeyboard(); ArticleActivity.open(this, s.id, ids, row) }
                results.addView(row)
            }
        }
        if (feeds.isEmpty() && stories.isEmpty()) {
            results.addView(label("Nothing matches “$q”" + if (filter != Filter.ALL) " here. Try Everything." else ".", 16f, "colorOnSurface").apply {
                setPadding(dp(4), dp(20), dp(4), 0)
            })
        }
    }
}
