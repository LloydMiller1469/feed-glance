package com.feedglance.app

import android.content.ContentValues
import android.content.Context
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import androidx.dynamicanimation.animation.DynamicAnimation
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import coil.imageLoader
import coil.load
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearanceModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An article's pictures, full screen: swipe between them, pinch to zoom, save or share. */
class ViewerActivity : AppCompatActivity() {

    companion object {
        /** [from] is where the picture sits on screen, so it can zoom out of the page and back into it. */
        fun open(context: Context, pictures: List<Readable.Picture>, index: Int, source: String?, title: String?, from: Rect? = null) {
            context.startActivity(Intent(context, ViewerActivity::class.java)
                .putExtra("urls", pictures.map { it.url }.toTypedArray())
                .putExtra("captions", pictures.map { it.caption ?: "" }.toTypedArray())
                .putExtra("index", index)
                .putExtra("from", from)
                .putExtra("source", listOfNotNull(source, title).joinToString(" · ")))
            (context as? android.app.Activity)?.overridePendingTransition(0, 0)
        }
    }

    private lateinit var urls: Array<String>
    private lateinit var captions: Array<String>
    private lateinit var pages: RecyclerView
    private lateinit var strip: RecyclerView
    private lateinit var chrome: View
    private var current = 0
    private var start = 0
    private var from: Rect? = null
    private lateinit var backdrop: ColorDrawable
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        urls = intent.getStringArrayExtra("urls") ?: emptyArray()
        captions = intent.getStringArrayExtra("captions") ?: emptyArray()
        current = intent.getIntExtra("index", 0).coerceIn(0, maxOf(0, urls.size - 1))
        start = current
        from = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("from", Rect::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra("from")
        backdrop = ColorDrawable(0xFF0C1211.toInt())
        findViewById<View>(R.id.viewRoot).background = backdrop
        chrome = findViewById(R.id.viewChrome)
        pages = findViewById(R.id.viewPages)
        strip = findViewById(R.id.viewStrip)
        findViewById<TextView>(R.id.viewSource).text = intent.getStringExtra("source")
        findViewById<View>(R.id.viewClose).setOnClickListener { close() }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })
        findViewById<View>(R.id.viewShare).setOnClickListener { shareLink(this, "Picture", urls.getOrNull(current)) }
        val save = findViewById<View>(R.id.viewSave)
        if (Build.VERSION.SDK_INT < 29) save.visibility = View.GONE
        save.setOnClickListener { if (Build.VERSION.SDK_INT >= 29) savePicture() }

        pages.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        pages.adapter = PageAdapter()
        PagerSnapHelper().attachToRecyclerView(pages)
        pages.scrollToPosition(current)
        pages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                if (state == RecyclerView.SCROLL_STATE_IDLE) {
                    val pos = (rv.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
                    if (pos >= 0 && pos != current) { current = pos; update() }
                }
            }
        })

        strip.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        strip.adapter = StripAdapter()
        strip.visibility = if (urls.size > 1) View.VISIBLE else View.GONE
        update()
        if (savedInstanceState == null) zoomIn()
    }

    /** The picture grows out of the spot it had in the article, and the dark backdrop fades in. */
    private fun zoomIn() {
        val r = from
        if (!Motion.on() || r == null || r.width() <= 0) return
        backdrop.alpha = 0; chrome.alpha = 0f
        pages.visibility = View.INVISIBLE
        pages.post {
            val loc = IntArray(2).also { pages.getLocationOnScreen(it) }
            val s = maxOf(r.width().toFloat() / pages.width, 0.2f)
            pages.pivotX = 0f; pages.pivotY = 0f
            pages.scaleX = s; pages.scaleY = s
            // Centre the shrunken page on the picture's old spot
            pages.translationX = r.centerX() - loc[0] - pages.width * s / 2f
            pages.translationY = r.centerY() - loc[1] - pages.height * s / 2f
            pages.visibility = View.VISIBLE
            for (p in listOf(DynamicAnimation.SCALE_X, DynamicAnimation.SCALE_Y)) Motion.spring(pages, p, 1f, 0.8f, 380f)
            Motion.spring(pages, DynamicAnimation.TRANSLATION_X, 0f, 0.8f, 380f)
            Motion.spring(pages, DynamicAnimation.TRANSLATION_Y, 0f, 0.8f, 380f)
            ValueAnimator.ofInt(0, 255).apply { duration = 220; addUpdateListener { backdrop.alpha = it.animatedValue as Int } }.start()
            chrome.animate().alpha(1f).setStartDelay(160).setDuration(180).start()
        }
    }

    /** Back into the article: into the picture's spot if it's still the same picture, otherwise a fade. */
    private fun close() {
        if (closing) return
        closing = true
        val r = from
        if (!Motion.on()) { finish(); overridePendingTransition(0, 0); return }
        chrome.animate().alpha(0f).setDuration(120).start()
        ValueAnimator.ofInt(backdrop.alpha, 0).apply { duration = 220; addUpdateListener { backdrop.alpha = it.animatedValue as Int } }.start()
        val a = pages.animate().setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator())
        if (r != null && current == start && r.width() > 0) {
            val loc = IntArray(2).also { pages.getLocationOnScreen(it) }
            val s = r.width().toFloat() / pages.width
            pages.pivotX = 0f; pages.pivotY = 0f
            a.scaleX(s).scaleY(s)
                .translationX(r.centerX() - (loc[0] - pages.translationX) - pages.width * s / 2f)
                .translationY(r.centerY() - (loc[1] - pages.translationY) - pages.height * s / 2f)
        } else a.alpha(0f)
        a.withEndAction { finish(); overridePendingTransition(0, 0) }.start()
    }

    /** Dragging a picture down (when it isn't zoomed in) pulls it away; let go far enough and it closes. */
    private fun dragged(dy: Float) {
        pages.translationY = dy
        val f = (1f - kotlin.math.abs(dy) / (pages.height * 0.6f)).coerceIn(0f, 1f)
        backdrop.alpha = (255 * f).toInt()
        chrome.alpha = f
        pages.scaleX = 1f - (1f - f) * 0.15f; pages.scaleY = pages.scaleX
    }

    private fun dragEnded(dismiss: Boolean) {
        if (dismiss) { close(); return }
        Motion.spring(pages, DynamicAnimation.TRANSLATION_Y, 0f, 0.65f, 500f)
        Motion.spring(pages, DynamicAnimation.SCALE_X, 1f, 0.65f, 500f)
        Motion.spring(pages, DynamicAnimation.SCALE_Y, 1f, 0.65f, 500f)
        ValueAnimator.ofInt(backdrop.alpha, 255).apply { duration = 160; addUpdateListener { backdrop.alpha = it.animatedValue as Int } }.start()
        chrome.animate().alpha(1f).setDuration(160).start()
    }

    private fun update() {
        findViewById<TextView>(R.id.viewCount).text = if (urls.size > 1) "${current + 1} of ${urls.size}" else ""
        val caption = captions.getOrNull(current).orEmpty()
        findViewById<TextView>(R.id.viewCaption).apply { text = caption; visibility = if (caption.isBlank()) View.GONE else View.VISIBLE }
        strip.adapter?.notifyDataSetChanged()
        strip.smoothScrollToPosition(current)
    }

    private fun toggleChrome() {
        val show = chrome.alpha < 0.5f
        chrome.animate().alpha(if (show) 1f else 0f).setDuration(180).start()
        chrome.isClickable = false
    }

    @androidx.annotation.RequiresApi(29)
    private fun savePicture() {
        val url = urls.getOrNull(current) ?: return
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val result = imageLoader.execute(ImageRequest.Builder(this@ViewerActivity).data(url).allowHardware(false).build())
                    val bitmap = (result as? SuccessResult)?.drawable?.toBitmap() ?: return@withContext false
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "FeedGlance_${System.currentTimeMillis()}.jpg")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Feed Glance")
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
                    contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    true
                } catch (e: Exception) { false }
            }
            Toast.makeText(this@ViewerActivity, if (ok) "Saved to Pictures" else "Couldn't save the picture", Toast.LENGTH_SHORT).show()
        }
    }

    private inner class PageAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = urls.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = ZoomImageView(parent.context)
            v.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            v.onTap = { toggleChrome() }
            v.onDrag = { dragged(it) }
            v.onDragEnd = { dragEnded(it) }
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView as ZoomImageView
            v.contentDescription = captions.getOrNull(position)?.ifBlank { null } ?: "Picture ${position + 1}"
            v.load(urls[position]) { crossfade(false) }
        }
    }

    private inner class StripAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = urls.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = ShapeableImageView(parent.context)
            val size = parent.context.dp(60)
            v.layoutParams = RecyclerView.LayoutParams(size, size).apply { marginEnd = parent.context.dp(8); topMargin = parent.context.dp(6) }
            v.scaleType = ImageView.ScaleType.CENTER_CROP
            v.shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(parent.context.dp(12).toFloat()).build()
            v.setBackgroundColor(0xFF1E302E.toInt())
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView as ShapeableImageView
            v.load(urls[position])
            val selected = position == current
            v.alpha = if (selected) 1f else 0.6f
            v.strokeWidth = if (selected) v.context.dp(3).toFloat() else 0f
            v.strokeColor = android.content.res.ColorStateList.valueOf(0xFFA0F2E7.toInt())
            v.setPadding(if (selected) v.context.dp(2) else 0, if (selected) v.context.dp(2) else 0, if (selected) v.context.dp(2) else 0, if (selected) v.context.dp(2) else 0)
            v.contentDescription = "Picture ${position + 1}" + if (selected) ", showing" else ""
            v.setOnClickListener { current = position; pages.smoothScrollToPosition(position); update() }
        }
    }
}
