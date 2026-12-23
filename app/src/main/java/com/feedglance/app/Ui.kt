package com.feedglance.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.widget.Toast
import androidx.annotation.AttrRes
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
fun View.dp(v: Int): Int = context.dp(v)

fun Context.themeColor(@AttrRes attr: Int): Int = MaterialColors.getColor(this, attr, 0xFF808080.toInt())

private val attrIds = HashMap<String, Int>()

/** A colour from the theme by its attribute name, such as "colorPrimary" or "colorSurfaceContainerHigh". */
fun Context.attrColor(name: String): Int {
    val id = attrIds.getOrPut(name) { resources.getIdentifier(name, "attr", packageName) }
    return if (id == 0) 0xFF808080.toInt() else themeColor(id)
}

/** #RRGGBB for a colour, for the reader's web page. */
fun hex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

/** "4 h", "2 d", "Just now" or a date. */
fun shortAge(ms: Long, now: Long = System.currentTimeMillis()): String {
    val d = now - ms
    return when {
        d < 60_000L -> "Just now"
        d < 3_600_000L -> "${d / 60_000L} min"
        d < 86_400_000L -> "${d / 3_600_000L} h"
        d < 7 * 86_400_000L -> "${d / 86_400_000L} d"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))
    }
}

/** "New post 2 h ago", for a feed's last story. */
fun agoPhrase(ms: Long): String =
    if (System.currentTimeMillis() - ms < 60_000L) "just now"
    else DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()

/** How long ago, as a length of time: "3 days", "6 weeks", "2 months". */
fun sinceSpan(ms: Long, short: Boolean = false): String {
    val days = ((System.currentTimeMillis() - ms) / 86_400_000L).toInt()
    fun unit(n: Int, one: String, many: String, abbr: String) = if (short) "$n $abbr" else "$n " + if (n == 1) one else many
    return when {
        days < 1 -> if (short) "today" else "a day"
        days < 14 -> unit(days, "day", "days", "d")
        days < 60 -> unit(days / 7, "week", "weeks", "wk")
        days < 730 -> unit(days / 30, "month", "months", "mo")
        else -> unit(days / 365, "year", "years", "yr")
    }
}

/** The heading for a day in a list of stories. */
fun dayLabel(ms: Long, afterHero: Boolean): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    fun sameDay(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        sameDay(now, then) -> if (afterHero) "Earlier today" else "Today"
        sameDay(yesterday, then) -> "Yesterday"
        now.timeInMillis - ms < 6 * 86_400_000L -> SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(ms))
        else -> SimpleDateFormat("d MMMM", Locale.getDefault()).format(Date(ms))
    }
}

/** A letter badge's colours for a feed, the same every time for the same name. */
fun badgeColours(context: Context, key: String): Pair<Int, Int> {
    val pairs = listOf(R.color.badge1 to R.color.badge1_on, R.color.badge2 to R.color.badge2_on, R.color.badge3 to R.color.badge3_on,
        R.color.badge4 to R.color.badge4_on, R.color.badge5 to R.color.badge5_on, R.color.badge6 to R.color.badge6_on)
    val (bg, fg) = pairs[abs(key.lowercase().hashCode()) % pairs.size]
    return ContextCompat.getColor(context, bg) to ContextCompat.getColor(context, fg)
}

fun initial(title: String): String = title.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"

fun openLink(context: Context, url: String?) {
    if (url.isNullOrBlank()) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No app can open this link", Toast.LENGTH_SHORT).show()
    }
}

fun shareLink(context: Context, title: String, url: String?) {
    if (url.isNullOrBlank()) return
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, url)
    context.startActivity(Intent.createChooser(send, null))
}

/**
 * Spring motion in the spirit of Material 3 Expressive: presses squash a little, things settle with a bounce.
 * Everything settles instantly when the phone's animations are turned off.
 */
object Motion {
    fun on(): Boolean = ValueAnimator.areAnimatorsEnabled()

    private val springs = WeakHashMap<View, MutableMap<DynamicAnimation.ViewProperty, SpringAnimation>>()

    fun spring(v: View, prop: DynamicAnimation.ViewProperty, target: Float, damping: Float = 0.75f, stiffness: Float = 500f) {
        val a = springs.getOrPut(v) { mutableMapOf() }.getOrPut(prop) { SpringAnimation(v, prop) }
        if (!on()) { if (a.isRunning) a.cancel(); prop.setValue(v, target); return }
        val force = a.spring ?: SpringForce().also { a.setSpring(it) }
        force.setDampingRatio(damping).setStiffness(stiffness)
        a.animateToFinalPosition(target)
    }

    /** Slides and fades a view in from a little below. */
    fun enter(v: View, delay: Long = 0) {
        if (!on()) { v.alpha = 1f; v.translationY = 0f; return }
        v.alpha = 0f; v.translationY = v.dp(24).toFloat()
        v.postDelayed({
            spring(v, DynamicAnimation.ALPHA, 1f, 1f, 300f)
            spring(v, DynamicAnimation.TRANSLATION_Y, 0f, 0.7f, 400f)
        }, delay)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun press(v: View) {
        if (v.getTag(R.id.motion_press) == true) return
        v.setTag(R.id.motion_press, true)
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val inset = 12 * view.resources.displayMetrics.density
                    val s = (1f - inset / maxOf(view.width, view.height, 1)).coerceIn(0.93f, 0.985f)
                    spring(view, DynamicAnimation.SCALE_X, s, 1f, 1400f)
                    spring(view, DynamicAnimation.SCALE_Y, s, 1f, 1400f)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    spring(view, DynamicAnimation.SCALE_X, 1f, 0.5f, 600f)
                    spring(view, DynamicAnimation.SCALE_Y, 1f, 0.5f, 600f)
                }
            }
            false
        }
    }

    fun pressAll(root: View) {
        if ((root is MaterialCardView && root.isClickable) || root is MaterialButton) press(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) pressAll(root.getChildAt(i))
    }

    /** A bouncy curve for layout transitions, shaped like a spring. */
    class SpringInterpolator(private val damping: Float = 0.72f, private val cycles: Float = 1.6f) : Interpolator {
        override fun getInterpolation(t: Float): Float {
            val w = 2 * Math.PI * cycles
            val wd = w * sqrt(1.0 - damping * damping)
            val e = exp(-damping * w * t)
            return (1 - e * (cos(wd * t) + damping * w / wd * sin(wd * t))).toFloat()
        }
    }
}
