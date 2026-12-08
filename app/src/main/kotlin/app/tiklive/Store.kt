package app.tiklive

import android.content.Context

/** The app's whole persistent state: three small strings in one SharedPreferences file. */
class Store(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("tiklive", Context.MODE_PRIVATE)

    var recents: List<String>
        get() = Recents.decode(p.getString("recents", null))
        set(v) = p.edit().putString("recents", Recents.encode(v)).apply()

    var favorites: List<String>
        get() = Favorites.decode(p.getString("favorites", null))
        set(v) = p.edit().putString("favorites", Recents.encode(v)).apply()

    /** Last recommended lives handed over by TikLive Discover (a snapshot) and when. */
    fun feed(): List<FeedItem> = FeedItems.decode(p.getString("feed", null))
    val feedAt: Long get() = p.getLong("feedAt", 0L)
    val feedSource: String get() = p.getString("feedSource", "") ?: ""
    fun saveFeed(list: List<FeedItem>, source: String) =
        p.edit().putString("feed", FeedItems.encode(list)).putLong("feedAt", System.currentTimeMillis()).putString("feedSource", source.take(12)).apply()

    fun taste(): Taste = Taste.decode(p.getString("taste", null))
    fun saveTaste(t: Taste) = p.edit().putString("taste", t.encode()).apply()
}
