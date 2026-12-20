package com.feedglance.app

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import kotlinx.coroutines.launch
import java.util.Locale

/** In the reader, for a podcast episode: play, skip back 15 and forward 30 seconds, speed, and a scrubber. */
class EpisodePlayer(private val activity: AppCompatActivity, private val pane: ReaderPane) {
    private val context = pane.root.context
    private var card: View? = null
    private var play: ImageButton? = null
    private var time: TextView? = null
    private var slider: Slider? = null
    private var speed: MaterialButton? = null
    private var dragging = false

    init {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) { Podcasts.now.collect { update() } }
        }
    }

    /** A new story: show the player if it's an episode. Returns true if it is. */
    fun storyChanged(s: Story): Boolean {
        if (s.audioUrl == null) { hide(); return false }
        show(s)
        return true
    }

    private fun mine(): Podcasts.Now? = Podcasts.now.value?.takeIf { it.story.id == pane.story?.id }

    private fun update() {
        val s = pane.story ?: return
        if (card == null || s.audioUrl == null) return
        val n = mine()
        val playing = n?.playing == true
        play?.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        play?.contentDescription = if (playing) "Pause" else "Play episode"
        val duration = n?.duration ?: (s.audioDuration * 1000L)
        val position = n?.position ?: s.audioPosition
        time?.text = when {
            n == null && position == 0L -> Podcasts.lengthLabel(s) ?: "Episode"
            duration > 0 -> "${Podcasts.formatTime(position)} of ${Podcasts.formatTime(duration)}"
            else -> Podcasts.formatTime(position)
        }
        speed?.text = String.format(Locale.US, "%.1f×", Prefs(context).audioRate)
        if (!dragging) slider?.let { sl ->
            sl.valueTo = maxOf(1f, duration / 1000f)
            sl.value = (position / 1000f).coerceIn(0f, sl.valueTo)
        }
    }

    private fun show(s: Story) {
        val p = pane.palette
        val c = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.getDrawable(R.drawable.rounded_24)
            backgroundTintList = ColorStateList.valueOf(p.chip)
            elevation = context.dp(2).toFloat()
            setPadding(context.dp(16), context.dp(12), context.dp(12), context.dp(6))
        }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply {
            text = s.title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            textSize = 14f; setTextColor(p.onChip); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        time = TextView(context).apply { textSize = 12f; setTextColor(p.onChip); alpha = 0.8f }
        texts.addView(time)
        top.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val controls = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun button(icon: Int, label: String, click: () -> Unit) = ImageButton(context).apply {
            setImageResource(icon); contentDescription = label
            imageTintList = ColorStateList.valueOf(p.onChip)
            background = context.getDrawable(R.drawable.circle); backgroundTintList = ColorStateList.valueOf(0)
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setOnClickListener { click() }
            Motion.press(this)
        }
        controls.addView(button(R.drawable.ic_back15, "Back 15 seconds") { Podcasts.seekBy(-15_000) }, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        play = button(R.drawable.ic_play, "Play episode") {
            val current = pane.story ?: return@button
            if (mine() != null) Podcasts.toggle() else Podcasts.play(activity, current)
        }.apply { backgroundTintList = ColorStateList.valueOf(p.accent); imageTintList = ColorStateList.valueOf(p.onAccent) }
        controls.addView(play, LinearLayout.LayoutParams(context.dp(52), context.dp(52)).apply { marginStart = context.dp(20); marginEnd = context.dp(20) })
        controls.addView(button(R.drawable.ic_fwd30, "Forward 30 seconds") { Podcasts.seekBy(30_000) }, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        speed = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setTextColor(p.onChip); minWidth = 0; minimumWidth = 0; insetTop = 0; insetBottom = 0
            setPadding(context.dp(8), 0, context.dp(8), 0); contentDescription = "Playback speed"
            setOnClickListener { Podcasts.cycleSpeed(context); update() }
        }
        top.addView(speed, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(44)))
        c.addView(top)
        c.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(4) })
        slider = Slider(context).apply {
            valueFrom = 0f; valueTo = maxOf(1f, s.audioDuration.toFloat()); stepSize = 0f
            labelBehavior = com.google.android.material.slider.LabelFormatter.LABEL_GONE
            contentDescription = "Position in episode"
            trackActiveTintList = ColorStateList.valueOf(p.accent); thumbTintList = ColorStateList.valueOf(p.accent)
            trackInactiveTintList = ColorStateList.valueOf(p.track)
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) { dragging = true }
                override fun onStopTrackingTouch(slider: Slider) {
                    dragging = false
                    if (mine() != null) Podcasts.seekTo((slider.value * 1000).toLong())
                }
            })
        }
        c.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pane.playerSlot.removeAllViews()
        pane.playerSlot.addView(c)
        pane.playerSlot.visibility = View.VISIBLE
        card = c
        Motion.enter(pane.playerSlot)
        update()
    }

    private fun hide() {
        if (card == null) return
        card = null; play = null; time = null; slider = null; speed = null
        pane.playerSlot.removeAllViews()
        pane.playerSlot.visibility = View.GONE
    }
}
