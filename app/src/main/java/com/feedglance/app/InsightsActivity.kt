package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How often a feed posts and how much of it you read, with the same for all your feeds. */
class InsightsActivity : PageActivity() {
    companion object {
        fun open(context: Context, feedId: Long) = context.startActivity(Intent(context, InsightsActivity::class.java).putExtra("feed", feedId))
    }

    override val pageTitle get() = feedTitle ?: "Insights"
    private var feedTitle: String? = null
    private var all: List<Db.Insight> = emptyList()
    private var loaded = false

    override fun build(ui: SettingsUi) {
        val id = intent.getLongExtra("feed", -1)
        if (!loaded) {
            lifecycleScope.launch {
                all = withContext(Dispatchers.IO) { db.insights() }
                feedTitle = all.firstOrNull { it.feedId == id }?.title
                loaded = true
                rebuild()
            }
            ui.note("Counting…")
            return
        }
        val me = all.firstOrNull { it.feedId == id } ?: run { ui.note("This feed is gone."); return }
        val since = prefs.historySince
        if (since > System.currentTimeMillis() - 21 * Db.DAY) {
            ui.note("Feed Glance started noting what you open on " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(since)) +
                ", so these numbers fill in over the next few weeks.")
        }

        ui.section("Last 8 weeks")
        val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(10)) }
        fun tile(value: String, label: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.rounded_16)
            backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorSurfaceContainer"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(TextView(context).apply { text = value; textSize = 22f; setTextColor(attrColor("colorOnSurface")) })
            addView(TextView(context).apply { text = label; textSize = 12f; setTextColor(attrColor("colorOnSurfaceVariant")) })
        }
        val perWeek = me.perWeek
        listOf(
            (if (perWeek >= 1 || perWeek == 0.0) Math.round(perWeek).toString() else "<1") to "stories a week",
            (if (me.posted == 0) "–" else "${Math.round(me.share * 100)}%") to "that you open",
            (if (me.lastOpened == 0L) "never" else agoPhrase(me.lastOpened).lowercase().removeSuffix(" ago")) to "since you last read"
        ).forEachIndexed { i, (v, l) ->
            tiles.addView(tile(v, l), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(8) })
        }
        content.addView(tiles)
        val chartCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.rounded_20)
            backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorSurfaceContainerLow"))
            setPadding(dp(12), dp(14), dp(12), dp(10))
        }
        chartCard.addView(WeekChart(this, me.weeks), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(110)))
        val legend = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        fun key(colour: Int, label: String) {
            legend.addView(View(this).apply { background = getDrawable(R.drawable.rounded_12); backgroundTintList = android.content.res.ColorStateList.valueOf(colour) },
                LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(6) })
            legend.addView(TextView(this).apply { text = label; textSize = 12f; setTextColor(attrColor("colorOnSurfaceVariant")); setPadding(0, 0, dp(16), 0) })
        }
        key(attrColor("colorSecondaryContainer"), "Posted")
        key(attrColor("colorPrimary"), "You opened")
        chartCard.addView(legend)
        content.addView(chartCard)
        chartCard.contentDescription = "Week by week: " + me.weeks.joinToString("; ") { "${it.first} posted, ${it.second} opened" }

        ui.section("Across your feeds")
        ui.note("Share of each feed's stories you've opened in the last 8 weeks.")
        for (i in all.filter { it.posted > 0 }.sortedByDescending { it.share }) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                if (i.feedId == id) { background = getDrawable(R.drawable.rounded_12); backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorSecondaryContainer")) }
                setOnClickListener { if (i.feedId != id) open(this@InsightsActivity, i.feedId) }
            }
            row.addView(SiteIconView(this).apply { set(i.title, i.iconUrl) }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(12) })
            row.addView(TextView(this).apply { text = i.title; textSize = 15f; setTextColor(attrColor("colorOnSurface")) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "opened ${Math.round(i.share * 100)}%"; textSize = 14f
                setTextColor(if (i.share < 0.1) getColor(R.color.on_amber) else attrColor("colorPrimary"))
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            })
            content.addView(row)
        }
    }

    /** Eight weeks of bars: stories posted, with the ones you opened over them. */
    private class WeekChart(context: Context, val weeks: List<Pair<Int, Int>>) : View(context) {
        private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.attrColor("colorSecondaryContainer") }
        private val front = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.attrColor("colorPrimary") }
        private val line = Paint().apply { color = context.attrColor("colorOutlineVariant"); strokeWidth = context.dp(1).toFloat() }
        private val r = RectF()

        override fun onDraw(canvas: Canvas) {
            val max = maxOf(1, weeks.maxOf { it.first })
            val slot = width / weeks.size.toFloat()
            val barW = slot * 0.6f
            val base = height - context.dp(2).toFloat()
            val radius = context.dp(6).toFloat()
            weeks.forEachIndexed { i, (posted, opened) ->
                val x = i * slot + (slot - barW) / 2
                val h = base * posted / max
                r.set(x, base - h, x + barW, base); canvas.drawRoundRect(r, radius, radius, back)
                if (opened > 0) {
                    val oh = maxOf(base * opened / max, context.dp(4).toFloat())
                    r.set(x, base - oh, x + barW, base); canvas.drawRoundRect(r, radius, radius, front)
                }
            }
            canvas.drawLine(0f, base, width.toFloat(), base, line)
        }
    }
}
