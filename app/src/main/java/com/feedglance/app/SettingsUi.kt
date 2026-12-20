package com.feedglance.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch

/** Small building blocks for the settings page and the pop-up panels, in the app's list style. */
class SettingsUi(private val context: Context, private val into: LinearLayout) {

    private fun text(size: Float, colorAttr: String, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(context.attrColor(colorAttr))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun title(s: String, size: Float = 22f): TextView = text(size, "colorOnSurface").also {
        it.text = s
        it.setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(8))
        it.isFocusable = true
        into.addView(it)
    }

    fun note(s: String): TextView = text(13f, "colorOnSurfaceVariant").also {
        it.text = s
        it.setLineSpacing(0f, 1.15f)
        it.setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(8))
        into.addView(it)
    }

    /** A small heading in the accent colour, starting a group of settings. */
    fun section(s: String): TextView = text(14f, "colorPrimary", bold = true).also {
        it.text = s
        it.setPadding(context.dp(4), context.dp(20), context.dp(4), context.dp(4))
        if (android.os.Build.VERSION.SDK_INT >= 28) it.isAccessibilityHeading = true
        into.addView(it)
    }

    fun divider() {
        into.addView(View(context).apply {
            setBackgroundColor(context.attrColor("colorOutlineVariant"))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
    }

    private fun rowShell(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(56)
        setPadding(context.dp(4), context.dp(10), context.dp(4), context.dp(10))
    }

    private fun texts(title: String, sub: String?): Pair<LinearLayout, TextView> {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(16f, "colorOnSurface", bold = true).apply { text = title })
        val subView = text(13f, "colorOnSurfaceVariant").apply { text = sub ?: ""; visibility = if (sub == null) View.GONE else View.VISIBLE }
        col.addView(subView)
        return col to subView
    }

    /** A tappable row. Returns its second line so it can be updated. */
    fun row(icon: Int?, title: String, sub: String?, chevron: Boolean = true, danger: Boolean = false, onClick: () -> Unit): TextView {
        val r = rowShell()
        r.isClickable = true; r.isFocusable = true
        val tv = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        r.setBackgroundResource(tv.resourceId)
        if (icon != null) {
            val circle = ImageView(context).apply {
                setImageResource(icon)
                setBackgroundResource(R.drawable.circle)
                backgroundTintList = ColorStateList.valueOf(context.attrColor(if (danger) "colorErrorContainer" else "colorSecondaryContainer"))
                imageTintList = ColorStateList.valueOf(context.attrColor(if (danger) "colorOnErrorContainer" else "colorOnSecondaryContainer"))
                setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            }
            r.addView(circle, LinearLayout.LayoutParams(context.dp(40), context.dp(40)).apply { marginEnd = context.dp(16) })
        }
        val (col, subView) = texts(title, sub)
        if (danger) (col.getChildAt(0) as TextView).setTextColor(context.attrColor("colorError"))
        r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (chevron) r.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_next)
            imageTintList = ColorStateList.valueOf(context.attrColor("colorOnSurfaceVariant"))
        }, LinearLayout.LayoutParams(context.dp(20), context.dp(20)))
        r.contentDescription = listOfNotNull(title, sub).joinToString(". ")
        r.setOnClickListener { onClick() }
        into.addView(r)
        return subView
    }

    fun switch(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): MaterialSwitch {
        val r = rowShell()
        val (col, _) = texts(title, sub)
        r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = MaterialSwitch(context).apply {
            isChecked = checked
            contentDescription = title
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        r.addView(sw)
        r.setOnClickListener { sw.toggle() }
        into.addView(r)
        return sw
    }

    /** A row of joined buttons, one of which is chosen. */
    fun choice(label: String?, options: List<String>, selected: Int, onSelect: (Int) -> Unit): MaterialButtonToggleGroup {
        if (label != null) into.addView(text(16f, "colorOnSurface", bold = true).apply {
            text = label
            setPadding(context.dp(4), context.dp(10), context.dp(4), context.dp(8))
        })
        val group = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val ids = options.mapIndexed { i, o ->
            val b = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = o
                id = View.generateViewId()
                isCheckable = true
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                insetTop = 0; insetBottom = 0
                minimumWidth = 0; minWidth = 0
                setPadding(context.dp(6), 0, context.dp(6), 0)
                setAllCaps(false)
            }
            group.addView(b, LinearLayout.LayoutParams(0, context.dp(44), 1f))
            b.id
        }
        group.check(ids[selected.coerceIn(0, ids.size - 1)])
        group.addOnButtonCheckedListener { _, id, checked -> if (checked) onSelect(ids.indexOf(id)) }
        into.addView(group, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(6)
        })
        return group
    }
}
