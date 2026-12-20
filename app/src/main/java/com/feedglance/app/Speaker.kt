package com.feedglance.app

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.dynamicanimation.animation.DynamicAnimation
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Locale

/**
 * Listen: reads the article aloud with the phone's voice, a paragraph at a time, highlighting the one
 * it's reading. A small player sits above the reading bar.
 */
class Speaker(private val pane: ReaderPane) : TextToSpeech.OnInitListener {
    private val context = pane.root.context
    private val prefs = Prefs(context)
    private var tts: TextToSpeech? = null
    private var ready = false
    private var paragraphs: List<String> = emptyList()
    private var index = 0
    var playing = false
        private set
    private var card: View? = null
    private var playButton: ImageButton? = null
    private var status: TextView? = null
    private var progress: LinearProgressIndicator? = null
    private var speedButton: MaterialButton? = null
    private val speeds = listOf(1f, 1.2f, 1.5f, 2f, 0.8f)

    init {
        pane.listen.visibility = View.VISIBLE
        pane.listen.setOnClickListener { if (card == null) start() else stop() }
    }

    /** A new story is on screen: stop reading the old one. */
    fun storyChanged() { stop() }

    fun start() {
        paragraphs = pane.page?.speech.orEmpty()
        if (paragraphs.isEmpty()) return
        index = 0
        showCard()
        if (tts == null) tts = TextToSpeech(context.applicationContext, this)
        else if (ready) speakFrom(index)
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            Toast.makeText(context, "This phone doesn't have a voice for reading aloud", Toast.LENGTH_LONG).show()
            hideCard(); tts?.shutdown(); tts = null
            return
        }
        ready = true
        val t = tts ?: return
        val lang = Locale.getDefault()
        if (t.isLanguageAvailable(lang) >= TextToSpeech.LANG_AVAILABLE) t.language = lang
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {
                val i = id.removePrefix("p").toIntOrNull() ?: return
                pane.root.post { index = i; highlight(i); updateCard() }
            }
            override fun onDone(id: String) {
                val i = id.removePrefix("p").toIntOrNull() ?: return
                if (i >= paragraphs.size - 1) pane.root.post { finished() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) {}
        })
        if (card != null) speakFrom(index)
    }

    private fun speakFrom(i: Int) {
        val t = tts ?: return
        t.stop()
        t.setSpeechRate(prefs.speechRate)
        index = i.coerceIn(0, paragraphs.size - 1)
        for (p in index until paragraphs.size) {
            t.speak(paragraphs[p], if (p == index) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "p$p")
        }
        playing = true
        highlight(index)
        updateCard()
    }

    private fun pause() {
        tts?.stop()
        playing = false
        updateCard()
    }

    private fun finished() {
        playing = false
        highlight(-1)
        hideCard()
    }

    fun stop() {
        tts?.stop()
        playing = false
        highlight(-1)
        hideCard()
    }

    fun release() {
        tts?.stop(); tts?.shutdown(); tts = null; ready = false
    }

    private fun highlight(i: Int) {
        pane.web.evaluateJavascript("typeof speaking === 'function' && speaking($i)", null)
    }

    // ---------------- The player ----------------

    private fun minutesLeft(): Int {
        val chars = paragraphs.drop(index).sumOf { it.length }
        return maxOf(1, Math.round(chars / (15f * 60f * prefs.speechRate)))
    }

    private fun updateCard() {
        playButton?.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        playButton?.contentDescription = if (playing) "Pause" else "Play"
        status?.text = "Read aloud · ${minutesLeft()} min left"
        progress?.setProgressCompat(if (paragraphs.size > 1) index * 100 / (paragraphs.size - 1) else 0, true)
        speedButton?.text = formatSpeed(prefs.speechRate)
        pane.listen.backgroundTintList = ColorStateList.valueOf(if (card != null) context.attrColor("colorSecondaryContainer") else 0)
        pane.listen.contentDescription = if (card != null) "Listening. Tap to stop" else "Listen"
    }

    private fun formatSpeed(r: Float) = String.format(Locale.US, "%.1f×", r)

    private fun showCard() {
        if (card != null) return
        val slot = pane.playerSlot
        val p = pane.palette
        val c = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.getDrawable(R.drawable.rounded_24)
            backgroundTintList = ColorStateList.valueOf(p.chip)
            elevation = context.dp(2).toFloat()
            setPadding(context.dp(16), context.dp(12), context.dp(12), context.dp(12))
        }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply {
            text = pane.story?.title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            textSize = 14f; setTextColor(p.onChip); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        status = TextView(context).apply { textSize = 12f; setTextColor(p.onChip); alpha = 0.8f }
        texts.addView(status)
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
        controls.addView(button(R.drawable.ic_back15, "Back a paragraph") { if (ready) speakFrom(index - 1) }, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        playButton = button(R.drawable.ic_pause, "Pause") { if (playing) pause() else if (ready) speakFrom(index) }.apply {
            backgroundTintList = ColorStateList.valueOf(p.accent); imageTintList = ColorStateList.valueOf(p.onAccent)
        }
        controls.addView(playButton, LinearLayout.LayoutParams(context.dp(52), context.dp(52)).apply { marginStart = context.dp(20); marginEnd = context.dp(20) })
        controls.addView(button(R.drawable.ic_fwd30, "Next paragraph") { if (ready) speakFrom(index + 1) }, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        speedButton = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = formatSpeed(prefs.speechRate); setTextColor(p.onChip); minWidth = 0; minimumWidth = 0
            insetTop = 0; insetBottom = 0; setPadding(context.dp(8), 0, context.dp(8), 0)
            contentDescription = "Reading speed"
            setOnClickListener {
                val next = speeds[(speeds.indexOfFirst { kotlin.math.abs(it - prefs.speechRate) < 0.01f } + 1) % speeds.size]
                prefs.speechRate = next
                if (playing) speakFrom(index) else updateCard()
            }
        }
        top.addView(speedButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(44)))
        c.addView(top)
        c.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(4) })
        progress = LinearProgressIndicator(context).apply {
            max = 100; trackCornerRadius = context.dp(3); trackThickness = context.dp(4)
            setIndicatorColor(p.accent); trackColor = p.track
        }
        c.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(8) })
        slot.removeAllViews()
        slot.addView(c)
        slot.visibility = View.VISIBLE
        card = c
        if (Motion.on()) {
            slot.translationY = context.dp(80).toFloat(); slot.alpha = 0f
            Motion.spring(slot, DynamicAnimation.TRANSLATION_Y, 0f, 0.65f, 420f)
            Motion.spring(slot, DynamicAnimation.ALPHA, 1f, 1f, 400f)
        }
        updateCard()
    }

    private fun hideCard() {
        val slot = pane.playerSlot
        card = null; playButton = null; status = null; progress = null; speedButton = null
        slot.removeAllViews()
        slot.visibility = View.GONE
        updateCard()
    }
}
