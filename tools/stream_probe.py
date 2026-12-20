# Information only (round 13 playback check): which stream formats TikTok serves now, read from a GitHub machine,
# logged out. Prints codec labels and what the first bytes of each FLV / HLS address really are. No cookies, no keys.
import json, re, sys, urllib.request, urllib.parse, gzip, struct
UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36'
H = {'User-Agent': UA, 'Referer': 'https://www.tiktok.com/', 'Origin': 'https://www.tiktok.com'}
def get(url, n=None, hdr=None):
    req = urllib.request.Request(url, headers=dict(H, **(hdr or {})))
    try:
        r = urllib.request.urlopen(req, timeout=15)
        data = r.read(n) if n else r.read()
        if r.headers.get('Content-Encoding') == 'gzip' and not n: data = gzip.decompress(data)
        return r.status, r.headers, data
    except urllib.error.HTTPError as e:
        return e.code, e.headers, e.read(400)
    except Exception as e:
        return -1, {}, str(e).encode()
def flv_info(b):
    if len(b) < 13 or b[:3] != b'FLV': return 'not FLV: ' + repr(b[:40])
    off = struct.unpack('>I', b[5:9])[0] + 4
    out = []
    while off + 11 <= len(b) and len(out) < 6:
        t = b[off] & 0x1f; size = int.from_bytes(b[off+1:off+4], 'big')
        if off + 11 >= len(b): break
        first = b[off+11] if off + 11 < len(b) else 0
        if t == 9:
            ex = first & 0x80
            if ex: out.append('video ENHANCED fourcc=%r' % b[off+12:off+16])
            else: out.append('video codecid=%d (7=AVC, 12=HEVC)' % (first & 0x0f))
        elif t == 8: out.append('audio fmt=%d' % (first >> 4))
        elif t == 18: out.append('script')
        off += 11 + size + 4
    return ' | '.join(out)
def streams_of(holder):
    res = []
    if not isinstance(holder, dict): return res
    pull = (holder.get('live_core_sdk_data') or {}).get('pull_data') or holder.get('pull_data') or {}
    sd = pull.get('stream_data') or holder.get('stream_data')
    if isinstance(sd, str):
        try: sd = json.loads(sd)
        except Exception: sd = None
    if isinstance(sd, dict):
        for q, qo in (sd.get('data') or {}).items():
            m = (qo or {}).get('main') or qo or {}
            sdk = m.get('sdk_params')
            if isinstance(sdk, str):
                try: sdk = json.loads(sdk)
                except Exception: sdk = {}
            sdk = sdk or {}
            res.append((q, sdk.get('VCodec') or sdk.get('vcodec') or sdk.get('v_codec') or '', sdk.get('resolution', ''), m.get('flv', ''), m.get('hls', ''), sorted(m.keys())))
    for q, u in (holder.get('flv_pull_url') or {}).items(): res.append(('old:' + q, '', '', u, '', []))
    return res
def probe_room(name, room):
    print('\n=== @%s' % name)
    lr = room.get('liveRoom') or {}
    for key in ('streamData', 'hevcStreamData', 'stream_url'):
        h = lr.get(key) if key != 'stream_url' else (lr.get('stream_url') or room.get('stream_url'))
        if not h: continue
        if key == 'streamData' or key == 'hevcStreamData':
            h = h.get('pull_data', h) and h
        ss = streams_of(h)
        print(' %s: %d streams' % (key, len(ss)))
        for q, codec, res, flv, hls, keys in ss[:8]:
            line = '  %-10s codec=%-8s res=%-10s keys=%s' % (q, codec, res, ','.join(keys))
            if flv:
                st, hd, b = get(flv, 60000)
                line += '\n     FLV http %s %s : %s' % (st, (hd.get('Content-Type') if hasattr(hd, 'get') else ''), flv_info(b) if st == 200 else b[:120])
            if hls:
                st, hd, b = get(hls, 4000)
                line += '\n     HLS http %s : %s' % (st, b[:160].replace(b'\n', b' '))
            print(line)
rooms_seen = set()
def main():
    names = set()
    st, hd, html = get('https://www.tiktok.com/live')
    print('/live', st, len(html))
    for m in re.finditer(rb'"uniqueId":"([A-Za-z0-9._]{2,40})"', html): names.add(m.group(1).decode())
    for m in re.finditer(rb'"display_id":"([A-Za-z0-9._]{2,40})"', html): names.add(m.group(1).decode())
    print('names on /live:', len(names))
    for m in re.finditer(rb'"(?:roomId|room_id|id_str)":"?([0-9]{15,22})', html): rooms_seen.add(m.group(1).decode())
    print('room ids on /live:', len(rooms_seen))
    feeds = ['https://webcast.tiktok.com/webcast/feed/?aid=1988&app_name=tiktok_web&device_platform=web_pc&channel=tiktok_web&channel_id=86&content_type=0&req_from=web_live_home_page&count=20&app_language=en&browser_language=en-US&browser_platform=Win32&browser_name=Mozilla&region=US&priority_region=US&tz_name=America%2FNew_York',
             'https://webcast.tiktok.com/webcast/feed/?aid=1988&channel_id=86&count=20']
    for f in feeds:
        st, hd, b = get(f)
        print('feed', st, len(b), b[:200])
        try: j = json.loads(b)
        except Exception: continue
        for it in (j.get('data') or [])[:12]:
            d = it.get('data') if isinstance(it, dict) else None
            if not isinstance(d, dict): continue
            owner = d.get('owner') or {}
            print('\n=== feed room @%s status=%s' % (owner.get('display_id'), d.get('status')))
            for q, codec, res, flv, hls, keys in streams_of(d.get('stream_url') or {})[:8]:
                line = '  %-10s codec=%-8s res=%-10s keys=%s' % (q, codec, res, ','.join(keys))
                if flv:
                    st2, hd2, b2 = get(flv, 60000)
                    line += '\n     FLV http %s : %s' % (st2, flv_info(b2) if st2 == 200 else b2[:120])
                if hls:
                    st2, hd2, b2 = get(hls, 3000)
                    line += '\n     HLS http %s : %s' % (st2, b2[:120].replace(b'\n', b' '))
                print(line)
        break
    for rid in sorted(rooms_seen)[:6]:
        st, hd, b = get('https://webcast.tiktok.com/webcast/room/info/?aid=1988&room_id=' + rid)
        try: d = json.loads(b).get('data') or {}
        except Exception: print('room', rid, st, b[:100]); continue
        print('\n=== room/info %s @%s status=%s' % (rid, (d.get('owner') or {}).get('display_id'), d.get('status')))
        for q, codec, res, flv, hls, keys in streams_of(d.get('stream_url') or {})[:8]:
            line = '  %-10s codec=%-8s res=%-10s keys=%s' % (q, codec, res, ','.join(keys))
            if flv:
                st2, hd2, b2 = get(flv, 60000)
                line += '\n     FLV http %s : %s' % (st2, flv_info(b2) if st2 == 200 else b2[:120])
            if hls:
                st2, hd2, b2 = get(hls, 3000)
                line += '\n     HLS http %s : %s' % (st2, b2[:120].replace(b'\n', b' '))
            print(line)
    extra = sys.argv[1:]
    tried = 0
    for n in list(extra) + sorted(names):
        if tried >= 14: break
        st, hd, b = get('https://www.tiktok.com/api-live/user/room/?aid=1988&uniqueId=%s&sourceType=54' % urllib.parse.quote(n))
        try: j = json.loads(b)
        except Exception: print('@%s: not json %s' % (n, st)); continue
        d = (j.get('data') or {})
        lr = d.get('liveRoom') or {}
        status = (d.get('user') or {}).get('status')
        if status != 2: continue
        tried += 1
        probe_room(n, d)
main()
