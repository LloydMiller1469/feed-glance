package com.feedglance.app

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity

/** Reading one story, with previous and next. */
class ArticleActivity : AppCompatActivity(), ReaderPane.Host {

    companion object {
        /** Opens a story; with [from], the screen grows out of the card or row you tapped. */
        fun open(context: Context, id: Long, ids: LongArray, from: View? = null) {
            val intent = Intent(context, ArticleActivity::class.java).putExtra("id", id).putExtra("ids", ids)
            val options = if (from != null && Motion.on() && from.width > 0)
                ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.width, from.height).toBundle() else null
            context.startActivity(intent, options)
        }
    }

    lateinit var pane: ReaderPane
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.reader_pane)
        pane = ReaderPane(this, findViewById(R.id.articleRoot), this)
        pane.ids = intent.getLongArrayExtra("ids") ?: LongArray(0)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (!pane.leaveFullscreen()) finish() }
        })
        pane.load(intent.getLongExtra("id", -1), markRead = true)
    }

    override fun closeReader() = finish()

    override fun onDestroy() {
        pane.destroy()
        super.onDestroy()
    }
}
