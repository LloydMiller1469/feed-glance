package com.feedglance.app

import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView

/** A simple settings-style page: a back button, a big title and a scrolling column. */
abstract class PageActivity : AppCompatActivity() {
    protected val prefs by lazy { Prefs(this) }
    protected val db by lazy { Db.get(this) }
    protected lateinit var content: LinearLayout
        private set

    abstract val pageTitle: String
    abstract fun build(ui: SettingsUi)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(attrColor("colorSurface"))
        }
        val bar = LinearLayout(this).apply { setPadding(dp(8), dp(8), dp(8), 0) }
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = android.content.res.ColorStateList.valueOf(attrColor("colorOnSurface"))
            val tv = TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            setBackgroundResource(tv.resourceId)
            contentDescription = "Back"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(bar)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(40))
        }
        root.addView(NestedScrollView(this).apply { addView(content) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        rebuild()
    }

    protected fun rebuild() {
        content.removeAllViews()
        val ui = SettingsUi(this, content)
        ui.title(pageTitle, 28f)
        build(ui)
    }
}
