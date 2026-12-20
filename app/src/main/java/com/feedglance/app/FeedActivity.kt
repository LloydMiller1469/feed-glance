package com.feedglance.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity

/** One feed's stories. */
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
        val view = layoutInflater.inflate(R.layout.page_stories, null)
        view.fitsSystemWindows = true
        view.setBackgroundColor(attrColor("colorSurface"))
        setContentView(view)
        stories = StoryList(this, view, StoryList.Mode.FEED, feedId = id, host = this)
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
