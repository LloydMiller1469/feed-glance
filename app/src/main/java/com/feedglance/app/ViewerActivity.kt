package com.feedglance.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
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
        fun open(context: Context, pictures: List<Readable.Picture>, index: Int, source: String?, title: String?) {
            context.startActivity(Intent(context, ViewerActivity::class.java)
                .putExtra("urls", pictures.map { it.url }.toTypedArray())
                .putExtra("captions", pictures.map { it.caption ?: "" }.toTypedArray())
                .putExtra("index", index)
                .putExtra("source", listOfNotNull(source, title).joinToString(" · ")))
        }
    }

    private lateinit var urls: Array<String>
    private lateinit var captions: Array<String>
    private lateinit var pages: RecyclerView
    private lateinit var strip: RecyclerView
    private lateinit var chrome: View
    private var current = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        urls = intent.getStringArrayExtra("urls") ?: emptyArray()
        captions = intent.getStringArrayExtra("captions") ?: emptyArray()
        current = intent.getIntExtra("index", 0).coerceIn(0, maxOf(0, urls.size - 1))
        chrome = findViewById(R.id.viewChrome)
        pages = findViewById(R.id.viewPages)
        strip = findViewById(R.id.viewStrip)
        findViewById<TextView>(R.id.viewSource).text = intent.getStringExtra("source")
        findViewById<View>(R.id.viewClose).setOnClickListener { finish() }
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
