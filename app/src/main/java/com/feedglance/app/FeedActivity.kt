package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

/** One feed's stories (or a podcast's episodes). */
class FeedActivity : AppCompatActivity(), StoryList.Host {
    private lateinit var stories: StoryList

    companion object {
        fun open(context: Context, feedId: Long) {
            context.startActivity(Intent(context, FeedActivity::class.java).putExtra("feed", feedId))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getLongExtra("feed", -1)
        val root = FrameLayout(this).apply { fitsSystemWindows = true; setBackgroundColor(attrColor("colorSurface")) }
        val view = layoutInflater.inflate(R.layout.page_stories, root, false)
        root.addView(view)
        // The podcast playing now
        val mini = layoutInflater.inflate(R.layout.mini_player, root, false)
        (mini.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(16)
        root.addView(mini)
        setContentView(root)
        stories = StoryList(this, view, StoryList.Mode.FEED, feedId = id, host = this)
        val player = Podcasts.Mini(mini) { s -> ArticleActivity.open(this, s.id, longArrayOf(s.id)) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Podcasts.now.collect { player.show(it); stories.playerShown(it != null, extra = 0) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        stories.syncStates()
    }

    override fun snackbarAnchor(): View? = null
    override fun openDiscover() { startActivity(Intent(this, MainActivity::class.java).putExtra("open", "discover")) }
    override fun openSettings() { startActivity(Intent(this, SettingsActivity::class.java)) }
    override fun openFeedMenu(feed: Feed) {
        FeedMenu.show(this, feed) { removed -> if (removed) finish() else stories.reload() }
    }
}
