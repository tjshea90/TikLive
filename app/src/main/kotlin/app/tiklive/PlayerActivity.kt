package app.tiklive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flv.FlvExtractor
import kotlin.math.abs

/**
 * The player: ONE ExoPlayer + ONE SurfaceView. Swipe up = next creator, swipe down = previous (the user's [RoomQueue]);
 * offline ones are skipped. Tap shows/hides the info. The player is released in onStop (2 GB Go tablet: no background video).
 * Plain Views, no animations. Chat and like/dislike arrive in later milestones (see HANDOFF.md).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    private lateinit var frame: VideoFrame
    private lateinit var header: LinearLayout
    private lateinit var nameLine: TextView
    private lateinit var titleLine: TextView
    private lateinit var positionLine: TextView
    private lateinit var status: TextView
    private lateinit var retry: Button

    private var player: ExoPlayer? = null
    private lateinit var queue: RoomQueue
    private var token = 0            // every open() bumps it: late fetch / player callbacks of an older room are ignored
    private var lastRecoverAt = 0L   // elapsedRealtime of the last page re-fetch after a playback error (at most one per 10 s)
    private var started = false
    private var audioOnlyNow = false
    private var firstFrame = false

    private val httpFactory by lazy {
        DefaultHttpDataSource.Factory().setUserAgent("Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Safari/537.36")
            .setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000).setAllowCrossProtocolRedirects(true)
    }
    private val flvFactory by lazy { ProgressiveMediaSource.Factory(httpFactory, ExtractorsFactory { arrayOf<Extractor>(FlvExtractor()) }) }
    private val hlsFactory by lazy { HlsMediaSource.Factory(httpFactory) }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() { firstFrame = true; hideStatus() }
        override fun onVideoSizeChanged(v: VideoSize) { frame.setVideoSize((v.width * v.pixelWidthHeightRatio).toInt(), v.height) }
        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_BUFFERING -> if (firstFrame) showStatus(getString(R.string.buffering), false)
                Player.STATE_READY -> if (audioOnlyNow) showStatus(getString(R.string.audio_only), false) else hideStatus()
                Player.STATE_ENDED -> recover()
            }
        }
        override fun onPlayerError(error: PlaybackException) = recover()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val user = userFrom(intent)
        if (user == null) {
            Toast.makeText(this, R.string.no_username_shared, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java)); finish(); return
        }
        queue = RoomQueue(listOf(user) + Recents.decode(prefs().getString(KEY_RECENTS, null)), user)
        buildUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val user = userFrom(intent) ?: return
        queue.open(user)
        if (started) open(user, 0)   // when stopped, onStart opens queue.current right after this
    }

    override fun onStart() {
        super.onStart()
        started = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        queue.current?.let { open(it, 0) }
    }

    override fun onStop() {
        super.onStop()
        started = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        token++
        releasePlayer()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { swipe(+1); true }
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> { swipe(-1); true }
        else -> super.onKeyDown(keyCode, event)
    }

    // ---- navigation between rooms ----

    private fun swipe(dir: Int) {
        var n = queue.step(dir) ?: return
        var tries = 0
        while (tries++ < queue.size - 1 && isKnownNotWatchable(n)) n = queue.step(dir) ?: break
        open(n, dir)
    }

    private fun isKnownNotWatchable(name: String) = LiveFetcher.cached(name).let {
        it is LiveResult.Offline || it is LiveResult.NotFound || it is LiveResult.NeedsLogin
    }

    /** [dir] is the swipe direction (0 = opened directly): offline rooms are skipped in that direction. */
    private fun open(name: String, dir: Int, hops: Int = 0, force: Boolean = false) {
        val t = ++token
        lastRecoverAt = 0L
        firstFrame = false
        audioOnlyNow = false
        player?.stop()
        nameLine.text = "@$name"
        titleLine.text = ""
        positionLine.text = queue.position
        showStatus(getString(R.string.loading, name), false)
        LiveFetcher.fetch(name, force) { r -> if (t == token) onResult(r, name, dir, hops) }
    }

    private fun onResult(r: LiveResult, name: String, dir: Int, hops: Int) {
        when (r) {
            is LiveResult.Live -> play(r.info)
            is LiveResult.Offline, is LiveResult.NotFound, is LiveResult.NeedsLogin -> {
                if (dir != 0 && hops < queue.size - 1) {
                    val next = queue.step(dir)
                    if (next != null) { open(next, dir, hops + 1); return }
                }
                val msg = when {
                    hops > 0 -> getString(R.string.none_live)
                    r is LiveResult.NeedsLogin -> getString(R.string.needs_login, name)
                    r is LiveResult.NotFound -> getString(R.string.not_found, name)
                    else -> getString(R.string.offline, name)
                }
                if (r is LiveResult.Offline) nameLine.text = r.info.nickname
                showStatus(msg, true, name)
            }
            LiveResult.Blocked -> showStatus(getString(R.string.blocked), true, name)
            LiveResult.NetworkError -> showStatus(getString(R.string.no_connection), true, name)
            LiveResult.FormatChanged -> showStatus(getString(R.string.format_changed), true, name)
        }
    }

    private fun play(info: LiveInfo) {
        val stream = Quality.pick(info.streams, frame.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            frame.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) ?: Quality.audioOnly(info.streams)
        if (stream == null) { showStatus(getString(R.string.format_changed), true, info.username); return }
        nameLine.text = getString(R.string.name_viewers, info.nickname, Format.count(info.viewers))
        titleLine.text = info.title
        prefs().edit().putString(KEY_RECENTS, Recents.encode(Recents.push(Recents.decode(prefs().getString(KEY_RECENTS, null)), info.username))).apply()
        val p = ensurePlayer()
        val source: MediaSource = if (stream.flvUrl.isNotEmpty()) flvFactory.createMediaSource(MediaItem.fromUri(stream.flvUrl))
        else hlsFactory.createMediaSource(MediaItem.fromUri(stream.hlsUrl))
        p.setMediaSource(source)
        p.prepare()
        p.playWhenReady = true
        audioOnlyNow = stream.audioOnly
        if (audioOnlyNow) showStatus(getString(R.string.audio_only), false)
        // the next room's page is fetched now so its stream URL is ready when the user swipes (a 60 s cache, no polling)
        queue.peek(+1)?.let { if (LiveFetcher.cached(it) == null) LiveFetcher.fetch(it) }
    }

    /** Playback error or the stream ended: look at the page again (the room may have restarted), at most once per 10 s, then give up politely. */
    private fun recover() {
        val name = queue.current ?: return
        val t = token
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRecoverAt < 10_000) { showStatus(getString(R.string.stream_ended, name), true, name); return }
        lastRecoverAt = now
        LiveFetcher.fetch(name, force = true) { r ->
            if (t != token) return@fetch
            if (r is LiveResult.Live) play(r.info) else onResult(r, name, 0, 0)
        }
    }

    // ---- player ----

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(2000, 8000, 1000, 2000).build()   // small live buffers; tune on the tablet
        val p = ExoPlayer.Builder(this).setLoadControl(load).setHandleAudioBecomingNoisy(true).build()
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        p.setVideoSurfaceView(frame.surface)
        p.addListener(listener)
        player = p
        return p
    }

    private fun releasePlayer() {
        player?.let { it.removeListener(listener); it.release() }
        player = null
    }

    // ---- views (programmatic: no XML inflation cost, no AppCompat) ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        frame = VideoFrame(this)
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))

        nameLine = text(16f, true)
        titleLine = text(13f, false).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        positionLine = text(13f, false).apply { gravity = Gravity.END }
        header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            padForSystemBars(dp(12), dp(8), dp(12), dp(8))
            addView(LinearLayout(context).apply {
                addView(nameLine, LinearLayout.LayoutParams(0, -2, 1f))
                addView(positionLine, LinearLayout.LayoutParams(-2, -2))
            })
            addView(titleLine)
            setBackgroundColor(0x66000000)
        }
        root.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        status = text(16f, false).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(12), dp(24), dp(12)); visibility = View.GONE; setBackgroundColor(0x99000000.toInt()) }
        retry = Button(this).apply { setText(R.string.retry); visibility = View.GONE; setOnClickListener { queue.current?.let { open(it, 0, force = true) } } }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(status, LinearLayout.LayoutParams(-2, -2))
            addView(retry, LinearLayout.LayoutParams(-2, dp(48)))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        val minDist = dp(64)
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                header.visibility = if (header.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                if (abs(dy) < minDist || abs(dy) < abs(e2.x - e1.x) * 1.5f) return false
                swipe(if (dy < 0) +1 else -1)   // finger moves up = next
                return true
            }
        })
        root.setOnTouchListener { _, ev -> detector.onTouchEvent(ev) }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun text(sp: Float, bold: Boolean) = TextView(this).apply {
        setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setShadowLayer(4f, 0f, 1f, Color.BLACK)
    }

    private fun showStatus(msg: String, canRetry: Boolean, @Suppress("UNUSED_PARAMETER") name: String? = null) {
        status.text = msg; status.visibility = View.VISIBLE
        retry.visibility = if (canRetry) View.VISIBLE else View.GONE
    }

    private fun hideStatus() { status.visibility = View.GONE; retry.visibility = View.GONE }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        const val PREFS = "tiklive"
        const val KEY_RECENTS = "recents"
        const val EXTRA_USER = "user"

        fun userFrom(intent: Intent): String? {
            intent.getStringExtra(EXTRA_USER)?.let { return TikTokLinks.usernameFrom(it) }
            val text = when (intent.action) {
                Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                Intent.ACTION_VIEW -> intent.dataString
                else -> null
            }
            return text?.let { TikTokLinks.usernameFrom(it) }
        }
    }
}
