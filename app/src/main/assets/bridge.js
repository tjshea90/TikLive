// TikLive phone helper: runs inside tiktok.com in a hidden WebView on the phone (never on the tablet; signed out unless the owner signs in by hand on the phone).
// It copies TikTok's own LIVE room data out of the page: every JSON answer the page gets (feed, search, room
// details) and the data baked into the page. It sends nothing to TikTok by itself except, on the helper's request,
// a repeat of a feed request the page already made (the page signs it as it signs its own).
(function () {
  if (window.__tlInstalled) return;
  window.__tlInstalled = true;
  var B = window.TLBridge;
  if (!B) return;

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

  function harvestObj(j, src) {
    var out = [];
    walk(j, 0, out);
    if (out.length) { try { B.rooms(JSON.stringify(out), String(src || '')); } catch (e) {} }
  }

  function isFeed(src) { return /webcast[^?]*feed/i.test(String(src || '')); }

  // A LIVE feed answer says where the next page starts (has_more, max_time, cursor, offset...). Hand that to Java,
  // so "more" asks for the NEXT page instead of the same one again.
  var PAGE_KEYS = ['has_more', 'max_time', 'min_time', 'cursor', 'next_cursor', 'offset', 'next_offset'];
  function feedPage(j, src) {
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
    if (n) { try { B.page(String(src), JSON.stringify(info)); } catch (e) {} }
  }

  function harvest(text, src) {
    if (!text || typeof text !== 'string' || text.length < 20) return;
    var c = text.charAt(0);
    if (c !== '{' && c !== '[') return;
    var feed = isFeed(src);
    if (!feed && text.indexOf('stream_url') < 0 && text.indexOf('liveRoom') < 0 && text.indexOf('user_count') < 0) return;
    var j;
    try { j = JSON.parse(text); } catch (e) { return; }
    if (feed) feedPage(j, src);
    harvestObj(j, src);
  }
  window.__tlHarvest = harvest;

  function interesting(u) { return /webcast|api-live|\/api\/|search|feed|room/i.test(String(u || '')); }

  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function (input, init) {
      var url = (typeof input === 'string') ? input : (input && input.url) || '';
      var p = origFetch.apply(this, arguments);
      if (interesting(url)) {
        p.then(function (r) {
          try {
            B.seen(String(url));
            r.clone().text().then(function (t) { harvest(t, url); }, function () {});
          } catch (e) {}
        }, function () {});
      }
      return p;
    };
  }

  var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (m, u) { this.__tlu = u; return XO.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function () {
    var x = this;
    if (interesting(x.__tlu)) {
      x.addEventListener('load', function () {
        try {
          B.seen(String(x.__tlu));
          if (x.responseType === '' || x.responseType === 'text') harvest(x.responseText, x.__tlu);
          else if (x.responseType === 'json' && x.response) { feedPage(x.response, x.__tlu); harvestObj(x.response, x.__tlu); }
        } catch (e) {}
      });
    }
    return XS.apply(this, arguments);
  };


  // ---- live chat, read from the page's own chat list (the page decides what it shows signed out or signed in) ----
  // The selectors are guesses (TikTok's real chat DOM was never seen from here). With none matching, the phone log gets
  // the chat-like class / data-e2e NAMES on the page (never message text), so they can be pinned next round.
  var CHAT_SEL = '[data-e2e="chat-message"], [data-e2e*="chat-message"], [data-e2e*="chat-item"], [data-e2e*="comment-item"], '
    + '[class*="DivChatMessage"], [class*="ChatMessage"], [class*="chat-message"], [class*="ChatItem"], [class*="CommentItem"], '
    + '[class*="Chat"][class*="Item"]';
  var chatSeen = null, chatTimer = 0, chatObs = null, chatScope = null, chatLoggedZero = false, chatSaidFound = false;

  function chatText(el, q) {
    var n = el.querySelector(q);
    return n ? (n.textContent || '').trim() : '';
  }

  function chatScan() {
    chatTimer = 0;
    // The list the lines were in is gone (the page moved on): watch the whole page again until lines show up.
    if (chatScope && chatScope !== document.body && !document.body.contains(chatScope)) watch(document.body);
    var els = (chatScope && chatScope !== document.body ? chatScope : document).querySelectorAll(CHAT_SEL), found = 0;
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (chatSeen.has(el)) continue;
      // The same line can match through a parent: take the innermost match only. Never the box one types in.
      if (el.querySelector(CHAT_SEL)) continue;
      if (el.isContentEditable || el.querySelector('[contenteditable="true"], input, textarea')) continue;
      var nick = chatText(el, '[data-e2e*="name"], [data-e2e*="nick"], [class*="Nickname"], [class*="UserName"], [class*="nickname"]');
      var body = chatText(el, '[data-e2e*="content"], [data-e2e*="comment-text"], [class*="Content"], [class*="Comment"], [class*="comment"]');
      var all = (el.textContent || '').replace(/\s+/g, ' ').trim();
      if (!body) body = nick && all.indexOf(nick) === 0 ? all.slice(nick.length).replace(/^[\s:\uFF1A-]+/, '') : all;
      // Seen only once it had text: a line whose text fills in a moment later is read then, not lost.
      if (!body) continue;
      chatSeen.add(el);
      found++;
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
    chatObs.observe(node, { childList: true, subtree: true });
  }

  function chatStart() {
    if (!chatSeen) chatSeen = new WeakSet();
    if (!chatObs && document.body) watch(document.body);
    chatScan();
    // Nothing found: say so (the tablet shows "this live shows no chat"), and once which chat-like names the page
    // uses (names only, never message text), so the selectors above can be fixed from the phone's log.
    if (!chatLoggedZero && !document.querySelector(CHAT_SEL)) {
      chatLoggedZero = true;
      setTimeout(function () {
        if (document.querySelector(CHAT_SEL)) return;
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

  // Sends a chat message through the page's own chat box (only works when the phone is signed in on its page), and
  // says what happened: sent (the box emptied), typed (typed, but the box did not empty), no-box, not-signed-in.
  window.__tlSay = function (text) {
    function say(r) { try { B.sayResult(r); } catch (e) {} }
    try {
      var box = document.querySelector('[data-e2e="comment-input"] [contenteditable], [data-e2e*="chat-input"] [contenteditable], [data-e2e*="chat-input"], [data-e2e*="comment-input"], div[contenteditable="true"], textarea');
      if (!box) {
        var login = document.querySelector('[data-e2e="top-login-button"], [data-e2e*="login-button"], a[href*="/login"]');
        say(login ? 'not-signed-in' : 'no-box');
        return;
      }
      box.focus();
      if (box.isContentEditable) { document.execCommand('selectAll', false, null); document.execCommand('insertText', false, text); }
      else { var set = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(box), 'value'); if (set && set.set) set.set.call(box, text); else box.value = text; box.dispatchEvent(new Event('input', { bubbles: true })); }
      var ev = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true };
      box.dispatchEvent(new KeyboardEvent('keydown', ev));
      box.dispatchEvent(new KeyboardEvent('keyup', ev));
      setTimeout(function () {
        var left = box.isContentEditable ? (box.textContent || '') : (box.value || '');
        say(left.trim() === '' ? 'sent' : 'typed');
      }, 900);
    } catch (e) { say('failed'); }
  };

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
    var cap = document.querySelector('#captcha_container, .captcha_verify_container, [class*="captcha-verify"], [id*="captcha-verify"]');
    try { B.state(cap ? 'captcha' : 'ok', String(location.href)); } catch (e) {}
  };

  // A request made with the page's own XMLHttpRequest, so the page adds its usual parameters.
  window.__tlGet = function (id, url) {
    try {
      var x = new XMLHttpRequest();
      x.open('GET', url, true);
      x.withCredentials = true;
      x.onload = function () { try { B.reply(id, x.status, ''); } catch (e) {} };
      x.onerror = function () { try { B.reply(id, 0, ''); } catch (e) {} };
      x.send();
    } catch (e) { try { B.reply(id, -1, String(e)); } catch (e2) {} }
  };

  // Ask the page for more: scroll down and press the down arrow (the LIVE page moves to the next live on it).
  window.__tlMore = function () {
    try {
      window.scrollTo(0, document.body.scrollHeight);
      var els = document.querySelectorAll('[class*="feed"], [class*="Feed"], [data-e2e*="feed"], main');
      for (var i = 0; i < els.length; i++) { try { els[i].scrollTop = els[i].scrollHeight; } catch (e) {} }
      var ev = { key: 'ArrowDown', code: 'ArrowDown', keyCode: 40, which: 40, bubbles: true };
      document.dispatchEvent(new KeyboardEvent('keydown', ev));
      (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', ev));
      var btn = document.querySelector('[data-e2e="arrow-down"], [aria-label*="next" i], [class*="ArrowDown"], [class*="arrow-down"]');
      if (btn) btn.click();
    } catch (e) {}
  };
})();
