---
name: tiktok-live-source
description: Where TikLive gets a public TikTok LIVE stream without login or TikTok's JavaScript - page URL, SIGI_STATE JSON paths, live status codes, stream qualities, batch live check, failure modes and fallbacks. Use before writing or debugging LivePage parsing, favorites refresh or stream URL handling.
---

# TikTok LIVE source (verified 2026-12-08 from the cloud container, datacenter IP)

Probe it yourself first, every time something looks wrong: `python3 -I tools/probe_live.py --check-stream USERNAME`
(`--dump USERNAME` prints the whole key tree when TikTok has moved a field). Keep this file, `tools/probe_live.py` and
the app's parser in step.

## 1. One request per creator: the live page
`GET https://www.tiktok.com/@{username}/live` with a desktop Chrome User-Agent, no cookies, no login.
- About 230 KB of HTML, about 62 KB with gzip (Android's HttpURLConnection asks for gzip and unzips by itself).
- The data is in `<script id="SIGI_STATE" type="application/json">{...}</script>` near the END of the page (about 98 %
  in), so stopping the download early saves nothing. Cut the JSON out with a regex/indexOf, parse with `org.json`.
- The other script, `__UNIVERSAL_DATA_FOR_REHYDRATION__`, has no room data on this page. The discovery page
  `tiktok.com/live` has NO rooms in its HTML (it loads them with signed script calls): no browse grid from HTML.

## 2. Paths inside SIGI_STATE
```
LiveRoom.needLogin            bool   true = this room needs a logged-in viewer -> show "needs the TikTok app", never try to log in
LiveRoom.isAgeGateRoom        bool   true = 18+ gate -> same treatment
LiveRoom.liveRoomUserInfo.user
    uniqueId (username), nickname, avatarThumb (URL), roomId (string, "" when never live), secUid, verified
LiveRoom.liveRoomUserInfo.liveRoom
    status          int     2 = LIVE NOW, 4 = ended/offline. ALWAYS check == 2: an offline page still carries the
                            LAST broadcast's title and stream URLs (seen on @tiktok, status 4, with six qualities)
    title, startTime (unix s), coverUrl, liveSubOnly (subscriber-only), liveRoomMode
    liveRoomStats.userCount (viewers now), liveRoomStats.enterCount (total joins)
    streamData.pull_data.stream_data   STRING containing JSON (parse twice):
        { "common": {...}, "data": { "<quality>": { "main": {
              "flv": "https://pull-flv-....tiktokcdn-us.com/game/stream-..._hd.flv?expire=...&sign=...",
              "hls": "https://...m3u8?..."  (often empty),
              "sdk_params": STRING containing JSON {"VCodec":"h264","resolution":"1280x720","vbitrate":1800000,...},
              "cmaf", "dash", "lls", "tsl", "tile", "rtc" (not used) } } } }
    streamData.pull_data.options.qualities   [{name:"720p", sdk_key:"hd", level:3}, ...]  (labels for the picker)
    hevcStreamData                same shape, H.265 streams: do NOT use on the tablet (H.264 is the safe hardware path)
```
Quality keys seen: `ld` 640x360 0.6 Mb/s · `sd` 960x540 0.8 · `hd` 960x540-1280x720 1.2-1.8 · `uhd` 1280x720 1.8 ·
`origin` up to 1080x1920 8.3 · `ao` = AUDIO ONLY (FLV, no video). Not every room has every key (one 24/7 room had only
`hd` + `ao`). Portrait streams are common (1080x1920). Tablet panel is 600x973: prefer the smallest stream at least as
tall as the view; never `origin` by default (8 Mb/s over a phone hotspot).

## 3. The stream
- FLV over HTTPS: starts with bytes `FLV\x01\x05` (audio+video). Media3 plays it with `ProgressiveMediaSource`
  (built-in FlvExtractor); HLS (when present) with `HlsMediaSource`. Prefer FLV (lower delay, always present).
- URL carries `expire` (about 14 days ahead) and `sign`: no cookies or headers needed. On a playback error, fetch the
  page again for a fresh URL before telling the user the stream ended (the room may simply have restarted).
- CDN host was `pull-flv-f77-sg01.tiktokcdn-us.com` (cdn77). Hosts differ by region and room.

## 4. Cheap "still live?" check for many rooms at once
`GET https://webcast.tiktok.com/webcast/room/check_alive/?aid=1988&room_ids=ID1,ID2,...`
-> `{"data":[{"alive":true,"room_id_str":"..."},...],"status_code":0}`. Unsigned, tiny. BUT a creator gets a NEW
roomId for each broadcast: `alive:false` on a stored roomId does not prove they are offline now. Use it to re-check rooms
you already know are live; use the page (section 1) to discover a new broadcast.
`GET https://webcast.tiktok.com/webcast/room/info/?aid=1988&room_id=ID` also works unsigned (status, title, user_count,
stream_url.flv_pull_url{FULL_HD1,HD1,SD1,SD2}, hls_pull_url); may answer status_code 4003110 (access restricted): then
use the page.

## 5. Known failure modes (handle every one with a plain message, never a crash)
- WAF challenge: HTML contains "Please wait" and no SIGI_STATE. Retry once after a few seconds; then say so.
  Fallback if it becomes common ON THE TABLET: a hidden WebView loads the live page, `shouldInterceptRequest` catches the
  first `.flv`/`.m3u8` URL, the WebView is destroyed at once. Costs memory for a few seconds; the tablet's WebView is old
  (about version 74), so test before relying on it.
- Some countries redirect `/live` to login (other tools call it "country blacklisted"): HTTP 302 on the page.
- needLogin / isAgeGateRoom / liveSubOnly rooms: not watchable without an account. The app never logs in.
- Format change: SIGI_STATE missing or paths moved -> run `tools/probe_live.py --dump`, update the parser + this file.
- Endpoints NOT to depend on: `www.tiktok.com/api-live/user/room/` now needs signed parameters (X-Bogus/msToken);
  other open-source tools get those from a third-party signing service (tikrec.com). Don't add such a dependency.

## 6. Not verified yet (say so in reports)
From the user's phone hotspot / the tablet; other regions; age-gated, login-only and subscriber-only rooms; how often
the WAF challenge appears from a home/mobile IP; whether `hls` URLs play better than FLV on the MT8168.

## Scope rules
Public streams only, read-only. No login, no cookies, no TikTok account features, no chat sending, no device or
identity spoofing, nothing that gets around a TikTok block or ban. Be polite: no polling; refresh only when the user asks
(or once on screen open), at most 3 page fetches at a time.
