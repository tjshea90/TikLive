package app.tiklive

import kotlin.math.min

/** Which stream to play. Pure, unit-tested. Never picks `origin` (8 Mb/s over a phone hotspot) unless nothing else exists. */
object Quality {
    private const val FALLBACK_MAX_BITRATE = 1_500_000
    private const val UNKNOWN_SIZE_MIN_BITRATE = 800_000
    /** 540x960 in a 600x973 view is 1.01x: not worth a bigger stream. */
    private const val MAX_UPSCALE = 1.15f

    /** Smallest video stream that is not upscaled in a [viewW] x [viewH] view; if none, the best non-origin; else origin. */
    fun pick(streams: List<Stream>, viewW: Int, viewH: Int): Stream? {
        val video = streams.filter { !it.audioOnly && it.playable }
        if (video.isEmpty()) return null
        val normal = video.filter { it.key != "origin" }.ifEmpty { return video.maxByOrNull { it.bitrate } }
        val enough = normal.filter { sufficient(it, viewW, viewH) }.minByOrNull { cost(it) }
        if (enough != null) return enough
        val modest = normal.filter { it.bitrate in 1..FALLBACK_MAX_BITRATE }.maxByOrNull { cost(it) }
        return modest ?: normal.maxByOrNull { cost(it) }
    }

    fun audioOnly(streams: List<Stream>): Stream? = streams.firstOrNull { it.audioOnly && it.playable }

    /** True when fitting the video into the view would scale it up by at most ~1.15x. */
    private fun sufficient(s: Stream, viewW: Int, viewH: Int): Boolean {
        if (s.width <= 0 || s.height <= 0 || viewW <= 0 || viewH <= 0) return s.bitrate >= UNKNOWN_SIZE_MIN_BITRATE
        return min(viewW.toFloat() / s.width, viewH.toFloat() / s.height) <= MAX_UPSCALE
    }

    private fun cost(s: Stream): Long = if (s.bitrate > 0) s.bitrate.toLong() else s.width.toLong() * s.height
}
