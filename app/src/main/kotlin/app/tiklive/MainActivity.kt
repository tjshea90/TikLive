package app.tiklive

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.net.Uri
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Date

/**
 * Start screen: type/paste a username or link, search your own lists, see which favorites are live (one refresh on open,
 * then only on the Refresh button: no polling), and start the swipe feed over the live ones, best first (see [Taste]).
 * Plain platform Views (no AppCompat / Compose on the 2 GB Go tablet).
 */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var input: EditText
    private lateinit var error: TextView
    private lateinit var searchBox: LinearLayout
    private lateinit var feedBtn: Button
    private lateinit var recBox: LinearLayout
    private lateinit var favBox: LinearLayout
    private lateinit var updated: TextView
    private lateinit var recentsBox: LinearLayout

    private val status = HashMap<String, LiveResult>()     // creator (lower case) -> last check; at most favorites + recents
    private val pending = HashSet<String>()                // favorites being checked right now
    private var lastRefresh = 0L                           // elapsedRealtime of the last refresh start
    private var lastRefreshClock = 0L                      // wall clock, only for the "Updated 14:03" label
    private val handler = Handler(Looper.getMainLooper())
    private var renderQueued = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(getString(R.string.app_name), 28f, Color.WHITE, true))
        col.addView(label(getString(R.string.tagline), 14f, 0xFFB0B0B8.toInt(), false), lp(top = 4))

        col.addView(LinearLayout(this).apply {
            addView(Button(context).apply { setText(R.string.for_you); setOnClickListener { openDiscover(TIKTOK_LIVE, "foryou") } }, LinearLayout.LayoutParams(0, dp(56), 1f))
            addView(Button(context).apply { setText(R.string.following_live); setOnClickListener { openDiscover(TIKTOK_LIVE + "/following", "following") } }, LinearLayout.LayoutParams(0, dp(56), 1f))
        }, lp(top = 20))
        col.addView(label(getString(R.string.sign_in), 14f, 0xFF25F4EE.toInt(), false).apply {
            minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; isClickable = true
            setOnClickListener { openDiscover(TIKTOK_LOGIN, "login") }
        })

        input = EditText(this).apply {
            hint = getString(R.string.input_hint)
            setHintTextColor(0xFF808088.toInt()); setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            setOnEditorActionListener { _, _, _ -> watchTyped(); true }
        }
        col.addView(input, lp(top = 12))
        error = label("", 14f, 0xFFFF6B81.toInt(), false).apply { visibility = View.GONE }
        col.addView(error)
        col.addView(LinearLayout(this).apply {
            addView(Button(context).apply { setText(R.string.watch); setOnClickListener { watchTyped() } }, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(Button(context).apply { setText(R.string.search); setOnClickListener { searchTyped() } }, LinearLayout.LayoutParams(0, dp(52), 1f))
        }, lp(top = 4))
        searchBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        col.addView(searchBox, lp(top = 8))

        feedBtn = Button(this).apply { setText(R.string.swipe_live); setOnClickListener { startFeed() } }
        col.addView(feedBtn, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(16) })

        col.addView(label(getString(R.string.recommended), 14f, 0xFFB0B0B8.toInt(), true), lp(top = 20))
        recBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(recBox)

        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(getString(R.string.favorites), 14f, 0xFFB0B0B8.toInt(), true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context).apply { setText(R.string.refresh); setOnClickListener { refresh() } }, LinearLayout.LayoutParams(-2, dp(44)))
        }, lp(top = 20))
        favBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(favBox)
        updated = label("", 12f, 0xFF808088.toInt(), false)
        col.addView(updated, lp(top = 4))

        col.addView(label(getString(R.string.recent), 14f, 0xFFB0B0B8.toInt(), true), lp(top = 24))
        recentsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(recentsBox)
        col.addView(label(getString(R.string.taste_reset), 14f, 0xFF808088.toInt(), false).apply {
            minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; isClickable = true
            setOnClickListener { store.saveTaste(Taste()); Toast.makeText(context, R.string.taste_reset_done, Toast.LENGTH_SHORT).show() }
        }, lp(top = 16))
        col.addView(label(getString(R.string.device_check), 14f, 0xFF808088.toInt(), false).apply {
            minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; isClickable = true
            setOnClickListener { showDeviceCheck() }
        })

        val scroll = ScrollView(this).apply { isFillViewport = true; addView(col) }
        col.padForSystemBars(dp(20), dp(20), dp(20), dp(20))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        render()
        // one refresh when the screen opens (not on every return from the player within 2 minutes), then only the button
        if (store.favorites.isNotEmpty() && (lastRefresh == 0L || SystemClock.elapsedRealtime() - lastRefresh > 120_000)) refresh()
    }

    // ---- actions ----

    private fun watchTyped() {
        val user = TikTokLinks.usernameFrom(input.text.toString())
        if (user == null) { error.text = getString(R.string.bad_input); error.visibility = View.VISIBLE; return }
        error.visibility = View.GONE
        watch(user)
    }

    private fun watch(user: String, queue: List<String> = emptyList()) {
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_USER, user)
            .apply { if (queue.isNotEmpty()) putExtra(PlayerActivity.EXTRA_QUEUE, queue.toTypedArray()) })
    }

    /** Local keyword search over favorites + recents (name, nickname, title as last seen); first row opens the typed name. */
    private fun searchTyped() {
        val q = input.text.toString().trim()
        error.visibility = View.GONE
        searchBox.removeAllViews()
        if (q.isEmpty()) { searchBox.visibility = View.GONE; return }
        searchBox.visibility = View.VISIBLE
        searchBox.addView(row(getString(R.string.search_tiktok, q), getString(R.string.search_tiktok_sub), true) { openDiscover(TIKTOK_SEARCH + Uri.encode(q), "search") })
        searchBox.addView(label(getString(R.string.matches), 14f, 0xFFB0B0B8.toInt(), true), lp(top = 8))
        TikTokLinks.usernameFrom(q)?.let { u -> searchBox.addView(row("@$u", getString(R.string.open_user, u), true) { watch(u) }) }
        val hits = FeedRank.search(q, candidates()).filter { c -> TikTokLinks.usernameFrom(q)?.equals(c.name, true) != true }
        for (c in hits) searchBox.addView(candidateRow(c) { watch(c.name, hits.map { it.name }) })
        if (hits.isEmpty() && TikTokLinks.usernameFrom(q) == null) searchBox.addView(label(getString(R.string.no_matches), 14f, 0xFF808088.toInt(), false))
    }

    /** The swipe feed: live creators of your lists, best first; before any refresh, all of them in taste order. */
    private fun startFeed() {
        val ranked = FeedRank.rank(candidates(), store.taste())
        val live = ranked.filter { it.live }
        val names = (if (live.isNotEmpty()) live else ranked).map { it.name }
        if (names.isEmpty()) return
        if (live.isEmpty() && status.isNotEmpty()) Toast.makeText(this, R.string.nobody_live, Toast.LENGTH_SHORT).show()
        watch(names.first(), names)
    }

    private fun refresh() {
        val favs = store.favorites
        lastRefresh = SystemClock.elapsedRealtime(); lastRefreshClock = System.currentTimeMillis()
        pending.clear(); pending.addAll(favs.map { it.lowercase() })
        render()
        for (name in favs) {
            LiveFetcher.fetch(name, force = true) { r ->
                if (isDestroyed) return@fetch
                status[name.lowercase()] = r; pending.remove(name.lowercase()); scheduleRender()
            }
        }
    }

    /** TikTok's own live pages (browse, search) need a modern engine: they run in the optional TikLive Discover app (GeckoView). */
    private fun openDiscover(url: String, mode: String) {
        try {
            startActivity(Intent(DISCOVER_ACTION).setPackage(DISCOVER_PKG).putExtra("url", url).putExtra("mode", mode))
        } catch (_: ActivityNotFoundException) {
            AlertDialog.Builder(this).setTitle(R.string.discover_needed_title).setMessage(R.string.discover_needed)
                .setPositiveButton(R.string.download) { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DISCOVER_DOWNLOAD))) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    private fun showDeviceCheck() {
        val tv = TextView(this).apply {
            text = DeviceInfo.report(this@MainActivity); setTextIsSelectable(true); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        android.app.AlertDialog.Builder(this).setTitle(R.string.device_check).setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton(android.R.string.ok, null).show()
    }

    // ---- views ----

    private fun scheduleRender() {
        if (renderQueued) return
        renderQueued = true
        handler.postDelayed({ renderQueued = false; if (!isDestroyed) render() }, 150)   // many results arrive in a burst: draw once
    }

    private fun candidates(): List<Candidate> =
        (store.favorites + store.recents).distinctBy { it.lowercase() }.map { n ->
            when (val r = status[n.lowercase()]) {
                is LiveResult.Live -> Candidate(n, r.info.nickname, r.info.title, r.info.viewers, true)
                is LiveResult.Offline -> Candidate(n, r.info.nickname)
                is LiveResult.NeedsLogin -> Candidate(n, r.info.nickname)
                else -> Candidate(n)
            }
        }

    private fun render() {
        val favs = store.favorites
        val all = candidates()
        feedBtn.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE

        renderRecommended()

        favBox.removeAllViews()
        if (favs.isEmpty()) favBox.addView(label(getString(R.string.favorites_empty), 15f, 0xFF808088.toInt(), false))
        val byName = all.associateBy { it.name.lowercase() }
        val ranked = FeedRank.rank(favs.mapNotNull { byName[it.lowercase()] }, store.taste())
        val liveNames = ranked.filter { it.live }.map { it.name }
        for (c in ranked) {
            favBox.addView(candidateRow(c, onLong = {
                store.favorites = Favorites.toggle(store.favorites, c.name)
                Toast.makeText(this, R.string.removed_favorite, Toast.LENGTH_SHORT).show(); render()
            }) { watch(c.name, if (c.live) liveNames else listOf(c.name)) })
        }
        updated.text = if (lastRefreshClock == 0L || favs.isEmpty()) "" else
            getString(R.string.updated, DateFormat.getTimeFormat(this).format(Date(lastRefreshClock)))

        recentsBox.removeAllViews()
        val recents = store.recents
        if (recents.isEmpty()) recentsBox.addView(label(getString(R.string.recent_empty), 15f, 0xFF808088.toInt(), false))
        for (name in recents) {
            recentsBox.addView(row("@$name", null, true, onLong = { store.recents = Recents.remove(store.recents, name); render() }) { watch(name) })
        }
        if (recents.isNotEmpty()) recentsBox.addView(label(getString(R.string.recent_hint), 12f, 0xFF808088.toInt(), false), lp(top = 4))
    }

    /** The lives TikLive Discover read from the user's For You / Following page last time, best taste first. A snapshot: some may have ended. */
    private fun renderRecommended() {
        recBox.removeAllViews()
        val feed = store.feed()
        if (feed.isEmpty()) { recBox.addView(label(getString(R.string.recommended_empty), 15f, 0xFF808088.toInt(), false)); return }
        val ranked = FeedRank.rank(feed.map { Candidate(it.user, "", it.title, it.viewers, true) }, store.taste())
        val names = ranked.map { it.name }
        for (c in ranked.take(25)) {
            val sub = getString(R.string.viewers_row, Format.count(c.viewers)) + if (c.title.isNotEmpty()) " · ${c.title}" else ""
            recBox.addView(row("@${c.name}", sub, true) { watch(c.name, names) })
        }
        recBox.addView(label(getString(R.string.recommended_as_of, DateFormat.getTimeFormat(this).format(Date(store.feedAt))), 12f, 0xFF808088.toInt(), false), lp(top = 4))
    }

    /** A favorites/search row with its live status. */
    private fun candidateRow(c: Candidate, onLong: (() -> Unit)? = null, onClick: () -> Unit): View {
        val key = c.name.lowercase()
        val r = status[key]
        val title = if (c.nickname.isNotEmpty()) c.nickname else "@${c.name}"
        val sub = when {
            c.live -> getString(R.string.viewers_row, Format.count(c.viewers)) + if (c.title.isNotEmpty()) " · ${c.title}" else ""
            key in pending -> getString(R.string.checking)
            r is LiveResult.Offline -> getString(R.string.status_offline)
            r is LiveResult.NeedsLogin -> getString(R.string.status_needs_login)
            r is LiveResult.NotFound -> getString(R.string.status_not_found)
            r != null -> getString(R.string.status_failed)
            else -> null
        }
        return row(title, sub, c.live || r == null, onLong, onClick)
    }

    private fun row(title: String, sub: String?, bright: Boolean, onLong: (() -> Unit)? = null, onClick: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; minimumHeight = dp(52); gravity = Gravity.CENTER_VERTICAL
            isClickable = true; setOnClickListener { onClick() }
            onLong?.let { f -> setOnLongClickListener { f(); true } }
            addView(label(title, 18f, if (bright) Color.WHITE else 0xFF808088.toInt(), false).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            if (sub != null) addView(label(sub, 13f, 0xFFB0B0B8.toInt(), false).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun label(text: String, sp: Float, color: Int, bold: Boolean) = TextView(this).apply {
        this.text = text; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private companion object {
        const val DISCOVER_PKG = "io.github.tjshea90.tiklive.discover"
        const val DISCOVER_ACTION = "io.github.tjshea90.tiklive.action.DISCOVER"
        const val DISCOVER_DOWNLOAD = "https://github.com/tjshea90/TikLive/releases/tag/m4c-discover-feed"
        const val TIKTOK_LIVE = "https://www.tiktok.com/live"
        const val TIKTOK_LOGIN = "https://www.tiktok.com/login"
        const val TIKTOK_SEARCH = "https://www.tiktok.com/search/live?q="
    }
}
