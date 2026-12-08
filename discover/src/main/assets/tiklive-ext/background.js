// Reads the JSON that TikTok's own page already fetched (feed / search / following) and hands the rooms to the app.
// Passive: the response is copied, never altered or delayed. Every part is in try/catch: a failure here must never break the page.
var INTERESTING = /\/(webcast|api)\/.*(feed|live|room|search|recommend|follow|discover)/i;

function toApp(msg) {
  try { browser.runtime.sendNativeMessage("tiklive", msg); } catch (e) { /* app not listening */ }
}

try {
  browser.webRequest.onBeforeRequest.addListener(function (details) {
    if (details.method !== "GET" && details.method !== "POST") return;
    if (!INTERESTING.test(details.url)) return;
    var path = details.url.split("?")[0].replace(/^https?:\/\/[^/]+/, "");
    try {
      var filter = browser.webRequest.filterResponseData(details.requestId);
      var chunks = [], size = 0;
      filter.ondata = function (e) {
        if (size < 3 * 1024 * 1024) { chunks.push(e.data); size += e.data.byteLength; }
        filter.write(e.data);                // pass through immediately, unchanged
      };
      filter.onstop = function () {
        try { filter.disconnect(); } catch (e) {}
        try {
          var dec = new TextDecoder("utf-8"), text = "";
          for (var i = 0; i < chunks.length; i++) text += dec.decode(chunks[i], { stream: true });
          if (text.charAt(0) !== "{" && text.charAt(0) !== "[") return;      // not JSON (images, html, ...)
          var json = JSON.parse(text);
          var rooms = TikLiveRooms.extractRooms(json);
          toApp({ type: "debug", line: "net " + path + " " + size + "B -> " + rooms.length + " rooms" + (rooms.length ? "" : "  shape " + TikLiveRooms.shape(json, 0).slice(0, 260)) });
          if (rooms.length) toApp({ type: "rooms", via: "net", rooms: rooms });
        } catch (e) { toApp({ type: "debug", line: "net " + path + " parse error " + e }); }
      };
    } catch (e) { toApp({ type: "debug", line: "filterResponseData failed: " + e }); }
  }, { urls: ["*://*.tiktok.com/*", "*://*.tiktokv.com/*", "*://*.tiktokv.us/*"], types: ["xmlhttprequest"] }, ["blocking"]);
} catch (e) { toApp({ type: "debug", line: "webRequest unavailable: " + e }); }

// the page's cards (anchors to /@name/live) found by content.js
browser.runtime.onMessage.addListener(function (m) {
  if (m && m.type === "dom") {
    toApp({ type: "debug", line: "dom " + m.rooms.length + " cards" });
    if (m.rooms.length) toApp({ type: "rooms", via: "dom", rooms: m.rooms });
  }
});
toApp({ type: "debug", line: "extension started" });
