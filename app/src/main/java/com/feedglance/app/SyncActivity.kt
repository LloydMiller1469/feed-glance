package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sign in to a feed service to keep feeds and read and saved stories in step with other apps. */
class SyncActivity : PageActivity() {
    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, SyncActivity::class.java))
    }

    override val pageTitle = "Sync"
    private var open: String? = "freshrss"

    override fun build(ui: SettingsUi) {
        val account = Sync.account(this)
        if (account != null) { signedIn(ui, account); return }
        ui.note("Keep your feeds, and your read and saved stories, in step with other apps and devices. Without sync, everything stays on this phone.")
        service(ui, "freshrss", "FreshRSS", "Your own server", "Server address", "https://rss.example.com", "Username", "API password",
            "In FreshRSS, set an API password under Profile, and turn on API access under Authentication.")
        service(ui, "miniflux", "Miniflux", "Your own server, or miniflux.app", "Server address", "https://reader.miniflux.app", "Username (leave empty for an API key)",
            "Password or API key", "An API key comes from Settings › API Keys in Miniflux.")
        service(ui, "feedbin", "Feedbin", "Paid service", null, null, "Email", "Password", null)
        // Inoreader needs an app key registered with them, so it isn't offered yet
        val ino = card()
        ino.addView(header("I", "Inoreader", "Free and paid plans · coming later", null))
        ino.alpha = 0.6f
        content.addView(ino)
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = getDrawable(R.drawable.rounded_24)
        backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorSurfaceContainer"))
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
    }

    private fun header(letter: String, name: String, sub: String, click: (() -> Unit)?): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(SiteIconView(this).apply { set(name, null) }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = name; textSize = 17f; setTextColor(attrColor("colorOnSurface"))
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        col.addView(TextView(this).apply { text = sub; textSize = 13f; setTextColor(attrColor("colorOnSurfaceVariant")) })
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (click != null) { row.setOnClickListener { click() }; row.isClickable = true }
        return row
    }

    private fun field(label: String, start: String?, password: Boolean, url: Boolean): Pair<TextInputLayout, TextInputEditText> {
        val edit = TextInputEditText(this).apply {
            setText(start.orEmpty()); isSingleLine = true
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                url -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            }
        }
        val box = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = label
            if (password) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(edit)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        return box to edit
    }

    private fun service(ui: SettingsUi, key: String, name: String, sub: String, serverLabel: String?, serverHint: String?,
                        userLabel: String, secretLabel: String, help: String?) {
        val c = card()
        c.addView(header(name.take(1), name, sub) { open = if (open == key) null else key; rebuild() })
        if (open == key) {
            val server = serverLabel?.let { field(it, null, password = false, url = true).also { (box, _) -> box.placeholderText = serverHint; c.addView(box) } }
            val (userBox, user) = field(userLabel, null, password = false, url = false)
            c.addView(userBox)
            val (secretBox, secret) = field(secretLabel, null, password = true, url = false)
            c.addView(secretBox)
            help?.let { c.addView(TextView(this).apply { text = it; textSize = 13f; setTextColor(attrColor("colorOnSurfaceVariant")); setPadding(dp(4), dp(8), dp(4), 0) }) }
            val error = TextView(this).apply { textSize = 13f; setTextColor(attrColor("colorError")); visibility = View.GONE; setPadding(dp(4), dp(8), dp(4), 0) }
            c.addView(error)
            val connect = MaterialButton(this).apply {
                text = "Connect"
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { topMargin = dp(12); gravity = Gravity.END }
            }
            connect.setOnClickListener {
                var address = server?.second?.text?.toString()?.trim().orEmpty()
                if (address.isNotEmpty() && !address.startsWith("http")) address = "https://$address"
                val account = Sync.Account(key, address, user.text.toString().trim(), secret.text.toString())
                if (serverLabel != null && address.isEmpty()) { error.text = "Enter your server's address"; error.visibility = View.VISIBLE; return@setOnClickListener }
                connect.isEnabled = false; connect.text = "Connecting…"; error.visibility = View.GONE
                lifecycleScope.launch {
                    val problem = withContext(Dispatchers.IO) {
                        try { Sync.signIn(this@SyncActivity, account); null } catch (e: Exception) { Sync.describe(e) }
                    }
                    if (problem != null) {
                        connect.isEnabled = true; connect.text = "Connect"
                        error.text = problem; error.visibility = View.VISIBLE
                    } else {
                        rebuild()
                        Refresher.refresh(this@SyncActivity)
                        rebuild()
                    }
                }
            }
            Motion.press(connect)
            c.addView(connect)
        }
        content.addView(c)
    }

    private fun signedIn(ui: SettingsUi, a: Sync.Account) {
        val name = Sync.services.firstOrNull { it.first == a.service }?.second ?: a.service
        val c = card().apply { backgroundTintList = android.content.res.ColorStateList.valueOf(attrColor("colorPrimaryContainer")) }
        val where = listOfNotNull(a.user.ifBlank { null }, FeedParser.hostOf(a.server.ifBlank { "https://feedbin.com" })).joinToString(" · ")
        c.addView(header(name.take(1), "Syncing with $name", where, null))
        val last = Sync.lastSync(this)
        val status = Sync.lastError(this)?.let { "Last try: $it" } ?: if (last > 0) "Last synced " + agoPhrase(last).lowercase() else "Syncing for the first time…"
        c.addView(TextView(this).apply { text = status; textSize = 13f; setTextColor(attrColor("colorOnPrimaryContainer")); setPadding(dp(4), dp(10), dp(4), 0) })
        content.addView(c)
        ui.row(R.drawable.ic_sync, "Sync now", "Also happens whenever Feed Glance checks for new stories", chevron = false) {
            lifecycleScope.launch { Refresher.refresh(this@SyncActivity); rebuild() }
        }
        ui.row(R.drawable.ic_close, "Stop syncing", "Your feeds and stories stay on this phone", chevron = false, danger = true) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Stop syncing with $name?")
                .setMessage("Feed Glance will fetch your feeds itself again. Nothing is removed from $name.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Stop syncing") { _, _ ->
                    lifecycleScope.launch { withContext(Dispatchers.IO) { Sync.signOut(this@SyncActivity) }; rebuild() }
                }.show()
        }
    }
}
