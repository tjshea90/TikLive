package app.tiklive

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * What the user likes, learned from the like / not-interested buttons. Pure Kotlin, no network, bounded:
 * a score per creator and a weight per word of the title + nickname (letters/digits words, and character pairs for
 * Chinese/Japanese/Korean text, which has no spaces). Every update decays the old weights a little, so taste can change.
 * Used to rank the swipe feed and the favorites list. Unit-tested.
 */
class Taste private constructor(
    private val creators: MutableMap<String, Float>,
    private val terms: MutableMap<String, Float>,
) {
    constructor() : this(HashMap(), HashMap())

    val isEmpty: Boolean get() = creators.isEmpty() && terms.isEmpty()

    fun like(name: String, text: String) = learn(name, text, +1f)
    fun dislike(name: String, text: String) = learn(name, text, -1f)
    fun reset() { creators.clear(); terms.clear() }

    /** Higher = more wanted. 0 = unknown. */
    fun score(name: String, text: String): Float {
        val c = creators[name.lowercase()] ?: 0f
        val ts = tokens(text)
        if (ts.isEmpty()) return c
        var sum = 0f
        for (t in ts) sum += terms[t] ?: 0f
        return c + sum / sqrt(ts.size.toFloat())
    }

    private fun learn(name: String, text: String, sign: Float) {
        for (m in listOf(creators, terms)) {
            val it = m.entries.iterator()
            while (it.hasNext()) { val e = it.next(); e.setValue(e.value * DECAY); if (abs(e.value) < DROP_BELOW) it.remove() }
        }
        val key = name.lowercase()
        creators[key] = ((creators[key] ?: 0f) + sign * CREATOR_STEP).coerceIn(-LIMIT, LIMIT)
        for (t in tokens(text)) terms[t] = ((terms[t] ?: 0f) + sign * TERM_STEP).coerceIn(-LIMIT, LIMIT)
        trim(creators, MAX_CREATORS); trim(terms, MAX_TERMS)
    }

    private fun trim(m: MutableMap<String, Float>, max: Int) {
        if (m.size <= max) return
        m.entries.sortedBy { abs(it.value) }.take(m.size - max).forEach { m.remove(it.key) }
    }

    fun encode(): String = buildString {
        for ((k, v) in creators) append("c\t").append(k).append('\t').append(v).append('\n')
        for ((k, v) in terms) append("t\t").append(k).append('\t').append(v).append('\n')
    }

    companion object {
        private const val DECAY = 0.98f
        private const val DROP_BELOW = 0.03f
        private const val CREATOR_STEP = 1f
        private const val TERM_STEP = 0.3f
        private const val LIMIT = 5f
        const val MAX_TERMS = 300
        const val MAX_CREATORS = 200
        // words that say nothing about taste in a live title
        private val STOP = setOf("the", "and", "live", "tiktok", "stream", "streaming", "with", "for", "you", "your", "are", "this",
            "that", "from", "come", "join", "new", "now", "today", "lets", "let", "all", "not", "have", "has", "was", "will")

        fun decode(s: String?): Taste {
            val creators = HashMap<String, Float>(); val terms = HashMap<String, Float>()
            for (line in s.orEmpty().lineSequence()) {
                val p = line.split('\t')
                if (p.size != 3) continue
                val v = p[2].toFloatOrNull() ?: continue
                when (p[0]) { "c" -> if (creators.size < MAX_CREATORS) creators[p[1]] = v; "t" -> if (terms.size < MAX_TERMS) terms[p[1]] = v }
            }
            return Taste(creators, terms)
        }

        /** Lower-case words (3+ letters/digits, not in [STOP]) and CJK character pairs; each once. */
        fun tokens(text: String): Set<String> {
            val out = LinkedHashSet<String>()
            val run = StringBuilder()
            fun flush() {
                if (run.isEmpty()) return
                val w = run.toString(); run.setLength(0)
                if (w.any { isCjk(it) }) {
                    if (w.length == 1) out += w else for (i in 0 until w.length - 1) out += w.substring(i, i + 2)
                } else if (w.length >= 3 && w !in STOP && !w.all { it.isDigit() }) out += w
            }
            for (ch in text.lowercase()) { if (Character.isLetterOrDigit(ch)) run.append(ch) else flush() }
            flush()
            return out
        }

        private fun isCjk(c: Char): Boolean = c.code in 0x3040..0x30FF || c.code in 0x3400..0x9FFF || c.code in 0xAC00..0xD7AF
    }
}
