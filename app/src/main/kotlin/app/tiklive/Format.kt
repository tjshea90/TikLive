package app.tiklive

object Format {
    /** 950 -> "950", 1234 -> "1.2K", 12345 -> "12K", 1_250_000 -> "1.3M" (viewer counts in the overlay). */
    fun count(n: Int): String = when {
        n < 1000 -> n.toString()
        n < 10_000 -> "%.1fK".format(java.util.Locale.US, n / 1000.0).replace(".0K", "K")
        n < 1_000_000 -> "${n / 1000}K"
        else -> "%.1fM".format(java.util.Locale.US, n / 1_000_000.0).replace(".0M", "M")
    }
}
