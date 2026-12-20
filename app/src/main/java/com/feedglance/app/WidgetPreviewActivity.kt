package com.feedglance.app

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Both widgets drawn as they'd look on a home screen. Used by the emulator test to check them. */
class WidgetPreviewActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(dp(16), dp(24), dp(16), dp(24))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2B6E67.toInt(), 0xFF6C8FB0.toInt(), 0xFFE7B98C.toInt()))
        }
        setContentView(column)
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) { Widgets.load(this@WidgetPreviewActivity) }
            val picture = Widgets.picture(this@WidgetPreviewActivity, data.top)
            for ((views, height) in listOf(Widgets.headlines(this@WidgetPreviewActivity, data) to 300, Widgets.top(this@WidgetPreviewActivity, data, picture) to 180)) {
                val frame = FrameLayout(this@WidgetPreviewActivity)
                // The application context inflates plain views, as a home screen does (AppCompat's would be refused)
                frame.addView(views.apply(applicationContext, frame))
                column.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height)).apply { bottomMargin = dp(20) })
            }
        }
    }
}
