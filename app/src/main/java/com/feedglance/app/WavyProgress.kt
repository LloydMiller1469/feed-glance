package com.feedglance.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.PI
import kotlin.math.sin

/** How far through an article you are: a wavy line for what you've read, a straight one for the rest. */
class WavyProgress @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val stroke = context.resources.displayMetrics.density * 3.5f
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
        color = context.attrColor("colorPrimary")
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
        color = context.attrColor("colorSecondaryContainer")
    }
    private val path = Path()
    private var shown = 0f
    private var target = 0f
    private val spring = SpringAnimation(FloatValueHolder()).apply {
        spring = SpringForce().setDampingRatio(0.8f).setStiffness(300f)
        addUpdateListener { _, v, _ -> shown = v; invalidate() }
    }

    fun setColours(waveColour: Int, trackColour: Int) {
        wave.color = waveColour; track.color = trackColour; invalidate()
    }

    /** 0 to 1. */
    var progress: Float
        get() = target
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (v == target) return
            target = v
            contentDescription = "${(v * 100).toInt()}% read"
            if (Motion.on()) spring.animateToFinalPosition(v) else { shown = v; invalidate() }
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val cy = height / 2f
        val start = stroke; val end = w - stroke
        val split = start + (end - start) * shown
        val gap = if (shown > 0.001f && shown < 0.999f) stroke * 2.5f else 0f
        if (split + gap < end) canvas.drawLine(split + gap, cy, end, cy, track)
        if (shown > 0.001f) {
            path.reset()
            val amp = height / 2f - stroke
            val length = context.resources.displayMetrics.density * 24f
            var x = start
            path.moveTo(x, cy)
            while (x < split) {
                x = minOf(x + 2f, split)
                path.lineTo(x, cy + amp * sin(2 * PI * (x - start) / length).toFloat())
            }
            canvas.drawPath(path, wave)
        }
    }
}
