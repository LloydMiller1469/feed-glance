package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where stories open: the Feed Glance reader, a browser tab, or the browser app; and feeds that always open in the browser. */
class OpeningActivity : PageActivity() {
    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, OpeningActivity::class.java))
    }

    override val pageTitle = "Opening stories"

    override fun build(ui: SettingsUi) {
        ui.note("Some sites read better on their own pages. Choose where stories open.")
        ui.section("Open stories in")
        val browser = Opener.browserName(this) ?: "your browser"
        val options = listOf(
            Triple("reader", "The Feed Glance reader", "Clean text, your page colour and font"),
            Triple("tab", "A browser tab", "The site as it looks, without leaving the app"),
            Triple("browser", "Your browser app", "$browser, or whichever you choose"))
        val group = RadioGroup(this)
        for ((key, title, sub) in options) {
            group.addView(RadioButton(this).apply {
                id = android.view.View.generateViewId()
                tag = key
                text = android.text.SpannableStringBuilder(title).also { sb ->
                    sb.setSpan(android.text.style.TextAppearanceSpan(context, com.google.android.material.R.style.TextAppearance_Material3_TitleMedium), 0, sb.length, 0)
                    sb.append("\n")
                    val start = sb.length
                    sb.append(sub)
                    sb.setSpan(android.text.style.TextAppearanceSpan(context, com.google.android.material.R.style.TextAppearance_Material3_BodySmall), start, sb.length, 0)
                }
                isChecked = prefs.openIn == key
                setPadding(dp(12), dp(10), 0, dp(10))
            })
        }
        group.setOnCheckedChangeListener { g, checked -> prefs.openIn = g.findViewById<RadioButton>(checked).tag as String }
        content.addView(group)

        ui.section("Feeds that open in the browser")
        ui.note("These open in a browser tab even when the rest use the reader.")
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(holder)
        lifecycleScope.launch {
            val feeds = withContext(Dispatchers.IO) { db.feeds() }
            for (f in feeds) {
                val row = LinearLayout(this@OpeningActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(8)) }
                row.addView(SiteIconView(this@OpeningActivity).apply { set(f.title, f.iconUrl) }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
                val texts = LinearLayout(this@OpeningActivity).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(TextView(this@OpeningActivity).apply { text = f.title; textSize = 16f; setTextColor(attrColor("colorOnSurface")) })
                val status = TextView(this@OpeningActivity).apply { textSize = 13f; setTextColor(attrColor("colorOnSurfaceVariant")) }
                texts.addView(status)
                row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                fun say(on: Boolean) { status.text = if (on) "Opens in a browser tab" else "Opens as you chose above" }
                say(f.openExternal)
                row.addView(com.google.android.material.materialswitch.MaterialSwitch(this@OpeningActivity).apply {
                    isChecked = f.openExternal
                    contentDescription = "Open ${f.title} in the browser"
                    setOnCheckedChangeListener { _, on -> say(on); lifecycleScope.launch(Dispatchers.IO) { db.setOpenExternal(f.id, on) } }
                })
                holder.addView(row)
            }
        }
        ui.note("You can also choose this from a feed's menu: press and hold it in Your feeds.")

        ui.section("In the reader")
        ui.switch("Press and hold a link", "Choose: the reader, a browser tab or your browser", prefs.linkChooser) { prefs.linkChooser = it }
    }
}
