package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Words and phrases that keep stories out of your lists. */
class MuteActivity : PageActivity() {
    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, MuteActivity::class.java))
    }

    override val pageTitle = "Mute words"

    override fun build(ui: SettingsUi) {
        ui.note("Stories that mention these words, in the title or the text, are hidden from Today and your feeds. Saved stories are never hidden.")

        // Add a word
        val field = TextInputEditText(this).apply {
            hint = "Add a word or phrase"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val box = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            setBoxCornerRadii(dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat())
            addView(field)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val add = MaterialButton(this).apply {
            text = "Add"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(56)).apply { marginStart = dp(8) }
            insetTop = 0; insetBottom = 0
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
        row.addView(box); row.addView(add)
        content.addView(row)
        fun addWord() {
            val w = field.text?.toString()?.trim().orEmpty()
            if (w.isEmpty()) return
            if (prefs.muteWords.none { it.equals(w, true) }) prefs.muteWords = prefs.muteWords + w
            field.setText("")
            rebuild()
        }
        add.setOnClickListener { addWord() }
        field.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { addWord(); true } else false }
        Motion.press(add)

        // The words, as chips you can remove
        val words = prefs.muteWords
        if (words.isEmpty()) ui.note("No muted words yet.")
        else {
            val chips = ChipGroup(this).apply { setPadding(0, dp(4), 0, dp(8)) }
            for (w in words) chips.addView(Chip(this).apply {
                text = w
                isCloseIconVisible = true
                closeIconContentDescription = "Stop muting $w"
                setOnCloseIconClickListener { prefs.muteWords = prefs.muteWords.filter { it != w }; rebuild() }
            })
            content.addView(chips)
        }

        // What muting did this week
        val summary = ui.row(R.drawable.ic_mute, "Hidden this week", "Counting…", chevron = false) { showHidden() }
        lifecycleScope.launch {
            val (count, top) = withContext(Dispatchers.IO) { hiddenThisWeek() }
            summary.text = when {
                words.isEmpty() -> "Nothing yet"
                count == 0 -> "No stories mentioned these words"
                else -> (if (count == 1) "1 story" else "$count stories") +
                    (if (top.isNotEmpty()) " · Mostly " + top.joinToString(" and ") { "“$it”" } else "") + " · Tap to see them"
            }
        }

        ui.section("Muted stories")
        ui.choice(null, listOf("Hide them", "Show them dimmed"), if (prefs.muteDim) 1 else 0) { prefs.muteDim = it == 1 }
        ui.switch("Match whole words only", "“art” won't hide stories about “start”", prefs.muteWholeWords) { prefs.muteWholeWords = it; rebuild() }
    }

    /** How many stories from the last week mention a mute word, and the words that caught most. */
    private fun hiddenThisWeek(): Pair<Int, List<String>> {
        val matcher = prefs.muteMatcher()
        val weekAgo = System.currentTimeMillis() - 7 * Db.DAY
        val hits = db.stories(Filter.ALL, limit = 2000).filter { it.published > weekAgo && !it.saved }.mapNotNull { matcher(muteText(it)) }
        val top = hits.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(2).map { it.key }
        return hits.size to top
    }

    private fun showHidden() {
        lifecycleScope.launch {
            val matcher = prefs.muteMatcher()
            val weekAgo = System.currentTimeMillis() - 7 * Db.DAY
            val hidden = withContext(Dispatchers.IO) {
                db.stories(Filter.ALL, limit = 2000).filter { it.published > weekAgo && !it.saved }
                    .mapNotNull { s -> matcher(muteText(s))?.let { s to it } }
            }
            if (hidden.isEmpty()) return@launch
            val labels = hidden.map { (s, w) -> "${s.title}\n${s.feedTitle} · muted for “$w”" }.toTypedArray()
            MaterialAlertDialogBuilder(this@MuteActivity)
                .setTitle("Hidden this week")
                .setItems(labels) { _, i ->
                    val ids = hidden.map { it.first.id }.toLongArray()
                    ArticleActivity.open(this@MuteActivity, ids[i], ids)
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }
}
