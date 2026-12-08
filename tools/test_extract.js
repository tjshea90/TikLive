// node tools/test_extract.js : checks the room extractor used by the Discover companion on SYNTHETIC JSON shapes (no real data).
const { extractRooms, shape } = require("../discover/src/main/assets/tiklive-ext/rooms.js");
const assert = require("assert");
// webcast-feed-like
const feed = { status_code: 0, data: [ { data: { id_str: "1", title: "Cooking pasta", user_count: 1234, owner: { display_id: "chef_ann", nickname: "Ann" }, stream_url: { flv_pull_url: {} } } },
  { data: { id_str: "2", title: "Chess", stats: { user_count: 55 }, owner: { display_id: "gm.bob", nickname: "Bob" } } },
  { data: { id_str: "3", title: "dup", user_count: 1, owner: { display_id: "CHEF_ANN" } } } ] };
let r = extractRooms(feed);
assert.deepStrictEqual(r.map(x => x.user), ["chef_ann", "gm.bob"]);
assert.strictEqual(r[0].viewers, 1234); assert.strictEqual(r[1].viewers, 55); assert.strictEqual(r[0].title, "Cooking pasta");
// camelCase page-state-like
r = extractRooms({ list: [ { roomId: "9", title: "Hi", liveRoomStats: { userCount: 7 }, owner: { uniqueId: "zed" } } ] });
assert.strictEqual(r.length, 1); assert.strictEqual(r[0].user, "zed"); assert.strictEqual(r[0].viewers, 7);
// string counts
r = extractRooms({ a: { room_id: "5", user_count_str: "1.5K", owner: { unique_id: "k1" } } });
assert.strictEqual(r[0].viewers, 1500);
// things that must NOT be rooms
assert.strictEqual(extractRooms({ owner: { display_id: "someone" } }).length, 0);            // owner without room markers
assert.strictEqual(extractRooms({ title: "x", owner: { display_id: "bad name!" } }).length, 0); // invalid username
assert.strictEqual(extractRooms({ title: "x", owner: "string" }).length, 0);
assert.strictEqual(extractRooms(null).length, 0);
assert.strictEqual(extractRooms([[[[[[[[[[[[{ room_id: 1, owner: { display_id: "deep" } }]]]]]]]]]]]]).length, 0); // depth guard
// shape shows keys only, never values
const s = shape({ data: [ { owner: { display_id: "SECRET_VALUE" }, n: 5 } ] }, 0);
assert(!s.includes("SECRET_VALUE")); assert(s.includes("display_id"));
console.log("extractor OK:", s);
