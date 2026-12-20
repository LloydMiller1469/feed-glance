package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Downloading stories ahead, for reading without a connection. */
class OfflineActivity : PageActivity() {
    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, OfflineActivity::class.java))
    }

    override val pageTitle = "Offline reading"
    private var storage: TextView? = null
    private var storageSub: TextView? = null
    private var nowButton: MaterialButton? = null

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Offline.running.collect { running ->
                    nowButton?.isEnabled = !running
                    nowButton?.text = if (running) "Downloading…" else "Download now"
                    if (!running) showStats()
                }
            }
        }
    }

    override fun build(ui: SettingsUi) {
        // How much is on the phone
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.rounded_24)
            backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorPrimaryContainer"))
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        card.addView(TextView(this).apply { text = "On this phone"; textSize = 14f; setTextColor(attrColor("colorOnPrimaryContainer")) })
        storage = TextView(this).apply {
            text = "…"; textSize = 26f; setTextColor(attrColor("colorOnPrimaryContainer"))
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        card.addView(storage)
        storageSub = TextView(this).apply { textSize = 13f; setTextColor(attrColor("colorOnPrimaryContainer")); alpha = 0.85f }
        card.addView(storageSub)
        content.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        showStats()

        ui.section("Download ahead")
        ui.switch("Download new stories", "Full articles, when you're on Wi‑Fi and charging", prefs.downloadAhead) {
            prefs.downloadAhead = it; Offline.schedule(this)
        }
        ui.switch("Include pictures", "Uses more space; videos stay online", prefs.downloadPictures) { prefs.downloadPictures = it }
        val days = listOf(3, 7, 30)
        ui.choice("Keep downloads for", listOf("3 days", "1 week", "1 month"), days.indexOf(prefs.downloadDays).let { if (it < 0) 1 else it }) {
            prefs.downloadDays = days[it]
        }

        ui.section("Right now")
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        nowButton = MaterialButton(this).apply {
            text = "Download now"; setIconResource(R.drawable.ic_download)
            setOnClickListener { Offline.now(this@OfflineActivity) }
        }
        val clear = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Clear downloads"; setIconResource(R.drawable.ic_trash)
            setOnClickListener {
                MaterialAlertDialogBuilder(this@OfflineActivity)
                    .setTitle("Clear downloads?")
                    .setMessage("Downloaded articles and pictures are removed. Saved stories keep their text.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        lifecycleScope.launch { withContext(Dispatchers.IO) { Offline.clear(this@OfflineActivity) }; showStats() }
                    }.show()
            }
        }
        buttons.addView(nowButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
        buttons.addView(clear, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(8) })
        content.addView(buttons)
        listOf(nowButton!!, clear).forEach { Motion.press(it) }
        ui.note("Saved stories are always kept for offline reading.")
    }

    private fun showStats() {
        lifecycleScope.launch {
            val (count, text, pictures) = withContext(Dispatchers.IO) { Offline.stats(this@OfflineActivity) }
            storage?.text = (if (count == 1) "1 story" else "$count stories") + " · " + Formatter.formatShortFileSize(this@OfflineActivity, text + pictures)
            val last = prefs.lastDownload
            storageSub?.text = "Pictures up to 150 MB" + if (last > 0) " · last downloaded " +
                (if (System.currentTimeMillis() - last < Db.DAY) "at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(last)) else agoPhrase(last).lowercase()) else ""
        }
    }
}
