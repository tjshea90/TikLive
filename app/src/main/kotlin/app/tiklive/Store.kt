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

    fun taste(): Taste = Taste.decode(p.getString("taste", null))
    fun saveTaste(t: Taste) = p.edit().putString("taste", t.encode()).apply()
}
