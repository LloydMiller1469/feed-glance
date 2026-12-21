package com.feedglance.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The daily digest, which feeds alert you straight away, and quiet hours. */
class NotifySettingsActivity : PageActivity() {
    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, NotifySettingsActivity::class.java))
        fun time(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)
    }

    override val pageTitle = "Notifications"
    private var afterPermission: (() -> Unit)? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) afterPermission?.invoke()
        afterPermission = null
        rebuild()
    }

    /** Runs [then] once notifications are allowed, asking if needed. */
    private fun withPermission(then: () -> Unit) {
        if (Notify.allowed(this)) { then(); return }
        if (Build.VERSION.SDK_INT >= 33) { afterPermission = then; permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private var firstResume = true

    override fun onResume() {
        super.onResume()
        // Coming back from the phone's settings
        if (!firstResume) rebuild()
        firstResume = false
    }

    override fun build(ui: SettingsUi) {
        Notify.channels(this)
        if ((prefs.digestOn || prefs.alertWords.isNotEmpty() || db.feeds().any { it.alert }) && !Notify.allowed(this)) {
            ui.row(R.drawable.ic_bell, "Notifications are off for Feed Glance", "Tap to turn them on", danger = true) { withPermission { } }
        }

        ui.section("Your morning glance")
        ui.switch("Daily digest", "The best of your feeds, once a day", prefs.digestOn) { on ->
            if (on) withPermission { prefs.digestOn = true; Notify.scheduleDigest(this); rebuild() }
            else { prefs.digestOn = false; Notify.scheduleDigest(this); rebuild() }
        }
        if (prefs.digestOn) {
            ui.row(R.drawable.ic_clock, "Time", describeDays() + " at " + time(prefs.digestTime)) {
                val picker = MaterialTimePicker.Builder()
                    .setTimeFormat(if (android.text.format.DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
                    .setHour(prefs.digestTime / 60).setMinute(prefs.digestTime % 60).setTitleText("Digest time").build()
                picker.addOnPositiveButtonClickListener {
                    prefs.digestTime = picker.hour * 60 + picker.minute
                    Notify.scheduleDigest(this); rebuild()
                }
                picker.show(supportFragmentManager, "time")
            }
            content.addView(dayPicker())
            ui.row(R.drawable.ic_bell, "Send one now", "To see what it looks like", chevron = false) {
                withPermission {
                    lifecycleScope.launch {
                        val sent = withContext(Dispatchers.IO) { prefs.lastDigest = 0; Notify.postDigest(this@NotifySettingsActivity) }
                        if (!sent) android.widget.Toast.makeText(this@NotifySettingsActivity, "Nothing new to tell you about", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        ui.section("Alert me straight away")
        val feeds = db.feeds()
        if (feeds.isEmpty()) ui.note("Follow some feeds first.")
        else {
            ui.note("For feeds you never want to miss. The rest wait for the digest.")
            for (f in feeds.sortedWith(compareBy({ !it.alert }, { it.title.lowercase() }))) {
                feedRow(f)
            }
        }

        ui.section("Alert me about words")
        ui.note("Hear straight away when any of your feeds mentions one of these.")
        alertWords()

        ui.section("Quiet hours")
        ui.switch("Quiet hours", "${time(prefs.quietStart)} to ${time(prefs.quietEnd)} · Alerts wait until morning", prefs.quietOn) {
            prefs.quietOn = it; rebuild()
        }
        if (prefs.quietOn) {
            ui.row(R.drawable.ic_clock, "Starts", time(prefs.quietStart)) { pickTime("Quiet hours start", prefs.quietStart) { prefs.quietStart = it } }
            ui.row(R.drawable.ic_clock, "Ends", time(prefs.quietEnd)) { pickTime("Quiet hours end", prefs.quietEnd) { prefs.quietEnd = it } }
        }
    }

    private fun pickTime(title: String, start: Int, done: (Int) -> Unit) {
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (android.text.format.DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setHour(start / 60).setMinute(start % 60).setTitleText(title).build()
        picker.addOnPositiveButtonClickListener { done(picker.hour * 60 + picker.minute); rebuild() }
        picker.show(supportFragmentManager, "time")
    }

    private fun describeDays(): String = when (prefs.digestDays) {
        "1111111" -> "Every day"; "1111100" -> "Every weekday"; "0000011" -> "Weekends"
        else -> listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").filterIndexed { i, _ -> prefs.digestDays.getOrNull(i) == '1' }.joinToString(", ")
    }

    /** M T W T F S S, as round toggles. */
    private fun dayPicker(): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(12)) }
        val names = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        names.forEachIndexed { i, name ->
            val on = prefs.digestDays.getOrNull(i) == '1'
            val b = MaterialButton(this, null, if (on) com.google.android.material.R.attr.materialButtonStyle
                else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = name.take(1)
                contentDescription = name + if (on) ", on" else ", off"
                insetTop = 0; insetBottom = 0; minWidth = 0; minimumWidth = 0
                setPadding(0, 0, 0, 0)
                cornerRadius = dp(22)
                setOnClickListener {
                    val days = prefs.digestDays.padEnd(7, '1').toCharArray()
                    days[i] = if (days[i] == '1') '0' else '1'
                    if (days.any { it == '1' }) { prefs.digestDays = String(days); Notify.scheduleDigest(this@NotifySettingsActivity); rebuild() }
                }
            }
            row.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
        }
        return row
    }

    /** A box to add a word, and the words as chips you can remove. */
    private fun alertWords() {
        val field = com.google.android.material.textfield.TextInputEditText(this).apply {
            hint = "Add a word or phrase"; isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val box = com.google.android.material.textfield.TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            setBoxCornerRadii(dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat())
            addView(field)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val add = MaterialButton(this).apply {
            text = "Add"; insetTop = 0; insetBottom = 0
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(56)).apply { marginStart = dp(8) }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        row.addView(box); row.addView(add)
        content.addView(row)
        val addWord = {
            val w = field.text?.toString()?.trim().orEmpty()
            if (w.isNotEmpty()) withPermission {
                if (prefs.alertWords.none { it.equals(w, true) }) prefs.alertWords = prefs.alertWords + w
                rebuild()
            }
        }
        add.setOnClickListener { addWord() }
        field.setOnEditorActionListener { _, id, _ -> if (id == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { addWord(); true } else false }
        val words = prefs.alertWords
        if (words.isNotEmpty()) {
            val chips = com.google.android.material.chip.ChipGroup(this).apply { setPadding(0, dp(4), 0, dp(8)) }
            for (w in words) chips.addView(com.google.android.material.chip.Chip(this).apply {
                text = w; isCloseIconVisible = true; closeIconContentDescription = "Stop alerts for $w"
                setOnCloseIconClickListener { prefs.alertWords = prefs.alertWords.filter { it != w }; rebuild() }
            })
            content.addView(chips)
        }
    }

    private fun feedRow(f: Feed) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56); setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        r.addView(SiteIconView(this).apply { set(f.title, f.iconUrl) }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(android.widget.TextView(this).apply {
            text = f.title; textSize = 16f; setTextColor(attrColor("colorOnSurface"))
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        texts.addView(android.widget.TextView(this).apply {
            text = if (f.alert) "Every new story" else "Only in the digest"; textSize = 13f
            setTextColor(attrColor(if (f.alert) "colorPrimary" else "colorOnSurfaceVariant"))
        })
        r.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sw = com.google.android.material.materialswitch.MaterialSwitch(this).apply {
            isChecked = f.alert
            contentDescription = "Alert me about ${f.title}"
            setOnCheckedChangeListener { _, on ->
                val apply = { lifecycleScope.launch { withContext(Dispatchers.IO) { db.setAlert(f.id, on) }; rebuild() }; Unit }
                if (on) withPermission(apply) else apply()
            }
        }
        r.addView(sw)
        content.addView(r)
    }
}
