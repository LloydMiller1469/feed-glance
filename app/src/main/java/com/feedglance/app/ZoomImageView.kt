package com.feedglance.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/** A picture you can pinch, double-tap and drag. While zoomed in it keeps swipes for itself. */
class ZoomImageView(context: Context) : AppCompatImageView(context) {
    private val base = Matrix()
    private val user = Matrix()
    private val shown = Matrix()
    private val values = FloatArray(9)
    var onTap: (() -> Unit)? = null
    /** Dragging down (or up) while not zoomed in, to close the viewer. */
    var onDrag: ((Float) -> Unit)? = null
    var onDragEnd: ((Boolean) -> Unit)? = null
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var velocity: android.view.VelocityTracker? = null

    init { scaleType = ScaleType.MATRIX }

    private fun userScale(): Float { user.getValues(values); return values[Matrix.MSCALE_X] }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        reset()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        reset()
    }

    fun reset() {
        val d = drawable ?: return
        val dw = d.intrinsicWidth.toFloat(); val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0 || dh <= 0 || width == 0 || height == 0) return
        val s = minOf(width / dw, height / dh)
        base.reset()
        base.postScale(s, s)
        base.postTranslate((width - dw * s) / 2f, (height - dh * s) / 2f)
        user.reset()
        apply()
    }

    private fun apply() {
        shown.set(base); shown.postConcat(user)
        imageMatrix = shown
    }

    /** Keeps the picture from sliding off screen. */
    private fun clamp() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        shown.set(base); shown.postConcat(user); shown.mapRect(r)
        var dx = 0f; var dy = 0f
        if (r.width() <= width) dx = width / 2f - r.centerX() else { if (r.left > 0) dx = -r.left; if (r.right < width) dx = width - r.right }
        if (r.height() <= height) dy = height / 2f - r.centerY() else { if (r.top > 0) dy = -r.top; if (r.bottom < height) dy = height - r.bottom }
        user.postTranslate(dx, dy)
    }

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val current = userScale()
            val f = (current * d.scaleFactor).coerceIn(1f, 5f) / current
            user.postScale(f, f, d.focusX, d.focusY)
            clamp(); apply()
            return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (userScale() > 1.05f) user.reset() else user.postScale(2.5f, 2.5f, e.x, e.y)
            clamp(); apply()
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (userScale() <= 1.01f) return false
            user.postTranslate(-dx, -dy)
            clamp(); apply()
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX; downY = event.rawY; dragging = false
                velocity?.recycle(); velocity = android.view.VelocityTracker.obtain()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX; val dy = event.rawY - downY
                if (!dragging && onDrag != null && event.pointerCount == 1 && userScale() <= 1.01f &&
                    kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.5f) {
                    dragging = true
                }
            }
        }
        velocity?.addMovement(event)
        if (dragging) {
            parent?.requestDisallowInterceptTouchEvent(true)
            val dy = event.rawY - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> onDrag?.invoke(dy)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity?.computeCurrentVelocity(1000)
                    val fling = kotlin.math.abs(velocity?.yVelocity ?: 0f) > 1800f * resources.displayMetrics.density / 2.5f
                    dragging = false
                    onDragEnd?.invoke(event.actionMasked == MotionEvent.ACTION_UP && (kotlin.math.abs(dy) > height * 0.18f || fling))
                }
            }
            return true
        }
        scaler.onTouchEvent(event)
        gestures.onTouchEvent(event)
        parent?.requestDisallowInterceptTouchEvent(userScale() > 1.01f || event.pointerCount > 1)
        return true
    }
}
