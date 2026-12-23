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
    /** The site's own little logo, if it has one. */
    val iconUrl: String? = null,
    /** Pinned to the Favourites row at the top of Today. */
    val pinned: Boolean = false,
    /** Notify straight away about new stories. */
    val alert: Boolean = false,
    /** Its id at the sync service, when sync is on. */
    val remoteId: String? = null,
    val sortOrder: Int = -1,
    val errorSince: Long = 0,
    val openExternal: Boolean = false,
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
    val feedIcon: String? = null,
    val feedPinned: Boolean = false,
    /** A podcast episode or other audio. */
    val audioUrl: String? = null,
    val audioType: String? = null,
    /** Length in seconds, when the feed says. */
    val audioDuration: Int = 0,
    /** Where you stopped listening, in milliseconds. */
    var audioPosition: Long = 0,
    val remoteId: String? = null,
    /** For search results: a little text around the match. */
    val snippet: String? = null,
    var readPos: Int = 0,
    var alsoIn: List<String> = emptyList(),
    var feedUrl: String? = null,
    var openedAt: Long = 0,
    val words: Int = 0,
    val feedExternal: Boolean = false,
    val feedFolder: String = "",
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
    val audioUrl: String? = null,
    val audioType: String? = null,
    val audioDuration: Int = 0,
    /** From a sync service: its id, and whether it's already read or saved there. */
    val remoteId: String? = null,
    val read: Boolean? = null,
    val saved: Boolean? = null,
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
