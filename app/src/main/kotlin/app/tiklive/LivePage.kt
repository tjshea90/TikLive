package app.tiklive

import org.json.JSONException
import org.json.JSONObject

/** One playable quality of a live room. [key] is TikTok's quality key (ld, sd, hd, uhd, origin, ao = audio only). */
data class Stream(
    val key: String, val flvUrl: String, val hlsUrl: String, val codec: String,
    val width: Int, val height: Int, val bitrate: Int,
) {
    val audioOnly: Boolean get() = key == "ao"
    val playable: Boolean get() = flvUrl.isNotEmpty() || hlsUrl.isNotEmpty()
}

data class LiveInfo(
    val username: String, val nickname: String, val roomId: String, val title: String,
    val viewers: Int, val startTime: Long, val streams: List<Stream>,
)

sealed interface LiveResult {
    data class Live(val info: LiveInfo) : LiveResult
    /** Not live now. TikTok keeps the LAST broadcast's streams on such a page: [info].streams is always empty here. */
    data class Offline(val info: LiveInfo) : LiveResult
    /** Needs a TikTok account (login-only, 18+ gate, subscriber-only). */
    data class NeedsLogin(val info: LiveInfo) : LiveResult
    /** The page has no such creator. */
    data object NotFound : LiveResult
    /** TikTok's "Please wait" challenge page. */
    data object Blocked : LiveResult
    /** No SIGI_STATE or the paths moved: run tools/probe_live.py --dump and update this parser + the tiktok-live-source skill. */
    data object FormatChanged : LiveResult
    /** Set by the fetcher, never by [LivePage.parse]. */
    data object NetworkError : LiveResult
}

/**
 * Pure Kotlin + org.json, unit-tested on fixtures. Reads the SIGI_STATE JSON of https://www.tiktok.com/@name/live
 * (paths documented in .claude/skills/tiktok-live-source/SKILL.md).
 */
object LivePage {
    private const val STATUS_LIVE = 2

    fun parse(html: String): LiveResult {
        val json = sigiJson(html)
            ?: return if (html.take(8000).contains("Please wait", ignoreCase = true)) LiveResult.Blocked else LiveResult.FormatChanged
        val root = try { JSONObject(json) } catch (_: JSONException) { return LiveResult.FormatChanged }
        val liveRoom = root.optJSONObject("LiveRoom")
            ?: return if (root.has("CurrentRoom")) LiveResult.NotFound else LiveResult.FormatChanged
        val ui = liveRoom.optJSONObject("liveRoomUserInfo") ?: return LiveResult.NotFound
        val user = ui.optJSONObject("user") ?: return LiveResult.NotFound
        val username = str(user, "uniqueId")
        if (username.isEmpty()) return LiveResult.NotFound
        val room = ui.optJSONObject("liveRoom") ?: return LiveResult.FormatChanged

        fun info(streams: List<Stream>) = LiveInfo(
            username = username,
            nickname = str(user, "nickname").ifEmpty { username },
            roomId = str(user, "roomId"),
            title = str(room, "title"),
            viewers = room.optJSONObject("liveRoomStats")?.optInt("userCount", 0) ?: 0,
            startTime = room.optLong("startTime", 0L),
            streams = streams,
        )

        // status 4 (ended) pages still carry the old streams: never read them
        if (room.optInt("status", 0) != STATUS_LIVE) return LiveResult.Offline(info(emptyList()))
        if (liveRoom.optBoolean("needLogin") || liveRoom.optBoolean("isAgeGateRoom") || room.optInt("liveSubOnly", 0) != 0) {
            return LiveResult.NeedsLogin(info(emptyList()))
        }
        val streams = streams(room)
        return if (streams.none { it.playable }) LiveResult.FormatChanged else LiveResult.Live(info(streams))
    }

    private fun sigiJson(html: String): String? {
        val tag = html.indexOf("id=\"SIGI_STATE\"")
        if (tag < 0) return null
        val start = html.indexOf('>', tag) + 1
        val end = html.indexOf("</script>", start)
        return if (start <= 0 || end < 0) null else html.substring(start, end)
    }

    /** `stream_data` and every `sdk_params` are JSON STRINGS inside the JSON (parse twice). Non-h264 video is dropped. */
    private fun streams(room: JSONObject): List<Stream> {
        val pull = room.optJSONObject("streamData")?.optJSONObject("pull_data") ?: return emptyList()
        val raw = pull.opt("stream_data")
        val sd = try {
            when (raw) { is JSONObject -> raw; is String -> JSONObject(raw); else -> return emptyList() }
        } catch (_: JSONException) { return emptyList() }
        val data = sd.optJSONObject("data") ?: return emptyList()
        val out = ArrayList<Stream>(data.length())
        for (key in data.keys()) {
            val main = data.optJSONObject(key)?.optJSONObject("main") ?: continue
            val sdk = try { JSONObject(str(main, "sdk_params").ifEmpty { "{}" }) } catch (_: JSONException) { JSONObject() }
            val codec = str(sdk, "VCodec")
            if (key != "ao" && codec.isNotEmpty() && !codec.equals("h264", ignoreCase = true)) continue
            val dims = str(sdk, "resolution").split('x')
            val s = Stream(
                key = key, flvUrl = https(str(main, "flv")), hlsUrl = https(str(main, "hls")), codec = codec,
                width = dims.getOrNull(0)?.toIntOrNull() ?: 0, height = dims.getOrNull(1)?.toIntOrNull() ?: 0,
                bitrate = sdk.optInt("vbitrate", 0),
            )
            if (s.playable) out += s
        }
        return out
    }

    private fun https(url: String) = if (url.startsWith("http://")) "https://" + url.substring(7) else url

    /** optString that turns JSON null / missing into "" (Android's org.json returns "null" for JSON null). */
    private fun str(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key, "")
}
