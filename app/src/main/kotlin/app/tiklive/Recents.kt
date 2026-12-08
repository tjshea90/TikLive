package app.tiklive

/** Newest-first list of watched creators, kept as one newline-separated string in SharedPreferences. Pure, unit-tested. */
object Recents {
    const val MAX = 10

    fun push(list: List<String>, name: String, max: Int = MAX): List<String> =
        (listOf(name) + list.filterNot { it.equals(name, true) }).take(max)

    fun remove(list: List<String>, name: String): List<String> = list.filterNot { it.equals(name, true) }

    fun encode(list: List<String>): String = list.joinToString("\n")

    fun decode(s: String?, max: Int = MAX): List<String> =
        s.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(max).toList()
}

/** Favorites: same newline format, up to 50, newest first. */
object Favorites {
    const val MAX = 50
    fun decode(s: String?): List<String> = Recents.decode(s, MAX)
    fun has(list: List<String>, name: String) = list.any { it.equals(name, true) }
    fun toggle(list: List<String>, name: String): List<String> =
        if (has(list, name)) Recents.remove(list, name) else Recents.push(list, name, MAX)
}
