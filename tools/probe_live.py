#!/usr/bin/env python3
"""Probe TikTok LIVE the way the app does: no login, no TikTok JavaScript, standard library only.

  python3 -I tools/probe_live.py USERNAME [USERNAME ...]      status, title, viewers, qualities, stream URLs
  python3 -I tools/probe_live.py --check-stream USERNAME       also reads the first bytes of the stream (must start with b"FLV")
  python3 -I tools/probe_live.py --alive ROOM_ID [ROOM_ID ...] batch "is this room still live?" (one request)
  python3 -I tools/probe_live.py --dump USERNAME               print the key tree of SIGI_STATE (when TikTok changes the format)

Use it first whenever the app stops finding streams: it shows in seconds whether TikTok moved a field. The paths it reads
are documented in .claude/skills/tiktok-live-source/SKILL.md; keep the two (and app/.../LivePage.kt) in step.
Exit code: 0 = every username probed is live and has a stream URL, 1 = otherwise (offline, blocked, format changed).
"""
import json, re, sys, urllib.parse, urllib.request

UA = ("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
      "Chrome/140.0.0.0 Safari/537.36")
LIVE_STATUS = 2      # liveRoom.status: 2 = live now, 4 = ended / offline (an offline page still carries an OLD stream)


def get(url, limit=None):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "en-US,en;q=0.9"})
    with urllib.request.urlopen(req, timeout=20) as r:
        return r.status, (r.read(limit) if limit else r.read())


def sigi_state(html):
    m = re.search(r'<script id="SIGI_STATE"[^>]*>(.*?)</script>', html, re.S)
    return json.loads(m.group(1)) if m else None


def streams(live_room):
    """quality key -> {flv, hls, codec, resolution, bitrate}. stream_data is a JSON STRING inside the JSON."""
    raw = (((live_room or {}).get("streamData") or {}).get("pull_data") or {}).get("stream_data")
    if not raw:
        return {}
    data = (json.loads(raw) if isinstance(raw, str) else raw).get("data") or {}
    out = {}
    for q, v in data.items():
        main = (v or {}).get("main") or {}
        try:
            sdk = json.loads(main.get("sdk_params") or "{}")
        except ValueError:
            sdk = {}
        out[q] = {"flv": main.get("flv") or "", "hls": main.get("hls") or "",
                  "codec": sdk.get("VCodec", ""), "resolution": sdk.get("resolution", ""), "bitrate": sdk.get("vbitrate", 0)}
    return out


def probe(user, check_stream=False, dump=False):
    url = f"https://www.tiktok.com/@{urllib.parse.quote(user.lstrip('@'))}/live"
    try:
        code, body = get(url)
    except Exception as e:  # noqa: BLE001 - a probe reports, never crashes
        print(f"@{user}: REQUEST FAILED {e}"); return False
    html = body.decode("utf-8", "replace")
    if "Please wait" in html[:5000]:
        print(f"@{user}: HTTP {code} WAF challenge page (no data without running TikTok's script)"); return False
    st = sigi_state(html)
    if st is None:
        print(f"@{user}: HTTP {code}, {len(body)} B, NO SIGI_STATE (format changed or blocked)"); return False
    if dump:
        def tree(o, d=0):
            if d > 4: return
            if isinstance(o, dict):
                for k, v in o.items():
                    print("  " * d + f"{k}: {type(v).__name__}" + (f" = {str(v)[:60]!r}" if not isinstance(v, (dict, list)) else ""))
                    tree(v, d + 1)
            elif isinstance(o, list) and o:
                print("  " * d + f"[0] of {len(o)}"); tree(o[0], d + 1)
        tree(st); return True
    lr = (st.get("LiveRoom") or {})
    info = lr.get("liveRoomUserInfo") or {}
    u, room = info.get("user") or {}, info.get("liveRoom") or {}
    status = room.get("status")
    stats = room.get("liveRoomStats") or {}
    print(f"@{u.get('uniqueId', user)} ({u.get('nickname', '')}) roomId={u.get('roomId') or '-'} status={status} "
          f"({'LIVE' if status == LIVE_STATUS else 'not live'}) viewers={stats.get('userCount')} title={room.get('title')!r} "
          f"needLogin={lr.get('needLogin')} ageGate={lr.get('isAgeGateRoom')}")
    s = streams(room)
    for q, v in s.items():
        print(f"   {q:6} {v['codec']:5} {v['resolution']:10} {v['bitrate']:>8}  flv={'yes' if v['flv'] else 'no'}  hls={'yes' if v['hls'] else 'no'}")
    ok = status == LIVE_STATUS and any(v["flv"] or v["hls"] for v in s.values())
    if ok and check_stream:
        first = next(v["flv"] for v in s.values() if v["flv"])
        try:
            c, head = get(first, 16)
            print(f"   stream HTTP {c} first bytes {head[:3]!r} -> {'OK (FLV)' if head[:3] == b'FLV' else 'NOT FLV'}")
            ok = head[:3] == b"FLV"
        except Exception as e:  # noqa: BLE001
            print(f"   stream FAILED {e}"); ok = False
    return ok


def alive(room_ids):
    q = urllib.parse.urlencode({"aid": "1988", "room_ids": ",".join(room_ids)})
    _, body = get(f"https://webcast.tiktok.com/webcast/room/check_alive/?{q}")
    d = json.loads(body)
    for r in d.get("data") or []:
        print(f"room {r.get('room_id_str')}: {'LIVE' if r.get('alive') else 'not live'}")
    return d.get("status_code") == 0


if __name__ == "__main__":
    args = sys.argv[1:]
    if not args:
        print(__doc__); sys.exit(2)
    if args[0] == "--alive":
        sys.exit(0 if alive(args[1:]) else 1)
    check = "--check-stream" in args
    dump = "--dump" in args
    users = [a for a in args if not a.startswith("--")]
    results = [probe(u, check, dump) for u in users]
    sys.exit(0 if results and all(results) else 1)
