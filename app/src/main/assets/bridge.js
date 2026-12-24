// TikLive phone helper: runs inside tiktok.com in a hidden WebView on the phone (never on the tablet; signed out unless the owner signs in by hand on the phone).
// It copies TikTok's own LIVE room data out of the page: every JSON answer the page gets (feed, search, room
// details) and the data baked into the page. It sends nothing to TikTok by itself except, on the helper's request,
// a repeat of a feed request the page already made (the page signs it as it signs its own).
(function () {
  if (window.__tlInstalled) return;
  window.__tlInstalled = true;
  var B = window.TLBridge;
  if (!B) return;

  // ---- sign-in with the TikTok app: the QR code TikTok's own login page shows (tiktok.com/login/qrcode) ----
  // Finds the biggest square-ish canvas / img / svg on the page and hands it to Java as a PNG data address
  // (B.qr(data, what)); "" when there is none. Defined before the sign-in pages return below.
  window.__tlQr = function () {
    function send(d, what) { try { B.qr(String(d || ''), String(what || '')); } catch (e) {} }
    try {
      var best = null, bestA = 0, els = document.querySelectorAll('canvas, img, svg');
      for (var i = 0; i < els.length; i++) {
        var r = els[i].getBoundingClientRect(), w = r.width, h = r.height;
        if (w < 80 || h < 80 || Math.abs(w - h) > Math.max(w, h) * 0.2) continue;
        if (w * h > bestA) { bestA = w * h; best = els[i]; }
      }
      if (!best) { send('', 'none'); return; }
      var tag = best.tagName.toLowerCase();
      if (tag === 'canvas') { send(best.toDataURL('image/png'), 'canvas'); return; }
      var src = tag === 'img' ? best.currentSrc || best.src
        : 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(new XMLSerializer().serializeToString(best));
      var im = new Image();
      im.onload = function () {
        try {
          var c = document.createElement('canvas'), n = Math.max(160, Math.min(512, im.naturalWidth || 256));
          c.width = n; c.height = n;
          var g = c.getContext('2d');
          g.fillStyle = '#fff'; g.fillRect(0, 0, n, n);
          g.drawImage(im, 0, 0, n, n);
          send(c.toDataURL('image/png'), tag);
        } catch (e) { send('', tag + ' unreadable'); }
      };
      im.onerror = function () { send('', tag + ' failed'); };
      im.src = src;
    } catch (e) { send('', 'error'); }
  };

  // Sign-in pages: nothing to read there, so none of the hooks below (no fetch wrapper on the owner's sign-in).
  if (/^\/login/.test(location.pathname)) return;

  function isRoom(o) {
    if (!o || typeof o !== 'object' || Array.isArray(o)) return false;
    if (o.stream_url && typeof o.stream_url === 'object') return true;
    if (o.liveRoom && o.user && typeof o.liveRoom === 'object') return true;
    // A room without stream addresses (some search and live_info shapes): an owner, a room id and a viewer count or
    // title. The tablet looks its streams up when it plays it.
    if (o.owner && typeof o.owner === 'object' && (o.id_str || o.id) && (o.user_count !== undefined || typeof o.title === 'string')) return true;
    return false;
  }

  function walk(o, depth, out) {
    if (o === null || o === undefined || depth > 14 || out.length >= 80) return;
    if (typeof o === 'string') {
      // Search answers carry each room as a JSON string (live_info.raw_data).
      if (o.length > 200 && o.charAt(0) === '{' && (o.indexOf('stream_url') > 0 || o.indexOf('"owner"') > 0)) {
        try { walk(JSON.parse(o), depth + 1, out); } catch (e) {}
      }
      return;
    }
    if (typeof o !== 'object') return;
    if (isRoom(o)) { out.push(o); return; }
    if (Array.isArray(o)) { for (var i = 0; i < o.length; i++) walk(o[i], depth + 1, out); return; }
    for (var k in o) {
      if (Object.prototype.hasOwnProperty.call(o, k)) walk(o[k], depth + 1, out);
    }
  }

  // Round 15 (discovery study, N11): once per kind of answer (feed, search, a live page...) the names of a room's fields and
  // of its owner's, and any field that looks like a tag or category with a short value, so the phone's log shows whether
  // TikTok sends a room's hashtag or game. Names and short labels only (never addresses, ids or tokens).
  var keysSent = {};
  function srcKind(src) {
    src = String(src || '');
    return isFeed(src) ? 'feed' : /search/i.test(src) ? 'search' : /^page:/.test(src) ? 'page' : /room\/(info|enter)|api-live/i.test(src) ? 'room' : 'other';
  }
  function short(v) {
    if (typeof v === 'string') return v.length <= 40 && !/^https?:|^[0-9]{6,}$/.test(v) ? v : '(' + v.length + ' chars)';
    if (typeof v === 'number' || typeof v === 'boolean') return String(v);
    if (Array.isArray(v)) return '[' + v.length + ']';
    if (v && typeof v === 'object') {
      var ks = Object.keys(v).slice(0, 8), t = [];
      for (var i = 0; i < ks.length; i++) { var x = v[ks[i]]; t.push(ks[i] + (typeof x === 'string' && x.length <= 30 && !/^https?:/.test(x) ? '=' + x : '')); }
      return '{' + t.join(',') + '}';
    }
    return '';
  }
  function roomKeys(o, src) {
    var kind = srcKind(src);
    if (keysSent[kind]) return;
    keysSent[kind] = 1;
    try {
      var tags = [], ks = Object.keys(o);
      for (var i = 0; i < ks.length; i++) if (/tag|categ|game|topic|label/i.test(ks[i])) tags.push(ks[i] + '=' + short(o[ks[i]]));
      // Round 18 (F5): which picture fields a room carries (names and shapes only, never an address), so a recent-frame
      // field, if TikTok sends one, can be read later. The nested liveRoom (api-live shape) is looked at too.
      var pics = [], lr = o.liveRoom && typeof o.liveRoom === 'object' ? o.liveRoom : null;
      var PIC = /cover|thumb|snap|frame|poster|screen|shot|image|img|pic/i;
      for (var p = 0; p < ks.length; p++) if (PIC.test(ks[p])) pics.push(ks[p] + '=' + short(o[ks[p]]));
      if (lr) { var lk = Object.keys(lr); for (var q = 0; q < lk.length; q++) if (PIC.test(lk[q])) pics.push('liveRoom.' + lk[q] + '=' + short(lr[lk[q]])); }
      var own = o.owner || o.user;
      var line = kind + ': room [' + ks.slice(0, 45).join(' ') + ']' + (own && typeof own === 'object' ? ' owner [' + Object.keys(own).slice(0, 30).join(' ') + ']' : '')
        + (tags.length ? ' tags: ' + tags.join('; ') : ' no tag fields')
        + (pics.length ? ' pics: ' + pics.slice(0, 12).join('; ') : ' no picture fields');
      B.roomKeys(line.slice(0, 1800));
    } catch (e) {}
  }

  function harvestObj(j, src) {
    var out = [];
    walk(j, 0, out);
    if (out.length) {
      try { if (window.TLBridge && B.roomKeys) roomKeys(out[0], src); } catch (e) {}
      try { B.rooms(JSON.stringify(out), String(src || '')); } catch (e) {}
    }
    return out.length;
  }

  function isFeed(src) { return /webcast[^?]*feed/i.test(String(src || '')); }
  // Round 16 (F17 c, R2-32): TikTok's typing suggestions (/suggest/) are not search answers (they only filled the log).
  function isSearch(src) { var s = String(src || ''); return /\/api\/search\/|\/webcast\/[^?]*search/i.test(s) && !/\/suggest/i.test(s); }

  // A LIVE feed answer says where the next page starts (has_more, max_time, cursor, offset...). Hand that to Java,
  // so "more" asks for the NEXT page instead of the same one again. Round 15: with how many rooms the answer carried.
  var PAGE_KEYS = ['has_more', 'max_time', 'min_time', 'cursor', 'next_cursor', 'offset', 'next_offset'];
  function feedPage(j, src, rooms) {
    if (!isFeed(src) || !j || typeof j !== 'object') return;
    var info = {}, n = 0;
    var holders = [j.extra, j, (j.data && !Array.isArray(j.data)) ? j.data : null];
    for (var h = 0; h < holders.length; h++) {
      var o = holders[h];
      if (!o || typeof o !== 'object') continue;
      for (var i = 0; i < PAGE_KEYS.length; i++) {
        var k = PAGE_KEYS[i], v = o[k];
        if (info[k] === undefined && v !== undefined && v !== null && typeof v !== 'object') { info[k] = v; n++; }
      }
    }
    info.__rooms = rooms | 0;
    try { B.page(String(src), JSON.stringify(info)); } catch (e) {}
  }

  // Round 15 (S1 R1/R5): a search answer's HTTP status, TikTok's status_code and how many rooms it carried, for the log.
  function searchStat(src, status, j, rooms) {
    if (!isSearch(src)) return;
    var sc = -1;
    try { if (j && typeof j === 'object') sc = j.status_code !== undefined ? j.status_code : j.statusCode !== undefined ? j.statusCode : -1; } catch (e) {}
    try { B.answerStat('search', String(src), status | 0, rooms | 0, Number(sc) | 0); } catch (e) {}
  }

  function harvest(text, src, status) {
    if (!text || typeof text !== 'string' || text.length < 20) return;
    var c = text.charAt(0);
    if (c !== '{' && c !== '[') return;
    var feed = isFeed(src), search = isSearch(src);
    if (!feed && !search && text.indexOf('stream_url') < 0 && text.indexOf('liveRoom') < 0 && text.indexOf('user_count') < 0) return;
    var j;
    try { j = JSON.parse(text); } catch (e) { return; }
    var n = harvestObj(j, src);
    if (feed) feedPage(j, src, n);
    if (search) searchStat(src, status, j, n);
  }
  window.__tlHarvest = harvest;

  function interesting(u) { return /webcast|api-live|\/api\/|search|feed|room/i.test(String(u || '')); }

  // ---- answers the phone reads for profiles, posts, account search, follow and the page's own chat sends ----
  // (round 10). Only the answer's text goes to Java, which keeps what it needs (never cookies or tokens).
  function dataKind(u) {
    u = String(u || '');
    if (/\/api\/post\/item_list/.test(u)) return 'items';
    if (/\/api\/search\/user\//.test(u)) return 'users';
    if (/\/api\/user\/detail/.test(u)) return 'user-api';
    if (/\/api\/commit\/follow/.test(u)) return 'follow';
    if (/\/webcast\/room\/chat/.test(u)) return 'chat-send';
    if (/\/api\/recommend\/item_list/.test(u)) return 'fyp';      // round 13: the account's For You page
    return '';
  }
  // Requests the phone made itself (__tlApi): their answers go to Java once, as the reply, not again as page data.
  // Round 23: known by their address without its signature values, which TikTok's own code on the page may add to it on the
  // way (then one was taken for the page's own request: its address became the model for the next ones, its lives were read twice).
  var own = {};
  function bare(u) { return String(u || '').replace(/([?&])(?:X-Bogus|X-Gnarly|_signature|msToken|a_bogus)=[^&#]*/g, '$1').replace(/([?&])&+/g, '$1').replace(/[?&]+$/, ''); }
  var ownChat = 0;                         // round 24: the phone's own chat requests on their way (TikTok's code may change their address)
  function isOwn(u) { return !!own[bare(u)] || (ownChat > 0 && dataKind(u) === 'chat-send'); }
  function sendData(kind, url, text) {
    if (own[bare(url)]) { delete own[bare(url)]; return; }
    if (!kind || typeof text !== 'string' || text.length > 3000000) return;
    try { B.data(kind, String(url), text); } catch (e) {}
  }

  // The page starts sending a chat message or a follow: said at once (its answer may take a while), so the phone never
  // tries another way (a second tap) while this one is on its way.
  var chatStarts = 0;                      // round 24: chat requests the page itself has started
  function started(u, via, method, body, headers) {
    var dk = dataKind(u);
    if (dk === 'chat-send') { chatStarts++; try { B.data('chat-start', String(u), JSON.stringify(shapeOf(via, method, body, headers))); } catch (e) {} }
    else if (dk === 'follow') { try { B.data('follow-start', String(u), '{}'); } catch (e) {} }
  }
  // Round 24 (C1): what the page's own chat request looks like: the NAMES of its body fields and headers, never a value (for
  // the phone's log, so a refused message can be compared with how TikTok's page asks).
  function shapeOf(via, method, body, headers) {
    var o = { via: String(via || ''), m: String(method || ''), kind: typeof body, keys: [], heads: [] };
    try {
      if (typeof body === 'string') {
        if (body.charAt(0) === '{') { o.kind = 'json'; o.keys = Object.keys(JSON.parse(body)); }
        else { o.kind = 'form'; o.keys = body.split('&').map(function (x) { return x.split('=')[0]; }); }
      } else if (window.URLSearchParams && body instanceof URLSearchParams) { o.kind = 'form'; body.forEach(function (v, k) { o.keys.push(k); }); }
      else if (body && typeof body === 'object') o.kind = Object.prototype.toString.call(body).slice(8, -1);
      if (headers && typeof headers.forEach === 'function' && !Array.isArray(headers)) headers.forEach(function (v, k) { o.heads.push(k); });
      else if (headers && typeof headers === 'object') o.heads = Array.isArray(headers) ? headers.map(function (h) { return h && h[0]; }) : Object.keys(headers);
    } catch (e) {}
    function names(l) { return l.slice(0, 20).map(function (x) { x = String(x); return /^[\w.\-\[\]]{1,40}$/.test(x) ? x : '(other)'; }); }
    o.keys = names(o.keys); o.heads = names(o.heads);
    return o;
  }
  // The page's own chat request was answered (its HTTP status, before its text) or failed on the way (0).
  function chatHttp(u, status) { if (!isOwn(u) && dataKind(u) === 'chat-send') { try { B.data('chat-http', String(u), String(status | 0)); } catch (e) {} } }
  // TikTok answered one of the requests TikLive reads with "forbidden" or "too many": the phone pauses its own asks.
  function refusedCheck(u, status) {
    if (status !== 403 && status !== 429) return;
    var dk = dataKind(u) || (isFeed(u) ? 'feed' : '');
    if (dk) { try { B.refused(dk, status); } catch (e) {} }
  }

  var origFetch = window.fetch, ourFetch = origFetch;
  if (origFetch) {
    window.fetch = ourFetch = function (input, init) {
      var url = (typeof input === 'string') ? input : (input && (input.url || input.href)) || '';      // round 24: a URL object too
      var mine = isOwn(url);                              // one of the phone's own requests (__tlApi)
      if (!mine) started(url, 'fetch', (init && init.method) || (input && input.method), init && init.body, init && init.headers);
      var p = origFetch.apply(this, arguments);
      if (interesting(url)) {
        p.then(function (r) {
          try {
            // The phone's own request: Java reads its status, its lives and its paging from the reply (review L2: never a model
            // for the page's own requests; round 13b: its rooms never go into the list of the page that happens to be open;
            // round 23: so the answer, up to 0.5 MB for a search, is not copied and read a second time here).
            if (mine) { delete own[bare(url)]; return; }
            B.seen(String(url));
            refusedCheck(url, r.status);
            var dk = dataKind(url);
            if (dk === 'chat-send') chatHttp(url, r.status);
            r.clone().text().then(function (t) { if (dk) sendData(dk, url, t); harvest(t, url, r.status); }, function () {});
          } catch (e) {}
        }, function () {
          if (mine) delete own[bare(url)];
          else if (dataKind(url) === 'chat-send') { chatHttp(url, 0); sendData('chat-send', url, ''); }
        });
      }
      return p;
    };
  }

  var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (m, u) { this.__tlu = u; this.__tlm = m; return XO.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function (body) {
    var x = this;
    started(x.__tlu, 'xhr', x.__tlm, body, null);
    if (dataKind(x.__tlu) === 'chat-send') x.addEventListener('error', function () { chatHttp(x.__tlu, 0); sendData('chat-send', x.__tlu, ''); });
    if (interesting(x.__tlu)) {
      x.addEventListener('load', function () {
        try {
          B.seen(String(x.__tlu));
          if (!x.__tlMine) refusedCheck(x.__tlu, x.status);   // second review (phone M2): the phone's own replays: Java reads their status
          var dk = dataKind(x.__tlu);
          if (dk === 'chat-send') chatHttp(x.__tlu, x.status);
          if (x.responseType === '' || x.responseType === 'text') { if (dk) sendData(dk, x.__tlu, x.responseText); harvest(x.responseText, x.__tlu, x.status); }
          else if (x.responseType === 'json' && x.response) {
            if (dk) { try { sendData(dk, x.__tlu, JSON.stringify(x.response)); } catch (e) {} }
            var hn = harvestObj(x.response, x.__tlu); feedPage(x.response, x.__tlu, hn); searchStat(x.__tlu, x.status, x.response, hn);
          }
        } catch (e) {}
      });
    }
    return XS.apply(this, arguments);
  };


  // ---- live chat from TikTok's own chat socket (the main source; the page's chat list below is the fallback) ----
  // The live page gets its chat over a WebSocket as protobuf frames. Field numbers are from the public
  // TikTok-Live-Connector schema (NOT verified against the real page here): push frame payload_type=7 ("msg") and
  // payload=8 (gzip when it starts 1f 8b); the response's messages=1, each {method=1, payload=2}; a
  // "WebcastChatMessage" has user=2 {nickname=3, unique_id=38} and comment=3. Only counters go to the log.
  // last: Date.now() of the last chat line the socket gave (0: none yet); tick: the counters' timer, made with the first socket.
  var ws = { opened: 0, live: 0, frames: 0, chat: 0, dom: 0, gz: 0, said: '', sec: 0, inSec: 0, last: 0, tick: 0 };
  function wsSay(force) {
    var t = 'ws opened ' + ws.opened + ', frames ' + ws.frames + ', chat ' + ws.chat + ', dom ' + ws.dom + (ws.gz ? ', gzip skipped ' + ws.gz : '');
    if (t === ws.said && !force) return;
    ws.said = t;
    try { B.wsStats(t); } catch (e) {}
  }
  // Round 11: the counters' 10-s timer starts with the first chat socket (it used to run on every page the phone opened).
  function wsTick() { if (!ws.tick) ws.tick = setInterval(function () { wsSay(false); wsKindsSay(); }, 10000); }
  // Battery audit 2026-12-21 (TL-2): the last chat socket closed: one final report of the counters, then the timer stops (a later socket starts it again).
  function wsUntick() {
    if (!ws.tick) return;
    wsSay(true); wsKindsAt = 0; wsKindsSay();
    clearInterval(ws.tick); ws.tick = 0;
  }

  function pb(buf) {                       // [field, wire, value] triples; value: a number or a byte view
    var out = [], i = 0, n = buf.length;
    function varint() {
      var v = 0, mul = 1, b;
      do { if (i >= n) return -1; b = buf[i++]; if (mul < 9007199254740992) v += (b & 0x7f) * mul; mul *= 128; } while (b & 0x80);
      return v;
    }
    while (i < n) {
      var key = varint();
      if (key < 0) break;
      var f = Math.floor(key / 8), w = key % 8;
      if (w === 0) { var v = varint(); if (v < 0) break; out.push([f, 0, v]); }
      else if (w === 2) { var len = varint(); if (len < 0 || i + len > n) break; out.push([f, 2, buf.subarray(i, i + len)]); i += len; }
      else if (w === 1) i += 8;
      else if (w === 5) i += 4;
      else break;
    }
    return out;
  }
  var utf8 = window.TextDecoder ? new TextDecoder('utf-8') : null;
  function str(b) { try { return utf8 ? utf8.decode(b) : ''; } catch (e) { return ''; } }

  var wsLast = [];
  function wsChat(body) {
    var f = pb(body), nick = '', uid = '', text = '';
    for (var i = 0; i < f.length; i++) {
      if (f[i][0] === 3 && f[i][1] === 2) text = str(f[i][2]);
      else if (f[i][0] === 2 && f[i][1] === 2) {
        var u = pb(f[i][2]);
        for (var j = 0; j < u.length; j++) {
          if (u[j][1] !== 2) continue;
          if (u[j][0] === 3) nick = str(u[j][2]);
          else if (u[j][0] === 38) uid = str(u[j][2]);
        }
      }
    }
    if (!text) return;
    ws.chat++;
    ws.last = Date.now();
    wsLast.push([ws.last, uid, text]);                   // round 24: who said it, for __tlChatSeen (the newest 60)
    if (wsLast.length > 60) wsLast.shift();
    wsSaid(text);
    domRest();                             // the socket gives the chat: the page's own list is not read meanwhile (round 11)
    try { B.chat(nick || uid, text); } catch (e) {}
  }

  function wsResponse(p) {
    var f = pb(p);
    for (var i = 0; i < f.length; i++) {
      if (f[i][0] !== 1 || f[i][1] !== 2) continue;
      var m = pb(f[i][2]), method = '', body = null;
      for (var j = 0; j < m.length; j++) {
        if (m[j][0] === 1 && m[j][1] === 2) method = str(m[j][2]);
        else if (m[j][0] === 2 && m[j][1] === 2) body = m[j][2];
      }
      if (method) wsCount(method);
      if (body && method === 'WebcastChatMessage') wsChat(body);
      // Round 15 audit: not the battle supporter lists (armies, fan tickets, rankings): those name viewers, not hosts.
      else if (body && /LinkMic|Battle|LinkLayer|Cohost/i.test(method) && !/Arm(y|ies)|FanTicket|Rank|Contribut|Gift/i.test(method)) wsCohosts(body);
    }
  }

  // Round 15 (supplement N6): a battle / co-host message names the other hosts. Their user objects carry the handle in
  // field 38 as a chat message's user does (UNPROVEN for these messages): every nested message with a handle-shaped field
  // 38 is taken, at most 6 a message; Java looks each up once (signed, no page load) and keeps the live ones as related.
  var cohostSaid = Object.create(null), cohostAt = 0, cohostBuf = [];
  function wsCohosts(body) {
    var found = [];
    function scan(b, depth) {
      if (depth > 5 || found.length >= 6 || !b || b.length < 4) return;
      var f;
      try { f = pb(b); } catch (e) { return; }
      for (var i = 0; i < f.length && found.length < 6; i++) {
        if (f[i][1] !== 2) continue;
        if (f[i][0] === 38) {
          var h = str(f[i][2]);
          if (/^[A-Za-z0-9._]{3,24}$/.test(h) && /[A-Za-z]/.test(h) && found.indexOf(h) < 0) found.push(h);
        } else if (f[i][2].length > 8) scan(f[i][2], depth + 1);
      }
    }
    scan(body, 0);
    var me = (/\/@([^/]+)\/live/.exec(location.pathname) || [])[1] || '';
    for (var k = 0; k < found.length; k++) {
      var h = found[k];
      if (h.toLowerCase() === me.toLowerCase() || cohostSaid[h]) continue;
      cohostSaid[h] = 1;
      if (cohostBuf.length < 12) cohostBuf.push(h);
    }
    var now = Date.now();
    if (cohostBuf.length && now - cohostAt > 30000) {
      cohostAt = now;
      var send = cohostBuf.splice(0, 6);
      try { if (B.cohosts) B.cohosts(String(location.pathname).slice(0, 60), send.join(',')); } catch (e) {}
    }
  }

  // Round 15 (supplement N6): how many messages of each kind the live page's socket carries (names only), told to Java
  // at most once a minute while it changes, so the log shows whether battle / co-host messages come at all.
  var wsKinds = Object.create(null), wsKindsN = 0, wsKindsSaid = '', wsKindsAt = 0;
  function wsCount(m) {
    m = String(m).slice(0, 40);
    if (wsKinds[m] === undefined) { if (wsKindsN >= 40) return; wsKinds[m] = 0; wsKindsN++; }
    wsKinds[m]++;
  }
  function wsKindsSay() {
    var now = Date.now();
    if (now - wsKindsAt < 60000 || !wsKindsN) return;
    var l = Object.keys(wsKinds).sort(function (a, b) { return wsKinds[b] - wsKinds[a]; }).slice(0, 12)
      .map(function (k) { return k.replace(/^Webcast/, '') + ' ' + wsKinds[k]; }).join(', ');
    if (l === wsKindsSaid) return;
    wsKindsSaid = l; wsKindsAt = now;
    try { if (B.wsKinds) B.wsKinds(String(location.pathname).slice(0, 60), l); } catch (e) {}
  }

  function wsFrame(u8) {
    var f = pb(u8), type = '', payload = null;
    for (var i = 0; i < f.length; i++) {
      if (f[i][1] !== 2) continue;
      if (f[i][0] === 7) type = str(f[i][2]);
      else if (f[i][0] === 8) payload = f[i][2];
    }
    if (!payload || (type && type !== 'msg')) return;
    if (payload.length > 2 && payload[0] === 0x1f && payload[1] === 0x8b) {
      if (!window.DecompressionStream) { ws.gz++; return; }
      new Response(new Blob([payload]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer()
        .then(function (b) { try { wsResponse(new Uint8Array(b)); } catch (e) {} }, function () {});
    } else wsResponse(payload);
  }

  function wsMessage(d) {
    if (!/\/@[^/]+\/live/.test(location.pathname)) return;      // chat is read on a creator's live page only
    var now = Math.floor(Date.now() / 1000);
    if (now !== ws.sec) { ws.sec = now; ws.inSec = 0; }
    if (++ws.inSec > 30) return;                                   // at most 30 frames a second are decoded
    ws.frames++;
    try {
      if (d instanceof ArrayBuffer) wsFrame(new Uint8Array(d));
      else if (d && typeof d.arrayBuffer === 'function') d.arrayBuffer().then(function (b) { try { wsFrame(new Uint8Array(b)); } catch (e) {} }, function () {});
    } catch (e) {}
  }

  var OWS = window.WebSocket;
  if (OWS) {
    var W = function (url, protocols) {
      var sock = protocols === undefined ? new OWS(url) : new OWS(url, protocols);
      try {
        if (/webcast|\/im\//i.test(String(url))) {
          ws.opened++;
          var host = String(url).replace(/^wss?:\/\//, '').split(/[/?]/)[0];
          try { B.note('ws opened ' + host); } catch (e) {}
          wsSay(true);
          wsTick();
          ws.live++;
          var ended = false;
          sock.addEventListener('close', function () { if (ended) return; ended = true; if (ws.live > 0) ws.live--; if (!ws.live) wsUntick(); });
          sock.addEventListener('message', function (e) { wsMessage(e.data); });
        }
      } catch (e) {}
      return sock;                         // returned from "new W(...)": the page gets the real socket
    };
    W.prototype = OWS.prototype;
    W.CONNECTING = 0; W.OPEN = 1; W.CLOSING = 2; W.CLOSED = 3;
    window.WebSocket = W;
  }

  // ---- live chat, read from the page's own chat list (the page decides what it shows signed out or signed in) ----
  // The selectors are guesses (TikTok's real chat DOM was never seen from here). With none matching, the phone log gets
  // the chat-like class / data-e2e NAMES on the page (never message text), so they can be pinned next round.
  var CHAT_SEL = '[data-e2e="chat-message"], [data-e2e*="chat-message"], [data-e2e*="chat-item"], [data-e2e*="comment-item"], '
    + '[class*="DivChatMessage"], [class*="ChatMessage"], [class*="chat-message"], [class*="ChatItem"], [class*="CommentItem"], '
    + '[class*="Chat"][class*="Item"]';
  var chatSeen = null, chatTimer = 0, chatObs = null, chatScope = null, chatLoggedZero = false, chatSaidFound = false, chatPoll = 0;

  function chatText(el, q) {
    var n = el.querySelector(q);
    return n ? (n.textContent || '').trim() : '';
  }

  // Round 11: while TikTok's chat socket gives the lines (wsChat), the page's own list is not watched or scanned: the same
  // lines read again from a page that changes all the time (viewer counts, gifts) only cost the phone CPU (Java drops the
  // copies anyway). The list is read again by itself once the socket has said nothing for 20 s (the 5-s look below).
  function socketChatting() { return ws.last > 0 && Date.now() - ws.last < 20000; }
  // Round 11 review (F2): the texts the socket already gave (the newest 300). The page's list is not marked as seen while the
  // socket talks, so when the list is read again after a quiet spell its rows from that time would all go out a second time
  // (Java drops a repeat only among the last 10 lines). A row whose text the socket gave is marked seen and not sent; a row
  // the socket never gave (it fell silent or never had it) still goes out, so nothing new is lost.
  var wsTexts = Object.create(null), wsOrder = [];
  function wsSaid(text) {
    var t = String(text).replace(/\s+/g, ' ').trim();
    if (!t || wsTexts[t]) return;
    wsTexts[t] = 1; wsOrder.push(t);
    if (wsOrder.length > 300) delete wsTexts[wsOrder.shift()];
  }
  function domRest() {
    if (chatObs) { chatObs.disconnect(); chatObs = null; }
    if (chatTimer) { clearTimeout(chatTimer); chatTimer = 0; }
  }
  function domWatchAgain() {
    if (chatObs || !document.body) return;
    watch(chatScope && chatScope !== document.body && document.body.contains(chatScope) ? chatScope : document.body);
  }

  function chatScan() {
    chatTimer = 0;
    if (socketChatting()) { domRest(); return 0; }
    // The list the lines were in is gone (the page moved on): watch the whole page again until lines show up.
    if (chatScope && chatScope !== document.body && !document.body.contains(chatScope)) watch(document.body);
    var els = (chatScope && chatScope !== document.body ? chatScope : document).querySelectorAll(CHAT_SEL), found = 0;
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      // The same line can match through a parent: take the innermost match only. Never the box one types in.
      if (el.querySelector(CHAT_SEL)) continue;
      if (el.isContentEditable || el.querySelector('[contenteditable], input, textarea')) continue;
      var nick = chatText(el, '[data-e2e*="name"], [data-e2e*="nick"], [class*="Nickname"], [class*="UserName"], [class*="nickname"]');
      var body = chatText(el, '[data-e2e*="content"], [data-e2e*="comment-text"], [class*="Content"], [class*="Comment"], [class*="comment"]');
      var all = (el.textContent || '').replace(/\s+/g, ' ').trim();
      if (!body) body = nick && all.indexOf(nick) === 0 ? all.slice(nick.length).replace(/^[\s:\uFF1A-]+/, '') : all;
      // Seen only once it had text: a line whose text fills in a moment later is read then, not lost. A row the page
      // re-uses for a newer message (its text changed) is read again.
      if (!body) continue;
      var key = nick + '\u0001' + body;
      if (chatSeen.get(el) === key) continue;
      chatSeen.set(el, key);
      if (wsTexts[body.replace(/\s+/g, ' ').trim()]) continue;     // the socket gave this line already (review F2)
      found++;
      ws.dom++;
      try { B.chat(nick, body); } catch (e) {}
    }
    if (found && !chatSaidFound) {
      chatSaidFound = true;
      try { B.chatState('found'); } catch (e) {}
      // Watch only the list the lines are in from now on (a whole TikTok page changes all the time).
      var p = els.length ? els[els.length - 1].parentElement : null;
      if (p) watch(p);
    }
    return found;
  }

  function watch(node) {
    if (!node) return;
    if (chatObs) chatObs.disconnect();
    chatScope = node;
    chatObs = new MutationObserver(function () { if (!chatTimer) chatTimer = setTimeout(chatScan, 1500); });
    // Round 11: text changes are watched on the chat list only (a row the page re-uses for a newer message); on the whole
    // page they fire for every viewer count and timer, and new rows are new elements anyway.
    chatObs.observe(node, node === document.body ? { childList: true, subtree: true }
      : { childList: true, subtree: true, characterData: true });
  }

  function chatStart() {
    if (!chatSeen) chatSeen = new WeakMap();
    if (!socketChatting()) domWatchAgain();
    chatScan();
    // A look every 5 s as well (a list that swaps whole rows can slip past the observer); it ends when the page leaves the live.
    // While the socket gives the chat it only checks that (round 11), and watches the list again once the socket is quiet.
    if (!chatPoll) chatPoll = setInterval(function () {
      if (!/\/@[^/]+\/live/.test(location.pathname)) { clearInterval(chatPoll); chatPoll = 0; return; }
      if (socketChatting()) return;
      try { domWatchAgain(); chatScan(); } catch (e) {}
    }, 5000);
    // Nothing found: say so (the tablet shows "this live shows no chat"), and once which chat-like names the page
    // uses (names only, never message text), so the selectors above can be fixed from the phone's log.
    if (!chatLoggedZero && !document.querySelector(CHAT_SEL)) {
      chatLoggedZero = true;
      setTimeout(function () {
        // The socket gives the chat (round 11): the page's list is not needed, so it is neither "no chat" nor a selector to fix.
        if (ws.chat || document.querySelector(CHAT_SEL)) return;
        try { B.chatState('none'); } catch (e) {}
        var tokens = [], els = document.querySelectorAll('[class*="hat"], [data-e2e*="hat"], [class*="omment"], [data-e2e*="omment"]');
        for (var i = 0; i < els.length && i < 400 && tokens.length < 6; i++) {
          var e2e = els[i].getAttribute('data-e2e') || '';
          var cn = typeof els[i].className === 'string' ? els[i].className : (els[i].className && els[i].className.baseVal) || '';
          var m = cn.split(/\s+/).filter(function (c) { return /hat|omment/.test(c); }).slice(0, 2).join(' ');
          var t = (e2e ? 'e2e=' + e2e + ' ' : '') + m;
          if (t && tokens.indexOf(t) < 0) tokens.push(t);
        }
        try { B.note('chat lines on the live page: 0 [' + tokens.join(' | ') + ']'); } catch (e) {}
      }, 8000);
    }
  }

  // Data baked into the page, and whether TikTok is showing a "verify you are human" check.
  window.__tlScanPage = function () {
    ['SIGI_STATE', '__UNIVERSAL_DATA_FOR_REHYDRATION__', 'RENDER_DATA'].forEach(function (id) {
      var s = document.getElementById(id);
      if (!s) return;
      var t = s.textContent || '';
      if (id === 'RENDER_DATA') { try { t = decodeURIComponent(t); } catch (e) {} }
      harvest(t, 'page:' + id);
    });
    // Chat: on a creator's live page, read the chat lines the page shows (see chatStart).
    if (/\/@[^/]+\/live/.test(location.pathname)) { try { chatStart(); } catch (e) {} }
    // A creator's profile page (not their live): who they are, from the data baked into the page.
    else if (/^\/@[^/]+\/?$/.test(location.pathname)) { try { userScan(); } catch (e) {} }
    try { acctScan(); } catch (e) {}
    var cap = capNow();
    lastCap = cap;
    try { B.state(cap ? 'captcha' : 'ok', String(location.href)); } catch (e) {}
  };

  // Round 13: who the page says is signed in (TikTok's own page data: webapp.app-context.user, the VIEWER on every
  // page, not the profile shown). Only the handle goes to Java. UNPROVEN field names: 'none' when the page has the
  // app context but no user in it, nothing at all when the page has no app context (that says nothing either way).
  function acctScan() {
    var s = document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__');
    if (!s) return;
    var a = null;
    try { var j = JSON.parse(s.textContent || '{}'), sc = j.__DEFAULT_SCOPE__ || {}; a = sc['webapp.app-context']; } catch (e) { return; }
    if (!a || typeof a !== 'object') return;
    var u = a.user;
    if (u && typeof u === 'object' && (u.uniqueId || u.uid)) { try { B.account(String(u.uniqueId || ''), u.uniqueId ? 'page' : 'page-uid'); } catch (e) {} }
    else { try { B.account('', 'page-none'); } catch (e) {} }
  }

  // Round 12 F4: whether TikTok shows a check now. A check container that is laid out with a size (it, or something in it),
  // or a /captcha address. A container left in the page but hidden (display:none, zero size) is not a check any more: the
  // old test counted it and kept the phone paused after the check was passed. What fired is noted once ('check basis').
  var CAP_SEL = '#captcha_container, .captcha_verify_container, [class*="captcha-verify"], [id*="captcha-verify"]';
  var lastCap = null, lastBasis = '';
  function shown(el) {
    try {
      if (el.getClientRects().length > 0 && el.offsetWidth > 0 && el.offsetHeight > 0) return true;      // round 24: both (an emptied box is no check)
      var k = el.querySelectorAll('iframe, canvas, img, div');
      for (var i = 0; i < k.length && i < 40; i++) {
        var r = k[i].getBoundingClientRect();
        if (r.width > 20 && r.height > 20) return true;
      }
    } catch (e) { return true; }      // cannot tell: count it (a missed check is worse than a false one)
    return false;
  }
  function capNow() {
    var basis = '', yes = false;
    try {
      if (/\/captcha/i.test(location.pathname)) { yes = true; basis = 'address ' + location.pathname.slice(0, 40); }
      else {
        var els = document.querySelectorAll(CAP_SEL);
        for (var i = 0; i < els.length; i++) {
          var tag = (els[i].id ? '#' + els[i].id : '.' + String(els[i].className || '').slice(0, 40));
          if (shown(els[i])) { yes = true; basis = 'shown ' + tag; break; }
          basis = 'hidden ' + tag + ' (not counted)';
        }
      }
    } catch (e) {}
    if (basis && basis !== lastBasis) { lastBasis = basis; try { B.note('check basis: ' + basis.slice(0, 200)); } catch (e) {} }
    return yes;
  }
  // Called on the phone's own asks (more lives, its requests): a check that shows up later on an open page is seen then,
  // and reported only when it changes (no new timers).
  function checkCap() {
    var c = capNow();
    if (c !== lastCap) { lastCap = c; try { B.state(c ? 'captcha' : 'ok', String(location.href)); } catch (e) {} }
  }

  // Round 24: a look for TikTok's check now, answered to the asker ({cap}); a change goes to B.state first, as always.
  window.__tlCheckLook = function (id) {
    try { checkCap(); } catch (e) {}
    answer(id, { cap: !!lastCap });
  };

  // Round 24 (K1): where TikTok's check is on the page, for the picture the tablet shows: {cap, x, y, w, h, vw, vh} in CSS
  // pixels of the visible page. The box is the check's own card: what is drawn inside its container (its pictures, buttons
  // and words), so a container that covers the whole page does not bring the page along. {secret}: the page asks for a
  // password or a sign-in now, so no picture of it is made at all (Java checks the address too). Returned at once, so Java
  // draws the picture in the same moment (TikTokBridge.checkShot).
  window.__tlCheckBox = function () {
    var out = { cap: false };
    try {
      out.cap = capNow();
      // Said to Java (B.state) only once the page is there: an early "no check" would make a page that still loads look ready.
      out.ready = document.readyState === 'complete';
      if (out.cap || out.ready) checkCap();
      out.secret = secretShown();
      var vv = window.visualViewport, ox = vv ? vv.offsetLeft : 0, oy = vv ? vv.offsetTop : 0;
      out.vw = vv ? vv.width : window.innerWidth; out.vh = vv ? vv.height : window.innerHeight;
      if (out.cap) {
        var r = null, els = document.querySelectorAll(CAP_SEL);
        for (var i = 0; i < els.length && !r; i++) if (shown(els[i])) r = cardOf(els[i], out.vw, out.vh);
        if (r) { out.x = r[0] - ox; out.y = r[1] - oy; out.w = r[2] - r[0]; out.h = r[3] - r[1]; }
        else out.whole = /\/captcha/i.test(location.pathname);        // a page that is nothing but the check; else: its card is not drawn yet
      }
    } catch (e) { out.error = String(e).slice(0, 80); }
    return out;
  };
  function cardOf(el, vw, vh) {
    var own = el.getBoundingClientRect(), l = 1e9, t = 1e9, r = -1e9, b = -1e9;
    var k = el.querySelectorAll('img, canvas, iframe, button, svg, input, span, p');
    for (var i = 0; i < k.length && i < 200; i++) {
      var q = k[i].getBoundingClientRect();
      if (q.width < 4 || q.height < 4 || (q.width > vw * 0.98 && q.height > vh * 0.98)) continue;
      l = Math.min(l, q.left); t = Math.min(t, q.top); r = Math.max(r, q.right); b = Math.max(b, q.bottom);
    }
    if (r - l < 80 || b - t < 80) {
      // Nothing of it is drawn yet: its own frame, unless that lies over the whole page (the page behind is never pictured).
      var small = own.width > 80 && own.height > 80 && !(own.width > vw * 0.98 && own.height > vh * 0.98);
      return small ? [own.left, own.top, own.right, own.bottom] : null;
    }
    l -= 20; t -= 20; r += 20; b += 20;
    if (own.width > 0 && own.height > 0) { l = Math.max(l, own.left); t = Math.max(t, own.top); r = Math.min(r, own.right); b = Math.min(b, own.bottom); }
    return [l, t, r, b];
  }
  function secretShown() {
    if (/^\/(login|signup|passport)/i.test(location.pathname)) return true;
    var k = document.querySelectorAll('input[type="password"], input[autocomplete="one-time-code"], [data-e2e="login-modal"], #loginContainer');
    for (var i = 0; i < k.length; i++) { var q = k[i].getBoundingClientRect(); if (q.width > 0 && q.height > 0) return true; }
    return false;
  }

  // ---- round 10: profiles, signed requests, chat sending with real input, follow ----

  // The profile page's own data: webapp.user-detail.userInfo in __UNIVERSAL_DATA_FOR_REHYDRATION__ (or the older
  // SIGI_STATE UserModule), handed to Java as JSON.
  function userScan() {
    var s = document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__'), info = null;
    if (s) {
      try {
        var j = JSON.parse(s.textContent || '{}'), sc = j.__DEFAULT_SCOPE__ || {}, d = sc['webapp.user-detail'];
        if (d && d.userInfo) info = d.userInfo;
      } catch (e) {}
    }
    if (!info) {
      var g = document.getElementById('SIGI_STATE');
      if (g) {
        try {
          var k = JSON.parse(g.textContent || '{}'), um = k.UserModule || {}, users = um.users || {}, stats = um.stats || {};
          for (var n in users) { if (users.hasOwnProperty(n)) { info = { user: users[n], stats: stats[n] || {} }; break; } }
          if (k.ItemModule) {
            var items = [];
            for (var id in k.ItemModule) if (k.ItemModule.hasOwnProperty(id)) items.push(k.ItemModule[id]);
            if (items.length) sendData('items', 'page:SIGI_STATE', JSON.stringify({ itemList: items }));
          }
        } catch (e) {}
      }
    }
    if (info) sendData('user', String(location.href), JSON.stringify(info));
    else { try { B.note('profile page: no user data (' + location.pathname.slice(0, 40) + ')'); } catch (e) {} }
  }

  function cookie(name) {
    var m = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]*)'));
    return m ? m[1] : '';
  }

  // A request made in the page with the page's own fetch (so TikTok's code on the page adds what it adds), with the
  // msToken cookie and, when asked and the page has it, the X-Bogus signature from TikTok's own signer
  // (window.byted_acrawler.frontierSign, as the TikTok-Api project does). Answers B.apiReply(id, http, text, how).
  window.__tlApi = function (id, method, url, body, sign) {
    try { checkCap(); } catch (e) {}
    var how = [];
    var chat = dataKind(url) === 'chat-send';
    if (chat) { ownChat++; setTimeout(function () { if (chat) { chat = false; ownChat--; } }, 10000); }   // one that is never answered (Java waits 9 s)
    function reply(code, text) { if (chat) { chat = false; ownChat--; } try { B.apiReply(String(id), code, String(text || '').slice(0, 3000000), how.join(' ')); } catch (e) {} }
    try {
      if (url.indexOf('msToken=') < 0) {
        var t = cookie('msToken');
        if (t) { url += (url.indexOf('?') < 0 ? '?' : '&') + 'msToken=' + t; how.push('token'); }
      }
      // Round 24 (sign 2, the chat request): when TikTok's own code has wrapped the page's fetch, it signs the request itself,
      // body and all, as it does for the page's own; the phone's own signature is added only when it has not.
      var wrapped = window.fetch !== ourFetch;
      if (sign === 2) how.push(wrapped ? 'page-signed' : 'not-wrapped');
      if (sign && !(sign === 2 && wrapped) && url.indexOf('X-Bogus=') < 0 && window.byted_acrawler && typeof window.byted_acrawler.frontierSign === 'function') {
        try {
          var sg = window.byted_acrawler.frontierSign(url);
          var xb = sg && (sg['X-Bogus'] || sg.x_bogus);
          if (xb) { url += '&X-Bogus=' + encodeURIComponent(xb); how.push('signed'); }
        } catch (e) { how.push('sign-failed'); }
      }
      if (Object.keys(own).length > 50) own = {};     // a wrapper that changed the address: never kept for long
      own[bare(url)] = 1;
      var init = { method: method, credentials: 'include' };
      if (method === 'POST') {
        // Round 24: a JSON body is said as one (TikTok's page sends chat as JSON).
        init.headers = { 'Content-Type': (body || '').charAt(0) === '{' ? 'application/json; charset=UTF-8' : 'application/x-www-form-urlencoded; charset=UTF-8' };
        init.body = body || '';
        // tiktok.com's own POSTs carry the tt_csrf_token cookie as a header. Same site only: on webcast.tiktok.com an
        // extra header would need a CORS check the chat request does not get.
        if (url.indexOf('https://www.tiktok.com/') === 0) {
          var csrf = cookie('tt_csrf_token');
          if (csrf) { init.headers['tt-csrf-token'] = csrf; how.push('csrf'); }
        }
      }
      window.fetch(url, init).then(function (r) {
        r.text().then(function (t) { reply(r.status, t); }, function () { reply(r.status, ''); });
      }, function (e) { how.push('network'); reply(0, String(e)); });
    } catch (e) { how.push('error'); reply(-1, String(e)); }
  };

  // Where an element is, for a real tap from Java: its centre in CSS pixels and the visible page's size in CSS pixels
  // (Java turns that into the WebView's own pixels).
  function where(el) {
    if (!el) return null;
    try { el.scrollIntoView({ block: 'center' }); } catch (e) {}
    var r = el.getBoundingClientRect(), vv = window.visualViewport;
    return { x: r.left + r.width / 2 - (vv ? vv.offsetLeft : 0), y: r.top + r.height / 2 - (vv ? vv.offsetTop : 0),
      w: r.width, h: r.height, vw: vv ? vv.width : window.innerWidth, vh: vv ? vv.height : window.innerHeight };
  }

  // Round 24 (C1): the box one types in on TikTok's live page. As of December 2026 (several public projects, not seen from here):
  //   <div data-e2e="live-chat-input-container"> <div data-e2e="room-chat-input-field" contenteditable="plaintext-only"> ...
  //   <... data-e2e="room-chat-send-btn">
  // The old rule took the first match in the page, which was the frame around the box: the words went into a frame, so
  // nothing could be sent. Now only something one can really type in counts, the named box first, one that is laid out first.
  var FIELDS = ['[data-e2e="room-chat-input-field"]', '[data-e2e*="chat-input"]', '[data-e2e="comment-input"]', '[data-e2e*="comment-input"]'];
  function canType(el) {
    if (el.tagName === 'TEXTAREA' || (el.tagName === 'INPUT' && /^(text)?$/i.test(el.type || ''))) return !el.disabled && !el.readOnly;
    var ce = el.getAttribute('contenteditable');
    return ce !== null && ce.toLowerCase() !== 'false';
  }
  function laidOut(el) { var r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0; }
  function chatBox() {
    var first = null, i, j, k;
    for (i = 0; i < FIELDS.length; i++) {
      var els = document.querySelectorAll(FIELDS[i]);
      for (j = 0; j < els.length; j++) {
        var in_ = canType(els[j]) ? [els[j]] : els[j].querySelectorAll('[contenteditable], textarea, input');
        for (k = 0; k < in_.length; k++) {
          if (!canType(in_[k])) continue;
          if (laidOut(in_[k])) return in_[k];
          if (!first) first = in_[k];
        }
      }
    }
    if (first) return first;
    // None of the known names: whatever the page lets one type in, but never its search or a private message.
    var any = document.querySelectorAll('[contenteditable], textarea');
    for (i = 0; i < any.length; i++) {
      if (canType(any[i]) && laidOut(any[i]) && !any[i].closest('[data-e2e*="search"], form[action*="search"], [data-e2e*="message-input"]')) return any[i];
    }
    return null;
  }
  // The box is there by name but one cannot type in it (signed out, chat closed for this account): what it says.
  function closedBox() {
    var f = document.querySelector(FIELDS[0]);
    if (!f) return null;
    var p = f.getAttribute('placeholder') || f.getAttribute('data-placeholder') || f.getAttribute('aria-label') || f.textContent || '';
    return p.replace(/\s+/g, ' ').trim().slice(0, 80);
  }
  function boxText(box) { return (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT' ? box.value || '' : box.textContent || '').replace(/\u00a0/g, ' ').trim(); }
  // The send button that belongs to the box: TikTok's own name first; else one near the box that says send. Never a gift button.
  function sendBtn(box) {
    var b = document.querySelectorAll('[data-e2e="room-chat-send-btn"]');
    for (var i = 0; i < b.length; i++) if (laidOut(b[i])) return b[i];
    for (var k = 0, up = box.parentElement; k < 6 && up; k++, up = up.parentElement) {
      var c = up.querySelectorAll('[data-e2e*="post"], [data-e2e*="send"], button[type="submit"], [aria-label*="send" i], [class*="SendButton"], [class*="PostButton"]');
      for (var j = 0; j < c.length; j++) {
        var t = (c[j].getAttribute('data-e2e') || '') + ' ' + (c[j].getAttribute('aria-label') || '') + ' ' + (typeof c[j].className === 'string' ? c[j].className : '');
        if (!/gift|coin|recharge|share|rose/i.test(t) && laidOut(c[j])) return c[j];
      }
    }
    return null;
  }
  function typeInto(box, text) {
    box.focus();
    if (box.tagName !== 'TEXTAREA' && box.tagName !== 'INPUT') {
      // Only while the box really has the focus: "select all" would otherwise mean the whole page.
      if (document.activeElement !== box && !(document.activeElement && box.contains(document.activeElement))) return;
      document.execCommand('selectAll', false, null);
      if (text) document.execCommand('insertText', false, text); else document.execCommand('delete', false, null);
    } else {
      var set = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(box), 'value');
      if (set && set.set) set.set.call(box, text); else box.value = text;
      box.dispatchEvent(new Event('input', { bubbles: true }));
    }
  }
  // A short message TikTok shows after a send ("You're sending messages too fast"...): its words, cut to 100.
  // Round 24: only one that shows, and not one that stood there before the message was typed (toastBefore).
  var toastBefore = '';
  function toastText() {
    var els = document.querySelectorAll('[role="alert"], [class*="toast" i], [class*="Toast"], [class*="tip-content"], [data-e2e*="toast"]');
    for (var i = 0; i < els.length; i++) {
      var t = (els[i].textContent || '').replace(/\s+/g, ' ').trim();
      if (t && t.length < 200 && t.slice(0, 100) !== toastBefore && laidOut(els[i])) return t.slice(0, 100);
    }
    return '';
  }

  // ---- review fixes: each helper below answers its asker by id (B.answer), so a late answer to an earlier ask is never
  // read as a later one's, and acts only on the page it was asked for: the creator's own live page (chat) or profile
  // page (follow). On any other page it types, clicks and measures nothing.
  function answer(id, o) { try { B.answer(String(id), JSON.stringify(o)); } catch (e) {} }
  function handle(u) { return String(u || '').replace(/^@+/, '').toLowerCase(); }
  function pathIs(want) {
    var p = location.pathname || '';
    try { p = decodeURIComponent(p); } catch (e) {}
    return p.replace(/\/+$/, '').toLowerCase() === want;
  }
  function onLiveOf(u) { var h = handle(u); return !!h && pathIs('/@' + h + '/live'); }
  function onProfileOf(u) { var h = handle(u); return !!h && pathIs('/@' + h); }

  // Types the message into this creator's live chat box (execCommand: the page sees real input events) and says where
  // the box and its send button are, so Java can press Enter or tap Send with real (trusted) input.
  // Round 24: also what it typed into (names and sizes, for the log), whether all of it went in, and "hidden" (nothing typed)
  // when the page has the box but does not lay it out at this page size.
  window.__tlChatPrep = function (id, text, u) {
    var out = { box: false, page: onLiveOf(u) };
    try {
      if (!out.page) { answer(id, out); return; }         // not this creator's live: nothing is typed
      var vv = window.visualViewport;
      out.starts = chatStarts;
      toastBefore = ''; toastBefore = toastText();
      out.vw = Math.round(vv ? vv.width : window.innerWidth); out.vh = Math.round(vv ? vv.height : window.innerHeight);
      var box = chatBox();
      if (!box) {
        var off = closedBox();
        if (off !== null) { out.off = true; out.says = off; }
        out.login = !!document.querySelector('[data-e2e="top-login-button"], [data-e2e*="login-button"], a[href*="/login"]');
      } else {
        out.box = true;
        out.name = (box.getAttribute('data-e2e') || box.tagName).slice(0, 40) + ' ' + (box.getAttribute('contenteditable') || '');
        if (!laidOut(box)) { out.hidden = true; answer(id, out); return; }
        typeInto(box, text);
        var got = boxText(box);
        out.typed = got.length;
        out.same = got.replace(/\s+/g, ' ') === String(text).replace(/\s+/g, ' ').trim();
        out.at = where(box);
        var b = sendBtn(box);
        if (b) { out.send = where(b); out.sendName = (b.getAttribute('data-e2e') || b.tagName).slice(0, 40); }
        try { box.focus(); } catch (e) {}
      }
    } catch (e) { out.error = String(e).slice(0, 80); }
    answer(id, out);
  };

  // How much text is left in the chat box (0 = it went, -1 no box, -2 not this creator's live) and any message TikTok
  // showed. Round 24: a check that came up meanwhile is seen here (and told to Java first), so no next way touches it.
  window.__tlChatLeft = function (id, u) {
    if (!onLiveOf(u)) { answer(id, { n: -2 }); return; }
    try { checkCap(); } catch (e) {}
    var box = chatBox();
    answer(id, { n: box ? boxText(box).length : -1, toast: toastText() });
  };

  // Where the send button is right now (for a real tap), only while the box on this creator's live still holds text.
  window.__tlChatSend = function (id, u) {
    if (!onLiveOf(u)) { answer(id, { n: -2 }); return; }
    try { checkCap(); } catch (e) {}
    var box = chatBox(), out = { n: box ? boxText(box).length : -1 };
    if (box && out.n > 0) { var b = sendBtn(box); if (b) out.send = where(b); }
    answer(id, out);
  };

  // Round 24: takes the words out of the box again (before the phone asks TikTok itself, so the page can never send them
  // later as well). Answers how much text is left (0 = empty).
  window.__tlChatClear = function (id, u) {
    if (!onLiveOf(u)) { answer(id, { n: -2 }); return; }
    var box = chatBox();
    try { if (box) typeInto(box, ''); } catch (e) {}
    answer(id, { n: box ? boxText(box).length : 0 });
  };

  // Round 24: whether these words came over the live's chat socket in the last ms: "own" when TikTok says they are this
  // account's (its handle), "other" when every such line names somebody else, "words" when a line does not say who.
  window.__tlChatSeen = function (id, text, me, ms) {
    var t = String(text).trim(), h = handle(me), from = Date.now() - (Number(ms) || 0), r = 'no';
    for (var i = 0; i < wsLast.length; i++) {
      if (wsLast[i][0] < from || wsLast[i][2].trim() !== t) continue;
      var who = handle(wsLast[i][1]);
      if (h && who === h) { r = 'own'; break; }
      if (!who || !h) r = 'words'; else if (r === 'no') r = 'other';
    }
    answer(id, { seen: r });
  };

  // The last way: one event from script (TikTok's page may ignore it: it is not real input): a click on the send button, or
  // the Enter key when there is none. Only ever one of the two (round 24): a page that takes the key keeps the words in its
  // box until TikTok answers, and a click right after it would have posted them a second time. Says whether it did anything
  // (nothing on another page, with an empty box, while a check shows, or once the page has started a chat request since
  // {@code starts}, the count __tlChatPrep gave).
  window.__tlChatSynth = function (id, u, starts) {
    var did = false;
    try {
      var box = onLiveOf(u) && !capNow() && Number(starts) === chatStarts ? chatBox() : null;
      if (box && boxText(box) !== '') {
        did = true;
        var b = sendBtn(box);
        if (b) b.click();
        else {
          box.focus();
          var ev = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true };
          box.dispatchEvent(new KeyboardEvent('keydown', ev));
          box.dispatchEvent(new KeyboardEvent('keypress', ev));
          box.dispatchEvent(new KeyboardEvent('keyup', ev));
        }
      }
    } catch (e) {}
    answer(id, { did: did });
  };

  // The profile page's own follow button: only on this account's own page (/@name), never a button in a list of other
  // accounts (suggested, recommended, user cards, the side bar), and, when the page names the account
  // (data-e2e="user-title"), the button next to that name. Null when that cannot be told apart.
  var FOLLOW_SEL = '[data-e2e="follow-button"], [data-e2e="unfollow-button"]';
  function inOtherList(el) {
    for (var up = el.parentElement, k = 0; up && k < 14; up = up.parentElement, k++) {
      var t = ((up.getAttribute && up.getAttribute('data-e2e')) || '') + ' ' + (typeof up.className === 'string' ? up.className : '');
      if (/suggest|recommend|user-?card|side-?nav|sidebar|following-account|you-may|similar/i.test(t)) return true;
    }
    return false;
  }
  function profileFollowBtn(u) {
    if (!onProfileOf(u)) return null;
    var all = document.querySelectorAll(FOLLOW_SEL), cands = [];
    for (var i = 0; i < all.length; i++) if (!inOtherList(all[i])) cands.push(all[i]);
    if (!cands.length) return null;
    var title = document.querySelector('[data-e2e="user-title"]');
    if (!title) return cands.length === 1 ? cands[0] : null;
    for (var up = title.parentElement, k = 0; up && k < 8; up = up.parentElement, k++) {
      for (var j = 0; j < cands.length; j++) if (up.contains(cands[j])) return cands[j];
    }
    return null;
  }
  function btnText(b) { return (b.textContent || '').replace(/\s+/g, ' ').trim(); }

  // What the profile's own follow button says and where it is. B.answer(id, {page, found, text, e2e, at}).
  window.__tlFollowState = function (id, u) {
    var out = { page: onProfileOf(u), found: false };
    try {
      var b = profileFollowBtn(u);
      if (b) { out.found = true; out.text = btnText(b).slice(0, 30); out.e2e = b.getAttribute('data-e2e') || ''; out.at = where(b); }
    } catch (e) {}
    answer(id, out);
  };
  // Clicks the profile's own button only while it says Follow (checked in the same moment). B.answer(id, {clicked}).
  // A click that threw part way still counts as clicked (it may have reached the page).
  window.__tlFollowClick = function (id, u) {
    var clicked = false;
    try {
      var b = profileFollowBtn(u);
      if (b && (b.getAttribute('data-e2e') || '') !== 'unfollow-button' && /^follow( back)?$/i.test(btnText(b))) { clicked = true; b.click(); }
    } catch (e) {}
    answer(id, { clicked: clicked });
  };

  // A request made with the page's own XMLHttpRequest, so the page adds its usual parameters.
  // Round 23 (Tj's log of 2026-12-24: every repeat failed as XMLHttpRequest and then worked with fetch): once that has
  // happened on a page, its next repeats go with fetch at once, so each one asks TikTok once, not twice.
  var getByFetch = false;
  window.__tlGet = function (id, url) {
    // Round 16 (F16, Tj's log: every feed repeat answered status 0): once, the same address with fetch (no new signing,
    // no new parameters). Its answer is harvested like the page's own; Java hears its status marked 'fetch' for the log.
    // Never through the hooked fetch: a 403 there would start the phone's shared pause (second review M2).
    function byFetch() {
      if (!origFetch) { try { B.reply(id, 0, ''); } catch (e) {} return; }
      try {
        origFetch.call(window, url, {credentials: 'include'}).then(function (r) {
          getByFetch = true;
          r.text().then(function (t) {
            try { B.seen(String(url)); var dk = dataKind(url); if (dk) sendData(dk, url, t); harvest(t, url, r.status); } catch (e) {}
            try { B.reply(id, r.status, 'fetch'); } catch (e) {}
          }, function () { try { B.reply(id, r.status, 'fetch'); } catch (e) {} });
        }, function () { try { B.reply(id, 0, 'fetch'); } catch (e) {} });
      } catch (e) { try { B.reply(id, 0, ''); } catch (e2) {} }
    }
    try {
      if (getByFetch) { byFetch(); return; }
      var x = new XMLHttpRequest();
      x.open('GET', url, true);
      x.withCredentials = true;
      x.__tlMine = 1;
      x.onload = function () { try { B.reply(id, x.status, ''); } catch (e) {} };
      x.onerror = byFetch;
      x.send();
    } catch (e) { try { B.reply(id, -1, String(e)); } catch (e2) {} }
  };

  // Ask the page for more: scroll down and press the down arrow (the LIVE page moves to the next live on it).
  // switchLive 0 (round 11, the phone replays TikTok's feed itself and the last ask brought new lives): scrolling only, the
  // page stays on its live (moving loads a whole room: its data, its chat socket, a player). Search pages call it bare.
  window.__tlMore = function (switchLive) {
    try { checkCap(); } catch (e) {}
    try {
      window.scrollTo(0, document.body.scrollHeight);
      var els = document.querySelectorAll('[class*="feed"], [class*="Feed"], [data-e2e*="feed"], main');
      for (var i = 0; i < els.length; i++) { try { els[i].scrollTop = els[i].scrollHeight; } catch (e) {} }
      if (switchLive === 0 || switchLive === false) return;
      var ev = { key: 'ArrowDown', code: 'ArrowDown', keyCode: 40, which: 40, bubbles: true };
      document.dispatchEvent(new KeyboardEvent('keydown', ev));
      (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', ev));
      var btn = document.querySelector('[data-e2e="arrow-down"], [aria-label*="next" i], [class*="ArrowDown"], [class*="arrow-down"]');
      if (btn) btn.click();
    } catch (e) {}
  };
})();
