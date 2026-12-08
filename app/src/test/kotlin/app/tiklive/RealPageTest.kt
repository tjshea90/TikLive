package app.tiklive

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Optional: runs the parser on real pages saved by the developer, never committed (public repo, real user data).
 *   TIKLIVE_REAL_PAGES="/path/a.html,/path/b.html" ./gradlew :app:testDebugUnitTest --tests '*RealPageTest*' -i
 * Prints one line per page; fails only when the parser throws.
 */
class RealPageTest {
    @Test fun parsesRealPagesWithoutThrowing() {
        val paths = System.getenv("TIKLIVE_REAL_PAGES").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue(paths.isNotEmpty())
        for (p in paths) {
            val r = LivePage.parse(File(p).readText())
            println("REALPAGE ${File(p).name}: ${r.javaClass.simpleName} ${(r as? LiveResult.Offline)?.info ?: (r as? LiveResult.Live)?.info ?: ""}")
            (r as? LiveResult.Live)?.let { l -> println("REALPAGE streams: " + l.info.streams.joinToString { "${it.key}:${it.width}x${it.height}@${it.bitrate}" }); println("REALPAGE pick tablet=" + Quality.pick(l.info.streams, 600, 973)?.key + " phone=" + Quality.pick(l.info.streams, 1080, 2400)?.key + " ao=" + Quality.audioOnly(l.info.streams)?.key) }
        }
    }
}
