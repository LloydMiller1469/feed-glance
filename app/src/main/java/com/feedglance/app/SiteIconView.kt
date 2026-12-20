package com.feedglance.app

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import coil.dispose
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearanceModel

/**
 * A feed's little logo: the site's own icon when it has one, otherwise its first letter on a colour
 * that's always the same for that feed. A rounded square, like app icons.
 */
class SiteIconView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private val letter = TextView(context).apply {
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val image = ShapeableImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private var shownUrl: String? = null
    private var circle = false

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(letter, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shape()
        letter.textSize = (h / resources.displayMetrics.scaledDensity) * 0.42f
    }

    /** Round instead of a rounded square. */
    fun setCircle(on: Boolean) { circle = on; shape() }

    private fun radius() = if (circle) minOf(width, height) / 2f else minOf(width, height) * 0.3f

    private fun shape() {
        val r = radius()
        image.shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(r).build()
        (letter.background as? GradientDrawable)?.cornerRadius = r
    }

    /** Shows [title]'s icon from [iconUrl], or its letter. [dim] greys it out, for feeds with nothing unread. */
    fun set(title: String, iconUrl: String?, dim: Boolean = false) {
        val (bg, fg) = badgeColours(context, title)
        letter.text = initial(title)
        letter.background = GradientDrawable().apply {
            cornerRadius = radius()
            setColor(if (dim) context.attrColor("colorSurfaceContainerHighest") else bg)
        }
        letter.setTextColor(if (dim) context.attrColor("colorOnSurfaceVariant") else fg)
        image.alpha = if (dim) 0.55f else 1f
        val url = iconUrl?.takeIf { it.isNotBlank() && Prefs(context).loadPictures != "never" }
        if (url == shownUrl) return
        shownUrl = url
        image.dispose()
        if (url == null) { image.visibility = View.GONE; letter.visibility = View.VISIBLE; return }
        // Invisible rather than gone while it loads: the picture loader waits for the view to have a size
        image.visibility = View.INVISIBLE
        image.setBackgroundColor(context.attrColor("colorSurfaceContainerLowest"))
        image.load(url) {
            crossfade(false)
            listener(
                onSuccess = { _, result ->
                    // Tiny favicons look blurry stretched; show the letter for those instead
                    val d = result.drawable
                    if (d.intrinsicWidth in 1..31 && width > context.dp(28)) { image.visibility = View.GONE; letter.visibility = View.VISIBLE }
                    else { image.visibility = View.VISIBLE; letter.visibility = View.INVISIBLE }
                },
                onError = { _, _ -> image.visibility = View.GONE; letter.visibility = View.VISIBLE })
        }
    }
}
