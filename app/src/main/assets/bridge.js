// TikLive phone helper: runs inside tiktok.com in a hidden WebView on the phone (never on the tablet, never logged in).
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
    return false;
  }

  function walk(o, depth, out) {
    if (o === null || o === undefined || depth > 14 || out.length >= 80) return;
    if (typeof o === 'string') {
      // Search answers carry each room as a JSON string (live_info.raw_data).
      if (o.length > 200 && o.charAt(0) === '{' && o.indexOf('stream_url') > 0) {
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
    if (!feed && text.indexOf('stream_url') < 0 && text.indexOf('liveRoom') < 0) return;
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

  // Data baked into the page, and whether TikTok is showing a "verify you are human" check.
  window.__tlScanPage = function () {
    ['SIGI_STATE', '__UNIVERSAL_DATA_FOR_REHYDRATION__', 'RENDER_DATA'].forEach(function (id) {
      var s = document.getElementById(id);
      if (!s) return;
      var t = s.textContent || '';
      if (id === 'RENDER_DATA') { try { t = decodeURIComponent(t); } catch (e) {} }
      harvest(t, 'page:' + id);
    });
    // Probe for a later chat feature: does a signed-out live page show its chat at all? Only counted, never read.
    if (/\/@[^/]+\/live/.test(location.pathname)) {
      var chat = document.querySelectorAll('[data-e2e="chat-message"], [data-e2e*="chat-message"], [class*="ChatMessage"], [class*="chat-message"]').length;
      try { B.note('chat lines on the live page: ' + chat); } catch (e) {}
    }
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
