package app.tiklive

/** The creators the user can swipe through (vertical swipe = next / previous). Pure, unit-tested. */
class RoomQueue(names: List<String>, startAt: String? = null) {
    private val names = names.distinctBy { it.lowercase() }.toMutableList()
    private var index = startAt?.let { s -> this.names.indexOfFirst { it.equals(s, true) } }?.takeIf { it >= 0 } ?: 0

    val size: Int get() = names.size
    val current: String? get() = names.getOrNull(index)
    /** "3/12" for the overlay; empty when there is nothing to swipe to. */
    val position: String get() = if (names.size > 1) "${index + 1}/${names.size}" else ""

    /** Name [dir] (+1 next, -1 previous) steps away with wrap-around, without moving. Null when it would be the same one. */
    fun peek(dir: Int): String? {
        if (names.size < 2) return null
        return names[Math.floorMod(index + dir, names.size)]
    }

    /** Moves one step (wrapping) and returns the new current, or null when there is nowhere else to go. */
    fun step(dir: Int): String? {
        if (names.size < 2) return null
        index = Math.floorMod(index + dir, names.size)
        return names[index]
    }

    /** Adds [name] right after the current one (so the next swipe reaches it) unless it is already there; makes it current. */
    fun open(name: String) {
        val i = names.indexOfFirst { it.equals(name, true) }
        if (i >= 0) { index = i; return }
        names.add(if (names.isEmpty()) 0 else index + 1, name)
        index = if (names.size == 1) 0 else index + 1
    }
}
