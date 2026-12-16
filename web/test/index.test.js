import { test } from "node:test";
import assert from "node:assert/strict";
import { validate, render, analysis, family, esc } from "../src/index.js";

test("validate keeps known fields and bounds, rejects junk", () => {
  const ok = validate({ day: "Sun 9 Nov 2026", tunes: [{ t: "21:06", name: "Cooley's", tune_id: "1", key: "E Dorian", tempo: 115, extra: "x" }] });
  assert.deepEqual(ok, { day: "Sun 9 Nov 2026", tunes: [{ t: "21:06", name: "Cooley's", tune_id: "1", key: "E Dorian", tempo: 115 }] });
  assert.equal(validate({ day: "d", tunes: [{ t: "1", name: "n", dance: "reel" }, { t: "2", name: "m", dance: "bogus" }] }).tunes.map((t) => t.dance).join(), "reel,");
  assert.deepEqual(validate({ day: "d", tunes: [{ t: "1", name: "n", tune_id: "x", tempo: 9999 }] }).tunes[0], { t: "1", name: "n" });
  const tune = { t: "1", name: "n" };
  assert.deepEqual(validate({ day: "d", tunes: [tune], session: { id: 8720, name: "Carroll's, Galway", x: 1 } }).session, { id: 8720, name: "Carroll's, Galway" });
  for (const junk of [{ id: "8720", name: "n" }, { id: 1 }, { id: -1, name: "n" }, "x"]) assert.equal(validate({ day: "d", tunes: [tune], session: junk }).session, undefined);
  for (const bad of [null, {}, { day: "d", tunes: [] }, { day: "d", tunes: [{ name: "n" }] }, { day: "d", tunes: Array(401).fill({ t: "1", name: "n" }) }]) {
    assert.throws(() => validate(bad), /400|Expected|needs/);
  }
});

test("render escapes and links", () => {
  const page = render({ day: "Sun", tunes: [{ t: "21:06", name: "<b>&", tune_id: "176" }, { t: "21:10", name: "No id", tempo: 110 }] });
  assert.match(page, /<a href="https:\/\/thesession.org\/tunes\/176">&lt;b&gt;&amp;<\/a>/);
  assert.match(page, /No id <small>\(110 bpm\)<\/small>/);
  assert.doesNotMatch(page, /<b>&/);
  assert.doesNotMatch(page, /sessions\//);
  assert.match(render({ day: "Sun", session: { id: 8720, name: "<i>" }, tunes: [{ t: "1", name: "n" }] }), /at <a href="https:\/\/thesession.org\/sessions\/8720">&lt;i&gt;<\/a> · 1 tune/);
  assert.equal(esc(`"'`), "&quot;&#39;");
  const og = render({ day: "Sun", session: { id: 1, name: "Carroll's" }, tunes: [{ t: "1", name: "n" }] }, "https://x");
  assert.match(og, /<title>Tunes heard at Carroll&#39;s, Sun · Tunestream<\/title>/);
  assert.match(og, /<meta property="og:title" content="Tunes heard at Carroll&#39;s, Sun">/);
  assert.match(render({ day: "Sun", tunes: [{ t: "1", name: "n" }] }), /<title>Tunes heard Sun · Tunestream<\/title>/);
  assert.match(og, /<meta property="og:description" content="1 tune · identified live with Tunestream"><meta property="og:image" content="https:\/\/x\/og.png">/);
  assert.match(og, /<a class="brand" href="\/"><svg class="mark"[^]*<\/svg><span>Tunestream<\/span><\/a><h1>/);
  assert.match(render({ day: "Sun", tunes: [{ t: "21:06", name: "x", dance: "jig" }] }), /class="pill" style="background:#60a5fa" title="jig">J</);
});

test("family maps a key to its key signature", () => {
  assert.deepEqual(["G major", "E minor", "A Dorian", "D Mixolydian", "E Dorian", "B minor", "F major", "Bb major", "F# minor", "junk"].map(family),
    ["G", "G", "G", "G", "D", "D", "F", "B♭", "A", null]);
});

test("analysis counts sets, types, keys and pace", () => {
  const tunes = [
    { t: "21:00", name: "a", dance: "reel", tempo: 110, key: "D major" }, { t: "21:03", name: "b", dance: "reel", tempo: 120, key: "G major" },
    { t: "21:10", name: "c", dance: "jig", tempo: 100, key: "D major" }, { t: "22:20", name: "d", dance: "jig", tempo: 104 },
  ];
  const html = analysis(tunes);
  assert.match(html, /<b>1 h 20 min<\/b><span>playing/);
  assert.match(html, /<b>3<\/b><span>sets/);
  assert.match(html, /Tunes by type<\/h2><div class="chart"><div class="pie">[^]*data-tip="Reel: 2">[^]*<li><i style="background:#4ade80"><\/i>Reel <b>2<\/b>/);
  assert.match(html, /Keys<\/h2>[^]*Tempo by type<\/h2>[^]*data-tip="Jig: 100–104 bpm, average 102"[^]*data-tip="Reel: 110–120 bpm, average 115"/); // keys before tempo, slowest type first
  assert.match(html, /<p class="axis"><span>90<\/span><span>110<\/span><span>130 bpm<\/span>/);
  assert.match(html, /<li><i style="background:#4ade80"><\/i>D <b>2<\/b><\/li><li><i style="background:#60a5fa"><\/i>G <b>1<\/b>/);
  assert.match(html, /data-tip="D major: 2">/);
  assert.doesNotMatch(html, /<li>[^<]*major/);
  assert.doesNotMatch(html, /Tempo over the evening/); // no type has five tempos
  const reels = Array.from({ length: 5 }, (_, i) => ({ t: `21:${10 + i}`, name: "r", dance: "reel", tempo: 110 + i }));
  const typed = analysis([...reels, { t: "22:30", name: "j", dance: "jig", tempo: 100 }, { t: "23:00", name: "j", dance: "jig", tempo: 100 }]);
  assert.match(typed, /<polyline stroke="#4ade80" points="[^"]*"><title>Reel<\/title><\/polyline><\/svg><ul class="legend"><li>[^]*Reel<\/li><\/ul>/);
  assert.doesNotMatch(typed, /<circle/);
  // tempos 110..114 average to 111,111.5,112,112.5,113: the smoothed line's y values are monotonic and span less than the raw ones
  const ys = typed.match(/<polyline stroke="[^"]*" points="([^"]*)"/)[1].split(" ").map((q) => Number(q.split(",")[1]));
  assert.ok(ys.every((v, i) => i === 0 || v < ys[i - 1]) && ys[0] - ys[4] < 30, ys.join());
  assert.doesNotMatch(typed, /stroke="#60a5fa"/);
  assert.match(html, /class="col" data-tip="21:00: 3 tunes · 2 reels, 1 jig"><b>3<\/b><i style="height:66.7%;background:#4ade80"><\/i><i style="height:33.3%;background:#60a5fa">/);
  assert.match(html, /data-tip="21:30: 0 tunes"/);
  assert.equal(analysis(tunes.slice(0, 1)), "");
});

test("testers page counts closed-test days and marks the steps", async () => {
  const { testers } = await import("../src/index.js");
  const t = { testers: 4, needed: 12, closedSince: null, days: 14 };
  const page = testers(t, new Date("2026-11-12"));
  assert.match(page, /mailto:thomas.oneill@gmail.com[^]*internaltest\/4701565063436166423/);
  assert.match(page, /data-tip="4 of 12 testers"[^]*width:33\.3%[^]*data-tip="0 of 14 days of closed testing"[^]*width:0\.0%/);
  assert.match(page, /<li class="done">[^]*Internal test[^]*<li class="now">[^]*Enough testers[^]*<li class="">[^]*Closed test/);
  const running = testers({ ...t, testers: 12, closedSince: "2026-11-01" }, new Date("2026-11-12"));
  assert.match(running, /data-tip="11 of 14 days[^]*<li class="done">[^]*Enough testers[^]*<li class="now">[^]*Closed test/);
  assert.match(testers({ ...t, testers: 12, closedSince: "2026-10-01" }, new Date("2026-11-12")), /14 of 14 days[^]*<li class="done">[^]*Closed test/);
});

test("PUT replaces the list for the right token only", async () => {
  const { default: worker } = await import("../src/index.js");
  const rows = {};
  const hits = {}, limit = async ({ key }) => ({ success: (hits[key] = (hits[key] ?? 0) + 1) <= 3 });
  const writes = {}, batch = async ([, count]) => [{}, { results: [{ n: (writes[count.net] = (writes[count.net] ?? 0) + 1) }] }];
  const env = { SHARE_WRITES: { limit }, DB: { batch, prepare: (sql) => ({ bind: (...a) => ({ net: a[1],
    run: async () => {
      if (sql.startsWith("INSERT")) { rows[a[0]] = { token: a[2], json: a[3] }; return { meta: { changes: 1 } }; }
      const ok = rows[a[1]]?.token === a[2]; if (ok) rows[a[1]].json = a[0]; return { meta: { changes: ok ? 1 : 0 } };
    },
  }) }) } };
  const body = (name) => JSON.stringify({ day: "Sun", tunes: [{ t: "21:06", name }] });
  const made = await (await worker.fetch(new Request("https://x/api/shares", { method: "POST", body: body("a") }), env)).json();
  const id = made.url.split("/").pop();
  assert.match(rows[id].token, /^[0-9a-f]{64}$/); // the hash is stored, not the token
  assert.notEqual(rows[id].token, made.token);
  const put = (token, b) => worker.fetch(new Request(`https://x/api/shares/${id}`, { method: "PUT", body: b, headers: { Authorization: `Bearer ${token}` } }), env);
  assert.equal((await put("wrong", body("b"))).status, 404);
  const ok = await put(made.token, body("c"));
  assert.equal(ok.status, 200);
  assert.equal((await ok.json()).url, made.url);
  assert.match(rows[id].json, /"c"/);
  // the fake allows three writes per key; a fourth from the same IPv6 /64 is refused, another network is not
  const post = (ip) => worker.fetch(new Request("https://x/api/shares", { method: "POST", body: body("d"), headers: { "cf-connecting-ip": ip } }), env);
  for (const ip of ["2001:db8:1:2::1", "2001:db8:1:2::2", "2001:db8:1:2:a:b:c:d"]) assert.equal((await post(ip)).status, 201);
  const refused = await post("2001:db8:1:2::9");
  assert.equal(refused.status, 429);
  assert.match(await refused.text(), /Too many shares/);
  assert.equal(Object.keys(rows).length, 4);
  assert.equal((await post("203.0.113.7")).status, 201);
});

test("label sheets: validation bounds answers, page escapes the embedded data", async () => {
  const { validateSheet, sheetPage } = await import("../src/label.js");
  const row = { t: "12:05", det: "Cooley's", det_id: "1", verdict: "wrong", name: "x", note: "", extra: 1 };
  assert.deepEqual(validateSheet({ rows: [row], done: true, notes: "n", title: "ignored" }), { rows: [{ t: "12:05", det: "Cooley's", det_id: "1", verdict: "wrong", name: "x", note: "" }], done: true, notes: "n" });
  for (const bad of [{}, { rows: [{ ...row, t: "1:99" }] }, { rows: [{ ...row, verdict: "maybe" }] }, { rows: [{ ...row, det_id: "x" }] }, { rows: [{ ...row, name: "a".repeat(201) }] }, { rows: Array(401).fill(row) }]) {
    assert.throws(() => validateSheet(bad));
  }
  const page = sheetPage("k".repeat(16), "a", { title: "<t>", span: "s", rows: [{ ...row, name: "</script><b>" }] });
  assert.doesNotMatch(page, /<\/script><b>/);
  assert.match(page, /<h1>&lt;t&gt;<\/h1>/);
});

test("every response carries the security headers, and pages have no inline script for the CSP to block", async () => {
  const { default: worker, render } = await import("../src/index.js");
  const { sheetPage } = await import("../src/label.js");
  const env = { SHARE_WRITES: { limit: async () => ({ success: true }) } };
  for (const path of ["/privacy", "/nope"]) {
    const res = await worker.fetch(new Request(`https://x${path}`), env);
    assert.match(res.headers.get("content-security-policy"), /script-src 'self';/);
    assert.equal(res.headers.get("x-content-type-options"), "nosniff");
  }
  const pages = [await (await worker.fetch(new Request("https://x/privacy"), env)).text(),
    render({ day: "Sun", tunes: [{ t: "21:00", name: "a" }] }),
    sheetPage("k".repeat(16), "a", { title: "t", span: "s", rows: [] })];
  for (const page of pages) for (const tag of page.match(/<script[^>]*>/g)) assert.match(tag, /src="\/[a-z-]+\.js"|type="application\/json"/, tag);
});

test("a network gets DAILY writes a day, then 429 until tomorrow", async () => {
  const { default: worker } = await import("../src/index.js");
  const counts = {};
  const env = { SHARE_WRITES: { limit: async () => ({ success: true }) }, DB: {
    batch: async ([, count]) => [{}, { results: [{ n: (counts[count.args.join()] = (counts[count.args.join()] ?? 0) + 1) }] }],
    prepare: () => ({ bind: (...args) => ({ args, run: async () => ({ meta: { changes: 1 } }) }) }),
  } };
  const post = (ip) => worker.fetch(new Request("https://x/api/shares", { method: "POST", body: JSON.stringify({ day: "Sun", tunes: [{ t: "21:00", name: "a" }] }), headers: { "cf-connecting-ip": ip } }), env);
  for (let i = 0; i < 300; i++) assert.equal((await post("203.0.113.7")).status, 201);
  const refused = await post("203.0.113.7");
  assert.equal(refused.status, 429);
  assert.match(await refused.text(), /today/);
  assert.equal((await post("203.0.113.8")).status, 201);
  assert.ok(Object.keys(counts).every((k) => !k.includes("203.0.113")), "the address itself is never stored");
});

test("share pages link to a report email naming the list", async () => {
  const { render } = await import("../src/index.js");
  assert.match(render({ day: "Sun", tunes: [{ t: "21:00", name: "a" }] }, "", "abcDEF2345"), /href="mailto:[^"?]+\?subject=Report%20tune%20list%20abcDEF2345">Report this list</);
  assert.doesNotMatch(render({ day: "Sun", tunes: [{ t: "21:00", name: "a" }] }), /Report this list/);
});
