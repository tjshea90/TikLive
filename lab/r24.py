"""Round 24 lab: the phone helper on an emulator with made-up pages (no network at all); this script plays the tablet."""
import json, os, re, socket, struct, subprocess, sys, time, urllib.parse, urllib.request, uuid
PKG, KEY, PORT = 'com.tj.tiklive', '1ab' * 10 + '1a', 8833
os.makedirs('shots', exist_ok=True)
bad = []
def sh(*a, t=60):
    r = subprocess.run(['adb', *a], capture_output=True, timeout=t); return r.stdout.decode('utf8', 'replace')
def get(path, t=70, key=KEY):
    q = urllib.request.Request('http://127.0.0.1:%d%s' % (PORT, path), headers={'X-TL-Key': key} if key else {})
    with urllib.request.urlopen(q, timeout=t) as r: b = r.read().decode('utf8', 'replace')
    return json.loads(b) if b.startswith('{') else b
def ok(name, cond, more=''):
    print(('PASS ' if cond else 'FAIL ') + name + (' ' + str(more) if more != '' else ''), flush=True)
    if not cond: bad.append(name)
def picture(n, b):
    """A small copy in the log, between marks (the artifacts cannot be fetched from where this is read)."""
    try:
        import base64, io
        from PIL import Image
        i = Image.open(io.BytesIO(b)).convert('RGB'); i.thumbnail((560, 900)); o = io.BytesIO(); i.save(o, 'JPEG', quality=55)
        print('PICTURE %s %s' % (n, base64.b64encode(o.getvalue()).decode()), flush=True)
    except Exception as e: print('no picture', n, e)
def shot(n):
    b = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True, timeout=60).stdout
    open('shots/%s.png' % n, 'wb').write(b); picture(n, b)
def mode(m): get('/lab?mode=' + urllib.parse.quote(m)); time.sleep(.3)
def lab(): return get('/lab')
def opened(m, u='carla', wait=20):
    mode(m); end = time.time() + wait
    while time.time() < end:
        get('/chat?u=%s&since=0' % u); time.sleep(1); l = lab()
        if l.get('page', {}).get('mode') == m and not l['state'].startswith('loading'): return l
    return lab()

def setup():
    sh('root'); time.sleep(4); sh('wait-for-device')
    print('api', sh('shell', 'getprop', 'ro.build.version.sdk').strip(), 'webview', re.findall(r'versionName=\S+', sh('shell', 'dumpsys package com.google.android.webview | grep versionName') + sh('shell', 'dumpsys package com.android.webview | grep versionName'))[:1])
    sh('shell', 'svc wifi disable; svc data disable; settings put global airplane_mode_on 1')
    sh('shell', "echo '_ --disable-web-security' > /data/local/tmp/webview-command-line; chmod 644 /data/local/tmp/webview-command-line")
    size, dens = os.environ.get('SIZE', '1080x2340'), os.environ.get('DENS', '450')
    sh('shell', 'wm size %s; wm density %s' % (size, dens))
    print(sh('install', '-r', '-g', 'app.apk', t=200).strip())
    sh('shell', 'dumpsys deviceidle whitelist +' + PKG); sh('shell', 'settings put secure immersive_mode_confirmations confirmed')
    prefs = {'mode': 'phone', 'lockedKey': KEY, 'tabletKey': KEY, 'phone': '127.0.0.1:8833'}
    flags = {'helper': True, 'sendChat': True, 'showChat': True, 'closeHintShown': True, 'lockOffered': True}
    x = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n" + ''.join('<string name="%s">%s</string>\n' % i for i in prefs.items()) + ''.join('<boolean name="%s" value="%s" />\n' % (k, str(v).lower()) for k, v in flags.items()) + '</map>\n'
    open('p.xml', 'w').write(x); sh('push', 'p.xml', '/data/local/tmp/p.xml')
    d = '/data/data/%s' % PKG
    print(sh('shell', 'u=$(stat -c %%u %s); mkdir -p %s/shared_prefs; cp /data/local/tmp/p.xml %s/shared_prefs/tiklive.xml; chown -R $u:$u %s/shared_prefs; chmod 771 %s/shared_prefs; chmod 660 %s/shared_prefs/tiklive.xml; restorecon -R %s; ls -l %s/shared_prefs' % ((d,) * 8)))
    sh('forward', 'tcp:%d' % PORT, 'tcp:%d' % PORT)
    sh('shell', 'am start -W -n %s/.MainActivity' % PKG)
    for _ in range(30):
        try: p = get('/ping', 5); break
        except Exception as e: time.sleep(2); p = str(e)
    print('ping', p); get('/wake?p=0')

def say(text, nonce=None):
    t = time.time(); r = get('/say?u=carla&r=7400&text=%s&n=%s' % (urllib.parse.quote(text), nonce or uuid.uuid4()))
    r['s'] = round(time.time() - t, 1); return r

def chat():
    def one(m, text, want, posts, extra=None):
        opened(m); r = say(text); time.sleep(.5); l = lab(); p = l.get('page', {})
        res = r.get('result', r.get('error', ''))
        good = res.split(':')[0] == want and len(l['posts']) == posts and (extra is None or extra(r, l, p))
        ok('chat %-22s' % m, good, 'result %s seen %s posts %d in %ss; keys %s clicks %s box %r | %s' % (res, r.get('seen'), len(l['posts']), r['s'], p.get('keys'), p.get('clicks'), p.get('box'), r.get('note', '')[:110]))
        return r, l
    r, l = one('enter,ok', 'hello from the tablet 1', 'sent', 1, lambda r, l, p: r['seen'] and p['keys'] == [True] and not p['clicks'])
    ok('  the words arrived', l['posts'] and 'content=hello%20from%20the%20tablet%201&' in l['posts'][0], l['posts'][:1])
    one('button,ok', 'second 👋 & more', 'sent', 1, lambda r, l, p: p['clicks'] == [True])
    one('dead,ok', 'third', 'sent', 1, lambda r, l, p: p['box'] == '' and l['posts'][0].startswith('https://webcast.us.tiktok.com/webcast/room/chat/?'))
    one('enter,refuse', 'fourth', 'rejected', 1, lambda r, l, p: 'too fast' in r['note'])
    one('enter,empty', 'fifth', 'no-word', 1)
    one('enter,slow,ok', 'sixth', 'sent', 1)
    one('enter,ok,late', 'seventh', 'sent', 1)
    one('enter,ok,narrow', 'eighth', 'sent', 1)
    one('closed,refuse', 'ninth', 'rejected', 1)
    one('nobox,ok', 'tenth', 'not-signed-in', 0)
    one('enter,ok,silent', 'eleventh', 'sent', 1, lambda r, l, p: not r['seen'])
    one('enter,checkonsend', 'twelfth', 'check-after', 1, lambda r, l, p: l['wanted'] != 0)
    one('dead,ok,checkonkey', 'twelfth and a half', 'check', 0, lambda r, l, p: l['wanted'] != 0)
    opened('enter,ok,check'); time.sleep(2); r = say('thirteenth'); l = lab()
    ok('chat with a check on the page', r.get('result') == 'check' and not l['posts'], '%s %s posts %d' % (r, l['wanted'], len(l['posts'])))
    opened('enter,ok'); n = str(uuid.uuid4()); a = say('same press', n); b = say('same press', n); l = lab()
    ok('one press twice posts once', a['result'] == 'sent' and b['result'] == 'sent' and len(l['posts']) == 1, len(l['posts']))

class View:
    """The tablet's end of /check."""
    def __init__(s):
        s.k = socket.create_connection(('127.0.0.1', PORT), 10); s.k.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1); s.k.settimeout(20)
        s.k.sendall(('GET /check HTTP/1.1\r\nHost: x\r\nX-TL-Key: %s\r\n\r\n' % KEY).encode()); s.f = s.k.makefile('rb'); s.head = b''
        while not s.head.endswith(b'\r\n\r\n'):
            c = s.f.read(1)
            if not c: break
            s.head += c
        s.pics, s.words, s.place, s.size, s.times, s.over = [], [], 0, None, [], None
    def send(s, kind, body): s.k.sendall(kind + struct.pack('>i', len(body)) + body)
    def msg(s):
        h = s.f.read(5)
        if len(h) < 5: s.over = s.over or 'closed'; return None
        k, n = h[:1], struct.unpack('>i', h[1:])[0]; b = s.f.read(n)
        if k == b'S':
            w = b.decode(); s.words.append(w)
            if w not in ('loading', 'check'): s.over = w
        else:
            q, s.place, w, hh = struct.unpack('>iiii', b[:16]); s.size = (w, hh); s.pics.append(b[16:]); s.times.append(time.time()); s.send(b'A', struct.pack('>i', q))
        return k
    def until(s, f, t=30):
        end = time.time() + t; s.k.settimeout(1)
        while not f() and not s.over and time.time() < end:
            try: s.msg()
            except (socket.timeout, TimeoutError): s.f = s.k.makefile('rb')
        s.k.settimeout(20); return f()
    def finger(s, pts): s.send(b'T', struct.pack('>i', s.place) + b''.join(struct.pack('>biff', *p) for p in pts))
    def drag(s, x0, x1, y, ms=900, step=12):
        """A drag as a finger on a screen gives it: a point every 12 ms, sent when it happens."""
        import threading
        t0 = time.time()
        def go():
            s.finger([(0, 0, x0, y)]); n = ms // step
            for i in range(1, n + 1):
                time.sleep(max(0, t0 + i * step / 1000 - time.time())); q = i / n; q = q * q * (3 - 2 * q)
                s.finger([(2, i * step, x0 + (x1 - x0) * q, y + .004 * q)])
            time.sleep(.2); s.finger([(1, ms + 200, x1, y + .004)])
        w = threading.Thread(target=go); w.start(); n0 = len(s.pics)
        s.until(lambda: not w.is_alive(), ms / 1000 + 3); w.join(); return len(s.pics) - n0
    def close(s): s.f.close(); s.k.close()

def spots():
    """Where the slider's handle is in the picture (0..1), and where it has to go."""
    l = lab(); b, p = l['box'], l['page']; k = p['k']
    x, y = k[0] + k[2] / 2, k[1] + k[3] / 2
    return (x - b['x']) / b['w'], (x + p['target'] - b['x']) / b['w'], (y - b['y']) / b['h'], l

def check(name, m, off=False, reopen=False):
    l = opened(m); end = time.time() + 15
    while not l['check'] and time.time() < end: time.sleep(.5); l = lab()
    ok(name + ': the phone knows of the check', l['check'] and l['wanted'] and l['pause'], [l['check'], l['wanted'], l['pause'], l['state']])
    w = get('/wait?since=2000000000&ck=0'); ok(name + ': the tablet is told at once', w.get('chk') == l['wanted'], w)
    if reopen:
        # Another request took the page since: the pause still runs, so the notice stands, and opening it loads that page again.
        get('/lab?mode=' + m); return
    if off: sh('shell', 'input keyevent 223'); time.sleep(3); print('  screen:', sh('shell', 'dumpsys power | grep mWakefulness=').strip())
    v = View(); ok(name + ': the view opens', b'tiklive-check' in v.head, v.head[:60])
    t0 = time.time(); got = v.until(lambda: len(v.pics) >= 1, 20)
    ok(name + ': the picture comes', got, '%s after %.1fs, %s, %d KB, words %s' % (len(v.pics), time.time() - t0, v.size, len(v.pics[0]) // 1024 if v.pics else 0, v.words))
    if not got: v.close(); return None
    v.until(lambda: lab()['page']['img'] == 2, 8); time.sleep(.5); v.until(lambda: False, 1.2)
    open('shots/%s-1.jpg' % name, 'wb').write(v.pics[-1])
    busy = get('/feed?from=0&n=8'); ok(name + ': nothing else gets the page', 'check on your tablet' in busy.get('error', ''), busy.get('error'))
    x0, x1, y, l = spots(); print('  box', l['box'], 'handle', l['page']['k'], 'target', l['page']['target'], 'page', l['page']['w'], 'x', l['page']['h'], l['page']['vis'], 'focus', l['page']['focus'])
    n = v.drag(x0, x1 + .12, y, 500); open('shots/%s-2.jpg' % name, 'wb').write(v.pics[-1]); time.sleep(.6); l2 = lab()['page']
    ok(name + ': a wrong try stays wrong', l2['wrong'] == 1 and l2['solved'] == 0, [l2['wrong'], l2['solved'], n])
    time.sleep(.3); v.until(lambda: False, 1); x0, x1, y, l = spots(); n = v.drag(x0, x1, y, 1000); d = None
    v.until(lambda: v.over, 12); l3 = lab(); d = (l3.get('page', {}).get('drags') or [{}])[-1]; pts = d.get('pts', [])
    ok(name + ': solved by the finger', l3['page']['solved'] >= 1 and v.over == 'gone', '%s, %d pictures while dragging, drag %s ms %s moves end %s target %s kind %s' % (v.over, n, d.get('ms'), d.get('n'), d.get('end'), l['page']['target'], d.get('kind')))
    ok(name + ': every event is real, in order, with the finger\'s own times', all(e[1] for e in l3['page']['ev']) and all(a[0] <= b[0] for a, b in zip(pts, pts[1:])) and 1100 <= d.get('ms', 0) <= 1400, pts[:3] + pts[-2:])
    ok(name + ': TikLive goes on', not l3['check'] and not l3['wanted'] and not l3['pause'], [l3['check'], l3['wanted'], l3['pause'], l3['state']])
    if name == 'slider': picture('check-on-the-tablet', v.pics[0]); picture('check-dragged', v.pics[-1])
    v.close(); time.sleep(1)
    w = get('/wait?since=2000000000&ck=%d' % w['chk']); ok(name + ': the notice goes', w.get('chk') == 0, w)
    if off: sh('shell', 'input keyevent 224')
    return v

def puzzles():
    """One puzzle solved, the next comes: the same view goes on, and only the end of the last one ends it."""
    opened('enter,ok,check,again'); time.sleep(2); a = lab()['wanted']; v = View(); v.until(lambda: len(v.pics) > 0, 20); v.until(lambda: False, 1.5)
    x0, x1, y, l = spots(); v.drag(x0, x1, y, 1000); v.until(lambda: v.over or lab()['page'].get('solved') == 1 and lab()['check'], 6); v.until(lambda: False, 2)
    ok('two puzzles: the view goes on to the next', v.over is None and lab()['wanted'] == a, [v.over, lab()['wanted'], a])
    if v.over: v.close(); return
    x0, x1, y, l = spots(); v.drag(x0, x1, y, 1000); v.until(lambda: v.over, 10); l = lab()
    ok('two puzzles: gone after the last', v.over == 'gone' and l['page']['solved'] == 2 and not l['pause'], [v.over, l['page']['solved'], l['pause']]); v.close(); time.sleep(1)

def reopened():
    """The check's page was left since: opening the check loads it again, and a slow page is waited for."""
    for m in ('enter,ok,check', 'enter,ok,check,slowdoc'):
        opened(m); time.sleep(2); a = lab()['wanted']; r = get('/feed?from=0&n=8'); time.sleep(2); l = lab()
        ok('reopened (%s): the page is another one, the notice stays' % m, not l['check'] and l['wanted'] == a and l['pause'], [l['check'], l['wanted'], a, l['state'], l['page'].get('mode')])
        t0 = time.time(); v = View(); got = v.until(lambda: len(v.pics) > 0, 30); s = time.time() - t0; v.until(lambda: False, 1.5)
        ok('reopened (%s): the check comes' % m, got, [v.over, v.words, round(s, 1)])
        if not got: v.close(); continue
        x0, x1, y, l = spots(); v.drag(x0, x1, y, 1000); v.until(lambda: v.over, 10); l = lab()
        ok('reopened (%s): solved' % m, v.over == 'gone' and not l['pause'], [v.over, l['pause']]); v.close(); time.sleep(1)

def checks():
    check('slider', 'enter,ok,check')
    r = say('after the check'); ok('chat goes on on the same page', r.get('result') == 'sent', r)
    check('touch-events', 'enter,ok,check,touch')
    check('scrolled', 'enter,ok,check,scrolled')
    check('leftover', 'enter,ok,check,leftover')
    puzzles(); reopened()
    check('screen-off', 'enter,ok,check', off=True)
    # a password field beside the check: no picture, ever
    opened('enter,ok,check,pw'); end = time.time() + 15
    while not lab()['check'] and time.time() < end: time.sleep(.5)
    v = View(); v.until(lambda: v.over, 25)
    ok('a password on the page is never pictured', v.over == 'secret' and not v.pics, [v.over, len(v.pics)]); v.close()
    # the check's page is gone, its pause still runs
    opened('enter,ok,check'); time.sleep(2); l = lab(); a = l['wanted']
    get('/chat?u=other&since=0'); time.sleep(3)
    # nothing touched, then the tablet leaves: the page is small again, the pause stays
    v = View(); v.until(lambda: len(v.pics) > 0, 20); v.until(lambda: False, 3); n = len(v.pics); v.close(); time.sleep(2); l = lab()
    ok('leaving keeps the pause', l['pause'] and l['wanted'] == a and l['page']['h'] < 500, [l['pause'], l['wanted'], l['page']['w'], l['page']['h'], 'pictures of a still check: %d' % n])
    # no check: an honest no
    opened('enter,ok'); time.sleep(1); v = View(); v.until(lambda: v.over, 10); ok('no check, no view', v.over == 'none' and not v.pics, v.words); v.close()
    # the wrong key
    try: r = get('/check', 5, 'WRONG')
    except Exception as e: r = {'error': str(e)}
    ok('another device gets no check', 'locked' in r.get('error', ''), r)

def nodes():
    sh('shell', 'uiautomator dump /data/local/tmp/ui.xml'); x = sh('shell', 'cat /data/local/tmp/ui.xml'); out = []
    for m in re.finditer(r'<node [^>]*>', x):
        a = dict(re.findall(r'([\w-]+)="([^"]*)"', m.group(0))); b = [int(i) for i in re.findall(r'\d+', a.get('bounds', '0'))]
        out.append((a.get('text', ''), a.get('content-desc', ''), a.get('class', ''), b))
    return out
def find(s, t=25, exact=False):
    end = time.time() + t
    while time.time() < end:
        for n in nodes():
            if exact:
                if s == n[0]: return n
            elif s in n[0].replace('&#10;', ' ') or s in n[1] or s == n[2]: return n
        time.sleep(1)
    return None
def tap(b): sh('shell', 'input tap %d %d' % ((b[0] + b[2]) // 2, (b[1] + b[3]) // 2))

def tablet():
    """TikLive's own screen on the same emulator, asking its own helper: the notice, the check's screen, a finger on the screen."""
    opened(os.environ.get('TMODE') or 'enter,ok,check'); time.sleep(2)
    print(sh('shell', 'am start -W -n %s/.PlayerActivity' % PKG).strip().split('\n')[-1]); time.sleep(4)
    n = find('Solve it here'); shot('tablet-1-notice'); ok('the notice shows in Browse', n is not None)
    if not n: print(nodes()[:20]); return
    tap(n[3]); time.sleep(5); p = find("TikTok's check on the phone"); shot('tablet-2-check'); ok('the check opens', p is not None, p)
    if not p: return
    l = lab(); b, pg = l['box'], l['page']; x, y, X, Y = p[3]; k = min((X - x) / b['w'], (Y - y) / b['h'])
    import math
    dens = int(os.environ.get('DENS', '450')) / 160; side = max(b['w'], b['h']) * dens; k = min(k, 2 * min(1, 720 / side) * dens)
    left, top = x + (X - x - b['w'] * k) / 2, y + (Y - y - b['h'] * k) / 2
    hx, hy = left + (pg['k'][0] + pg['k'][2] / 2 - b['x']) * k, top + (pg['k'][1] + pg['k'][3] / 2 - b['y']) * k
    import threading
    w = threading.Thread(target=lambda: sh('shell', 'input swipe %d %d %d %d 1500' % (hx, hy, hx + pg['target'] * k, hy))); w.start(); time.sleep(1); shot('tablet-3-drag'); w.join(); time.sleep(3)
    l = lab(); d = (l['page'].get('drags') or [{}])[-1]; shot('tablet-4-after')
    if 'androidtablet' not in os.environ.get('TMODE', ''): ok('a finger on the tablet solves it', 'by hand on the tablet' in l['log'] and not l['pause'] and l['wanted'] == 0, 'end %s target %s moves %s ms %s why %s' % (d.get('end'), pg['target'], d.get('n'), d.get('ms'), d.get('why')))
    print('\n'.join(l['log'].split('\n')[-28:]), flush=True)
    P = [[int(a) for a in q.split(':')] for q in l['points']]; print('points', P[:4], P[-4:], len(P))
    ok('every point of the finger reached the phone, in order, with its times', len(P) > 20 and P[0][0] == 0 and P[-1][0] == 1 and all(a[2] <= b[2] for a, b in zip(P, P[1:])) and 1300 <= P[-1][2] <= 1800 and P[-1][1] - P[0][1] > 100, len(P))
    if 'androidtablet' not in os.environ.get('TMODE', ''): ok('the screen closed by itself', find("TikTok's check on the phone", 2) is None)
    sh('shell', 'input keyevent 3'); time.sleep(1)

def phone_way():
    """The old way still works: the page on the phone's own screen."""
    get('/wake?p=0')       # the tablet's part before this one left TikLive: the phone would rest after a minute
    opened('enter,ok,check'); time.sleep(2); sh('shell', 'am start -W -n %s/.MainActivity' % PKG); time.sleep(2)
    n = find('Show TikTok page', 25, True)
    for _ in range(4):
        if n: break
        sh('shell', 'input swipe 500 1800 500 700 300'); n = find('Show TikTok page', 6, True)
    ok('the phone offers its page', n is not None)
    if not n: shot('phone-0'); return
    tap(n[3]); time.sleep(4); shot('phone-1-page'); w = get('/wait?since=2000000000&ck=1'); ok('no notice while the phone shows it', w.get('chk') == 0, w)
    v = View(); v.until(lambda: v.over, 10); ok('the tablet is told that the phone has it', v.over in ('phone', 'none') and not v.pics, v.over); v.close()
    g = [q for q in nodes() if q[2] == 'android.webkit.WebView']
    if not g: ok('the page is on the screen', False); return
    b = g[0][3]; pg = lab()['page']; k = (b[2] - b[0]) / pg['w']; hx, hy = b[0] + (pg['k'][0] + pg['k'][2] / 2) * k, b[1] + (pg['k'][1] + pg['k'][3] / 2) * k
    sh('shell', 'input swipe %d %d %d %d 1200' % (hx, hy, hx + pg['target'] * k, hy)); time.sleep(3); l = lab(); shot('phone-2-after')
    ok('solved on the phone as before', l['page']['solved'] == 1 and not l['pause'], [l['page']['solved'], l['page']['wrong'], l['pause']])
    # the page is hidden again, and only then comes the next check: the tablet has to see it live
    n = None
    for _ in range(4):
        sh('shell', 'input swipe 540 700 540 400 300'); n = find('Hide page', 5, True)
        if n and n[3][3] - n[3][1] > 60: break
    ok('the phone offers to hide its page', n is not None); tap(n[3]) if n else None; time.sleep(2); shot('phone-3-hidden')
    r = say('after the phone had the page'); ok('chat after the page was on the phone', r.get('result') == 'check' or r.get('result') == 'sent', r)
    check('after-phone', 'enter,ok,check')
    # looked at on the phone, not solved, left with Home: the tablet still gets a live picture and can solve it
    opened('enter,ok,check'); time.sleep(2); n = find('Show TikTok page', 6, True)
    for _ in range(4):
        if n: break
        sh('shell', 'input swipe 540 1800 540 700 300'); n = find('Show TikTok page', 6, True)
    ok('the phone offers its page again', n is not None); tap(n[3]) if n else None; time.sleep(3); sh('shell', 'input keyevent 3'); time.sleep(2)
    w = get('/wait?since=2000000000&ck=1'); v = View(); got = v.until(lambda: len(v.pics) > 0, 30); v.until(lambda: False, 1.5); ok('left unsolved on the phone: the tablet sees it', got and w.get('chk', 0) > 1, [w, v.over, v.words])
    if got:
        x0, x1, y, l = spots(); k0 = len(v.pics); v.drag(x0, x1, y, 1000); v.until(lambda: v.over, 10); l = lab()
        ok('left unsolved on the phone: solved from the tablet', v.over == 'gone' and l['page']['solved'] == 1 and not l['pause'] and len(v.pics) > k0 + 3, [v.over, l['page']['solved'], l['pause'], len(v.pics) - k0])
    v.close()

setup()
for f in (chat, checks, tablet, phone_way):
    if len(sys.argv) > 1 and f.__name__ not in sys.argv[1:]: continue
    print('---', f.__name__, flush=True)
    try: f()
    except Exception as e:
        import traceback; traceback.print_exc(file=sys.stdout); bad.append(f.__name__ + ': ' + repr(e)); shot('error-' + f.__name__)
try: open('shots/diag.txt', 'w').write(str(get('/diag')))
except Exception as e: print('diag', e)
open('shots/logcat.txt', 'w').write(sh('logcat', '-d', '-t', '3000'))
print('\n%d FAILED: %s' % (len(bad), bad) if bad else '\nALL PASSED')
sys.exit(1 if bad else 0)
