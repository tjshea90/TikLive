// Reads the live cards the page shows: any link to /@name/live plus the text near it. Read-only; no clicks, no scrolling.
(function () {
  var LINK = /\/@([A-Za-z0-9._]{1,64})\/live(?:[/?#]|$)/;
  var last = "", timer = null;

  function scan() {
    var found = {}, out = [];
    var as = document.querySelectorAll('a[href*="/@"]');
    for (var i = 0; i < as.length && out.length < 80; i++) {
      var m = LINK.exec(as[i].getAttribute("href") || "");
      if (!m) continue;
      var user = m[1], k = user.toLowerCase();
      if (found[k]) continue;
      found[k] = 1;
      var card = as[i];
      for (var up = 0; up < 4 && card.parentElement && (card.innerText || "").length < 20; up++) card = card.parentElement;
      var lines = (card.innerText || "").split("\n").map(function (s) { return s.trim(); }).filter(Boolean);
      var title = lines.filter(function (s) { return s.toLowerCase() !== user.toLowerCase() && !/^[\d.,]+\s*[KkMm]?$/.test(s) && s.length > 2; })[0] || "";
      out.push({ user: user, nick: "", title: title.slice(0, 120), viewers: 0 });
    }
    var sig = out.map(function (r) { return r.user; }).join(",");
    if (sig !== last) { last = sig; browser.runtime.sendMessage({ type: "dom", rooms: out }); }
  }

  function later() { if (!timer) timer = setTimeout(function () { timer = null; try { scan(); } catch (e) {} }, 1500); }
  try { new MutationObserver(later).observe(document.documentElement, { childList: true, subtree: true }); } catch (e) {}
  later();
})();
