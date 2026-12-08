package app.tiklive

import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * One plain HTTPS GET per creator (the public live page), parsed by [LivePage]. At most 3 fetches at a time, no polling:
 * the app only fetches when the user opens or swipes to a room (plus one prefetch of the next room). Main-thread API.
 * A bounded LRU (64 parsed results, a few KB each) keeps the last results for [TTL_MS], so swiping back is instant and a prefetch is reused.
 */
object LiveFetcher {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    private const val TTL_MS = 60_000L
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val CACHE_SIZE = 64

    private class Entry(val at: Long, val result: LiveResult)

    private val main = Handler(Looper.getMainLooper())
    private val pool = ThreadPoolExecutor(3, 3, 10, TimeUnit.SECONDS, LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }
    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) = size > CACHE_SIZE
    }
    private val waiting = HashMap<String, MutableList<(LiveResult) -> Unit>>()

    /** Fresh cached result, if any (never a network error / block). */
    fun cached(username: String): LiveResult? =
        cache[username.lowercase()]?.takeIf { System.currentTimeMillis() - it.at < TTL_MS }?.result

    /** [callback] runs on the main thread. [force] skips the cache (used after a playback error: the URL may be stale). */
    fun fetch(username: String, force: Boolean = false, callback: ((LiveResult) -> Unit)? = null) {
        val key = username.lowercase()
        if (!force) cached(key)?.let { r -> callback?.let { c -> main.post { c(r) } }; return }
        val list = waiting[key]
        if (list != null) { callback?.let { list += it }; return }   // same room already in flight: share it
        waiting[key] = ArrayList<(LiveResult) -> Unit>().also { l -> callback?.let { l += it } }
        pool.execute {
            var r = download(username)
            if (r === LiveResult.Blocked) { try { Thread.sleep(3000) } catch (_: InterruptedException) {}; r = download(username) }
            val result = r
            main.post {
                if (result !is LiveResult.Blocked && result !is LiveResult.NetworkError && result !is LiveResult.FormatChanged) {
                    cache[key] = Entry(System.currentTimeMillis(), result)
                }
                waiting.remove(key)?.forEach { it(result) }
            }
        }
    }

    private fun download(username: String): LiveResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(TikTokLinks.livePageUrl(username)).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000; readTimeout = 20_000; instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                setRequestProperty("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
            }
            // HttpURLConnection asks for gzip and unzips by itself (the page is ~62 KB gzipped, ~230 KB plain)
            val stream = if (conn.responseCode < 400) conn.inputStream else (conn.errorStream ?: return LiveResult.NetworkError)
            val out = ByteArrayOutputStream(256 * 1024)
            val buf = ByteArray(16 * 1024)
            stream.use { while (out.size() < MAX_BYTES) { val n = it.read(buf); if (n < 0) break; out.write(buf, 0, n) } }
            LivePage.parse(out.toString("UTF-8"))
        } catch (_: IOException) {
            LiveResult.NetworkError
        } catch (_: RuntimeException) {
            LiveResult.NetworkError
        } finally {
            conn?.disconnect()
        }
    }
}
