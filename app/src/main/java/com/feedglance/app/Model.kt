package com.feedglance.app

/** A feed you follow. */
data class Feed(
    val id: Long,
    val url: String,
    val title: String,
    val siteUrl: String?,
    val folder: String,
    val addedAt: Long,
    val lastFetch: Long,
    val lastError: String?,
    /** Days after which unread stories are marked read for this feed; -1 uses the app setting, 0 is never. */
    val markReadAfter: Int,
    val unread: Int = 0,
    val newest: Long = 0,
)

/** One story (an item or entry in a feed). */
data class Story(
    val id: Long,
    val feedId: Long,
    val feedTitle: String,
    val url: String?,
    val title: String,
    val author: String?,
    val summary: String?,
    val content: String?,
    val imageUrl: String?,
    val videoUrl: String?,
    val published: Long,
    var read: Boolean,
    var saved: Boolean,
    val fullContent: String? = null,
)

/** A story as it comes out of a feed, before it has an id. */
data class ParsedStory(
    val guid: String,
    val url: String?,
    val title: String,
    val author: String?,
    val summary: String?,
    val content: String?,
    val imageUrl: String?,
    val videoUrl: String?,
    val published: Long,
)

/** What a feed's own file says about it. */
data class ParsedFeed(
    val title: String,
    val siteUrl: String?,
    val description: String?,
    val stories: List<ParsedStory>,
)

/** A feed you could follow: from search, a topic list, or a web page. */
data class FeedSuggestion(
    val url: String,
    val title: String,
    val description: String?,
    val siteUrl: String?,
    val topic: String? = null,
)

/** Which stories a list shows. */
enum class Filter { UNREAD, ALL, SAVED }
