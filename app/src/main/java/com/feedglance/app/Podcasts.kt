package com.feedglance.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Podcasts: episodes play in the background with controls in the notification and on the lock screen.
 * Where you stopped is remembered for each episode, and a finished episode counts as read.
 */
object Podcasts {
    /** What's playing, for the mini player and the reader. */
    data class Now(val story: Story, val playing: Boolean, val position: Long, val duration: Long, val speed: Float) {
        val remaining get() = (duration - position).coerceAtLeast(0)
    }

    private val _now = MutableStateFlow<Now?>(null)
    val now: StateFlow<Now?> = _now
    private var controller: MediaController? = null
    private var connecting = false
    private val waiting = mutableListOf<(MediaController) -> Unit>()
    private var current: Story? = null
    private var ticker: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var app: Context
    private var lastSaved = 0L
    private val speeds = listOf(1f, 1.2f, 1.5f, 2f, 0.8f)

    private fun connect(context: Context, then: (MediaController) -> Unit) {
        app = context.applicationContext
        controller?.let { then(it); return }
        waiting += then
        if (connecting) return
        connecting = true
        val token = SessionToken(app, ComponentName(app, PlayerService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            connecting = false
            val c = try { future.get() } catch (e: Exception) { null } ?: return@addListener
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) { publish() }
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) finished() }
            })
            waiting.toList().forEach { it(c) }
            waiting.clear()
            tick()
        }, ContextCompat.getMainExecutor(app))
    }

    fun play(context: Context, story: Story) {
        val url = story.audioUrl ?: return
        connect(context) { c ->
            if (current?.id == story.id && c.mediaItemCount > 0) {
                if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
                c.play(); return@connect
            }
            savePosition()
            current = story
            val artwork = (story.imageUrl ?: story.feedIcon)?.takeIf { it.startsWith("http") && !Demo.isDemo(it) }
            val item = MediaItem.Builder().setMediaId(story.id.toString()).setUri(Uri.parse(url))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(story.title).setArtist(story.feedTitle)
                    .setArtworkUri(artwork?.let { Uri.parse(it) }).build())
                .build()
            val start = if (story.audioDuration > 0 && story.audioPosition > story.audioDuration * 1000L - 5000) 0 else story.audioPosition
            c.setMediaItem(item, start)
            c.setPlaybackSpeed(Prefs(context).audioRate)
            c.prepare()
            c.play()
            publish()
        }
    }

    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else it.play() } }
    fun seekBy(ms: Long) { controller?.let { it.seekTo((it.currentPosition + ms).coerceIn(0, maxOf(0, it.duration))) } }
    fun seekTo(ms: Long) { controller?.seekTo(ms) }

    fun cycleSpeed(context: Context) {
        val prefs = Prefs(context)
        val next = speeds[(speeds.indexOfFirst { kotlin.math.abs(it - prefs.audioRate) < 0.01f } + 1) % speeds.size]
        prefs.audioRate = next
        controller?.setPlaybackSpeed(next)
        publish()
    }

    fun stop() {
        savePosition()
        controller?.stop(); controller?.clearMediaItems()
        current = null
        _now.value = null
    }

    private fun publish() {
        val c = controller ?: return
        val s = current
        if (s == null || c.mediaItemCount == 0) { _now.value = null; return }
        val duration = if (c.duration > 0) c.duration else s.audioDuration * 1000L
        _now.value = Now(s, c.isPlaying || (c.playWhenReady && c.playbackState == Player.STATE_BUFFERING),
            c.currentPosition.coerceAtLeast(0), duration, c.playbackParameters.speed)
    }

    private fun tick() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                publish()
                if (System.currentTimeMillis() - lastSaved > 10_000 && controller?.isPlaying == true) savePosition()
                delay(500)
            }
        }
    }

    private fun savePosition() {
        val s = current ?: return
        val c = controller ?: return
        val pos = c.currentPosition
        s.audioPosition = pos
        lastSaved = System.currentTimeMillis()
        CoroutineScope(Dispatchers.IO).launch { Db.get(app).setAudioPosition(s.id, pos) }
    }

    private fun finished() {
        val s = current ?: return
        s.audioPosition = 0; s.read = true
        CoroutineScope(Dispatchers.IO).launch {
            val db = Db.get(app)
            db.setAudioPosition(s.id, 0)
            db.setRead(listOf(s.id), true)
        }
        publish()
    }

    fun formatTime(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600; val m = (total % 3600) / 60; val sec = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** "48 min", or "18 min left" for an episode you've started. */
    fun lengthLabel(s: Story): String? {
        if (s.audioUrl == null) return null
        val total = s.audioDuration
        if (s.read && s.audioPosition == 0L) return if (total > 0) "${maxOf(1, total / 60)} min · played" else "played"
        if (s.audioPosition > 0 && total > 0) return "${maxOf(1, (total - s.audioPosition / 1000).toInt() / 60)} min left"
        return if (total > 0) "${maxOf(1, total / 60)} min" else "Episode"
    }

    /** The little player above the tab bar. */
    class Mini(private val root: View, private val open: (Story) -> Unit) {
        private val title: TextView = root.findViewById(R.id.miniTitle)
        private val time: TextView = root.findViewById(R.id.miniTime)
        private val play: ImageButton = root.findViewById(R.id.miniPlay)
        private val progress: LinearProgressIndicator = root.findViewById(R.id.miniProgress)
        private val icon: SiteIconView = root.findViewById(R.id.miniIcon)
        private var shownId = -1L

        init {
            play.setOnClickListener { toggle() }
            root.findViewById<View>(R.id.miniBack).setOnClickListener { seekBy(-15_000) }
            root.setOnClickListener { now.value?.story?.let(open) }
            Motion.press(play)
            progress.max = 1000
        }

        fun show(n: Now?) {
            if (n == null) {
                if (root.visibility == View.VISIBLE) root.animate().alpha(0f).translationY(root.dp(24).toFloat()).setDuration(160)
                    .withEndAction { root.visibility = View.GONE }.start()
                shownId = -1
                return
            }
            if (root.visibility != View.VISIBLE) {
                root.visibility = View.VISIBLE
                Motion.enter(root)
            }
            if (shownId != n.story.id) {
                shownId = n.story.id
                title.text = n.story.title
                icon.set(n.story.feedTitle, n.story.feedIcon)
            }
            time.text = "${formatTime(n.position)} of ${formatTime(n.duration)} · ${String.format(java.util.Locale.US, "%.1f×", n.speed)}"
            play.setImageResource(if (n.playing) R.drawable.ic_pause else R.drawable.ic_play)
            play.contentDescription = if (n.playing) "Pause" else "Play"
            progress.setProgressCompat(if (n.duration > 0) (n.position * 1000 / n.duration).toInt() else 0, false)
        }
    }
}

/** Keeps a podcast playing when you leave the app, with a media notification. */
class PlayerService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(15_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
