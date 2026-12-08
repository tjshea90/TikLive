// Pure helpers (also run in node by tools/test_extract.js). No access to cookies, passwords or the DOM.
(function (root) {
  var NAME = /^[A-Za-z0-9._]{1,64}$/;

  function str(v) { return typeof v === "string" ? v : (typeof v === "number" ? String(v) : ""); }

  function viewersOf(o) {
    var c = [o.user_count, o.userCount, o.viewer_count, o.total_user, o.stats && o.stats.user_count, o.stats && o.stats.total_user,
             o.liveRoomStats && o.liveRoomStats.userCount];
    for (var i = 0; i < c.length; i++) if (typeof c[i] === "number" && c[i] >= 0) return Math.floor(c[i]);
    var s = str(o.user_count_str || (o.stats && o.stats.user_count_str));
    var m = s.match(/^([\d.]+)\s*([KkMm]?)/);
    if (m) { var n = parseFloat(m[1]); if (m[2]) n *= m[2].toLowerCase() === "m" ? 1e6 : 1e3; return Math.round(n); }
    return 0;
  }

  // a "room" = an object that names its owner (display_id / unique_id / uniqueId) AND looks like a room (id / stream / title / viewers)
  function roomOf(o) {
    var owner = o.owner || o.anchor || o.owner_info || o.liveRoomUserInfo && o.liveRoomUserInfo.user || o.author;
    if (!owner || typeof owner !== "object") return null;
    var name = str(owner.display_id || owner.unique_id || owner.uniqueId || owner.displayId);
    if (!NAME.test(name)) return null;
    var looksLikeRoom = o.room_id || o.id_str || o.roomId || o.stream_url || o.streamData || o.title !== undefined || o.user_count !== undefined || o.liveRoomStats;
    if (!looksLikeRoom) return null;
    return { user: name, nick: str(owner.nickname), title: str(o.title || o.room_title || "").slice(0, 120), viewers: viewersOf(o) };
  }

  function extractRooms(json) {
    var out = [], seen = {};
    (function walk(o, depth) {
      if (!o || typeof o !== "object" || depth > 9) return;
      if (Array.isArray(o)) { for (var i = 0; i < o.length && i < 400; i++) walk(o[i], depth + 1); return; }
      var r = roomOf(o);
      if (r) { var k = r.user.toLowerCase(); if (!seen[k]) { seen[k] = 1; out.push(r); } }
      for (var key in o) if (Object.prototype.hasOwnProperty.call(o, key)) walk(o[key], depth + 1);
    })(json, 0);
    return out;
  }

  // keys only (no values) so a debug log can show the structure without leaking personal data
  function shape(o, depth) {
    if (depth > 3 || o === null || typeof o !== "object") return typeof o === "object" ? "null" : typeof o;
    if (Array.isArray(o)) return "[" + (o.length ? shape(o[0], depth + 1) : "") + "]x" + o.length;
    var ks = Object.keys(o).slice(0, 14);
    return "{" + ks.map(function (k) { return k + ":" + shape(o[k], depth + 1); }).join(",") + "}";
  }

  var api = { extractRooms: extractRooms, shape: shape };
  if (typeof module !== "undefined" && module.exports) module.exports = api; else root.TikLiveRooms = api;
})(this);
