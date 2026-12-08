package app.tiklive

/** Newest-first list of watched creators, kept as one newline-separated string in SharedPreferences. Pure, unit-tested. */
object Recents {
    const val MAX = 10

    fun push(list: List<String>, name: String, max: Int = MAX): List<String> =
        (listOf(name) + list.filterNot { it.equals(name, true) }).take(max)

    fun remove(list: List<String>, name: String): List<String> = list.filterNot { it.equals(name, true) }

    fun encode(list: List<String>): String = list.joinToString("\n")

    fun decode(s: String?): List<String> =
        s.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(MAX).toList()
}
