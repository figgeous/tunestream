// tunestream share pages: a day's tune list posted by the app, served at a stable URL.
// POST /api/shares {day, session?:{id, name}, tunes:[{t, name, tune_id, key?, tempo?, dance?}]} -> {url, token}
// PUT /api/shares/<id> same body (Authorization: Bearer <token>) -> {url}; replaces the list, same link
// DELETE /api/shares/<id>  (Authorization: Bearer <token>)
// GET /s/<id> -> HTML

import { label } from "./label.js";

const SOURCE = "https://github.com/figgeous/tunestream";
const CONTACT = "thomas.oneill@gmail.com"; // already public on /testers; reports of abusive lists go here, removed with ../takedown.sh
const MAX_BODY = 100_000;
const MAX_TUNES = 400; // a long session with misdetections is well over 50
// The SHARE_WRITES binding (wrangler.toml) stops bursts per network and Cloudflare location; daily() caps a network's writes per day.
const DAILY = 300; // shares and edits per network per day: a pub full of phones behind one address stays well under
// An IPv6 client owns a whole /64, so the key is that prefix rather than the address.
const client = (req) => { const ip = req.headers.get("cf-connecting-ip") ?? ""; return ip.includes(":") ? ip.split("::")[0].split(":").slice(0, 4).join(":") : ip; };
const ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";

// Pages run only this origin's scripts (public/*.js); style attributes carry the chart sizes, hence unsafe-inline for styles.
const SECURITY = {
  "content-security-policy": "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; img-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
  "x-content-type-options": "nosniff",
  "referrer-policy": "strict-origin-when-cross-origin", // label URLs carry LABEL_KEY: other sites get the origin only
  "strict-transport-security": "max-age=31536000",
};

export default {
  async fetch(req, env) {
    const res = await route(req, env);
    for (const [k, v] of Object.entries(SECURITY)) res.headers.set(k, v);
    return res;
  },
};

async function route(req, env) {
    const url = new URL(req.url);
    const m = url.pathname.match(/^\/(?:(api\/shares)|(s))(?:\/([A-Za-z0-9]{10}))?\/?$/);
    try {
      if (m?.[1] && !(await env.SHARE_WRITES.limit({ key: client(req) })).success) throw fail(429, "Too many shares from this network, try again in a minute");
      if (m?.[1] && req.method === "POST" && !m[3]) return await create(req, env, url.origin);
      if (m?.[1] && req.method === "PUT" && m[3]) return await replace(req, env, url.origin, m[3]);
      if (m?.[1] && req.method === "DELETE" && m[3]) return await remove(req, env, m[3]);
      if (m?.[2] && req.method === "GET" && m[3]) return await page(env, m[3], url.origin);
      if (/^\/(api\/)?label\//.test(url.pathname)) return await label(req, env, url);
      if (url.pathname === "/" && req.method === "GET") return html(landing(), 200);
      if (url.pathname === "/privacy" && req.method === "GET") return html(privacy(), 200);
      if (url.pathname === "/credits" && req.method === "GET") return html(credits(), 200);
      if (url.pathname === "/testers" && req.method === "GET") return html(testers(), 200);
      return text("Not found", 404);
    } catch (e) {
      console.log(`${req.method} ${url.pathname} -> ${e.status ?? 500} ${e.message}`);
      return text(e.status ? e.message : "Server error", e.status ?? 500);
    }
}

async function create(req, env, origin) {
  await daily(req, env);
  const raw = await req.text();
  if (raw.length > MAX_BODY) throw fail(413, "Too large");
  const share = validate(parse(raw));
  const id = random(10), token = random(32);
  await env.DB.prepare("INSERT INTO shares (id, created, token, json) VALUES (?, ?, ?, ?)")
    .bind(id, Date.now(), await sha256(token), JSON.stringify(share)).run();
  return json({ url: `${origin}/s/${id}`, token }, 201);
}

async function replace(req, env, origin, id) {
  await daily(req, env);
  const raw = await req.text();
  if (raw.length > MAX_BODY) throw fail(413, "Too large");
  const share = validate(parse(raw));
  const r = await env.DB.prepare("UPDATE shares SET json = ? WHERE id = ? AND token = ? AND deleted = 0").bind(JSON.stringify(share), id, await sha256(bearer(req))).run();
  return r.meta.changes ? json({ url: `${origin}/s/${id}` }, 200) : text("Not found", 404);
}

/** Counts a write against the network's daily cap. Only today's rows exist, keyed by a hash of the day and the network. */
async function daily(req, env) {
  const day = new Date().toISOString().slice(0, 10);
  const [, row] = await env.DB.batch([
    env.DB.prepare("DELETE FROM share_writes WHERE day < ?").bind(day),
    env.DB.prepare("INSERT INTO share_writes (day, net, n) VALUES (?, ?, 1) ON CONFLICT (day, net) DO UPDATE SET n = n + 1 RETURNING n").bind(day, await sha256(day + client(req))),
  ]);
  if (row.results[0].n > DAILY) throw fail(429, "Too many shares from this network today, try again tomorrow");
}

async function remove(req, env, id) {
  const r = await env.DB.prepare("UPDATE shares SET deleted = 1, json = '{}' WHERE id = ? AND token = ? AND deleted = 0").bind(id, await sha256(bearer(req))).run();
  return r.meta.changes ? text("Deleted", 200) : text("Not found", 404);
}

async function page(env, id, origin) {
  const row = await env.DB.prepare("SELECT json FROM shares WHERE id = ? AND deleted = 0").bind(id).first();
  if (!row) return html(layout("Not found", "<p>This tune list was removed or never existed.</p>"), 404);
  return html(render(JSON.parse(row.json), origin, id), 200);
}

function parse(raw) {
  try { return JSON.parse(raw); } catch { throw fail(400, "Bad JSON"); }
}

/** Keeps only the fields the page shows, with bounded sizes; throws 400 on anything malformed. */
export function validate(body) {
  const str = (v, max) => (typeof v === "string" && v.length > 0 && v.length <= max) ? v : null;
  const day = str(body?.day, 40);
  if (!day || !Array.isArray(body.tunes) || body.tunes.length === 0 || body.tunes.length > MAX_TUNES) throw fail(400, `Expected day and 1-${MAX_TUNES} tunes`);
  const tunes = body.tunes.map((t) => {
    const name = str(t?.name, 120), time = str(t?.t, 5);
    if (!name || !time) throw fail(400, "Each tune needs t and name");
    const tune_id = typeof t.tune_id === "string" && /^\d{1,8}$/.test(t.tune_id) ? t.tune_id : null;
    const key = str(t.key, 20);
    const tempo = Number.isInteger(t.tempo) && t.tempo > 0 && t.tempo < 400 ? t.tempo : null;
    const dance = typeof t.dance === "string" && TYPES[t.dance] ? t.dance : null;
    return { t: time, name, ...(tune_id && { tune_id }), ...(key && { key }), ...(tempo && { tempo }), ...(dance && { dance }) };
  });
  // session is a thesession.org session the app looked up; the id makes the link, so the name can't point anywhere else
  const s = body.session;
  const session = Number.isInteger(s?.id) && s.id > 0 && s.id < 1e8 && str(s.name, 120) ? { id: s.id, name: s.name } : null;
  return { day, tunes, ...(session && { session }) };
}

// Same letters and colours as the app's history screen.
const TYPES = {
  reel: ["R", "#4ade80"], jig: ["J", "#60a5fa"], hornpipe: ["H", "#fbbf24"], polka: ["P", "#f472b6"], slide: ["S", "#a78bfa"],
  "slip jig": ["SJ", "#2dd4bf"], waltz: ["W", "#fb923c"], march: ["M", "#f87171"], barndance: ["B", "#a3e635"],
  strathspey: ["St", "#22d3ee"], mazurka: ["Mz", "#e879f9"], "three-two": ["3/2", "#818cf8"],
};
const pill = (dance) => dance ? `<span class="pill" style="background:${TYPES[dance][1]}" title="${esc(dance)}">${TYPES[dance][0]}</span>` : `<span class="pill none"></span>`;

export function render({ day, session, tunes }, origin = "", id = "") {
  const where = session ? `at <a href="https://thesession.org/sessions/${session.id}">${esc(session.name)}</a> · ` : "";
  const rows = tunes.map((t) => {
    const extra = [t.key, t.tempo && `${t.tempo} bpm`].filter(Boolean).join(", ");
    const name = t.tune_id ? `<a href="https://thesession.org/tunes/${t.tune_id}">${esc(t.name)}</a>` : esc(t.name);
    return `<li><span class="t">${esc(t.t)}</span>${pill(t.dance)}<span class="n">${name}${extra ? ` <small>(${esc(extra)})</small>` : ""}</span></li>`;
  }).join("\n");
  const n = `${tunes.length} ${tunes.length === 1 ? "tune" : "tunes"}`;
  // The venue is in the title (what a chat link preview shows), so the description doesn't repeat it.
  return layout(`Tunes heard ${session ? `at ${session.name}, ` : ""}${day}`, `<p class="count">${where}${n}</p>${analysis(tunes)}<ol>${rows}</ol>${id ? `<p class="note"><a href="mailto:${CONTACT}?subject=${encodeURIComponent(`Report tune list ${id}`)}">Report this list</a></p>` : ""}`, `${n} · identified live with Tunestream`, origin);
}

const minutes = (t) => { const [h, m] = t.split(":").map(Number); return h * 60 + m; };
const cap = (s) => s[0].toUpperCase() + s.slice(1);
const median = (a) => { const s = [...a].sort((x, y) => x - y); return s.length ? s[Math.floor(s.length / 2)] : null; };
const bars = (rows, max, label) => `<div class="bars">${rows.map(([name, n, color]) =>
  `<div class="bar"><span class="l">${esc(name)}</span><i style="width:${(100 * n / max).toFixed(1)}%;background:${color ?? "var(--accent)"}"></i><b>${label ? label(n) : n}</b></div>`).join("")}</div>`;

const PIE = ["#4ade80", "#60a5fa", "#fbbf24", "#f472b6", "#a78bfa", "#2dd4bf", "#fb923c", "#f87171", "#a3e635", "#22d3ee"];
const NOTE = { C: 0, D: 2, E: 4, F: 5, G: 7, A: 9, B: 11 };
const MODES = { major: 0, Mixolydian: 5, Dorian: 10, minor: 3 }; // semitones up to the relative major
const FIFTHS = ["C", "G", "D", "A", "E", "B", "F♯", "D♭", "A♭", "E♭", "B♭", "F"];
/** "E Dorian" -> its key signature named by the relative major, "D"; null when the key is not in that form. */
export function family(key) {
  const m = /^([A-G])([b#]?) (major|minor|Dorian|Mixolydian)$/.exec(key ?? "");
  if (!m) return null;
  const pc = (NOTE[m[1]] + (m[2] === "#" ? 1 : m[2] === "b" ? -1 : 0) + MODES[m[3]]) % 12;
  const fifths = FIFTHS.findIndex((n) => ({ C: 0, G: 7, D: 2, A: 9, E: 4, B: 11, "F♯": 6, "D♭": 1, "A♭": 8, "E♭": 3, "B♭": 10, F: 5 })[n] === pc);
  return FIFTHS[fifths];
}
/** The page script shows data-tip in a popover at the pointer, on hover or on tap. */
const tip = (text) => `data-tip="${esc(text)}"`;
const arc = (cx, cy, r0, r1, a0, a1) => {
  const p = (r, t) => `${(cx + r * Math.cos(t)).toFixed(2)},${(cy + r * Math.sin(t)).toFixed(2)}`, big = a1 - a0 > Math.PI ? 1 : 0;
  return `M${p(r1, a0)}A${r1},${r1} 0 ${big} 1 ${p(r1, a1)}L${p(r0, a1)}A${r0},${r0} 0 ${big} 0 ${p(r0, a0)}Z`;
};
/** Single-ring pie from [name, count, colour] rows with a legend. */
const pieChart = (rows) => {
  const total = rows.reduce((n, [, c]) => n + c, 0), C = 80;
  let a = -Math.PI / 2;
  const paths = rows.map(([name, n, color]) => { const b = a + 2 * Math.PI * n / total, d = arc(C, C, 0, 78, a, b); a = b; return `<path d="${d}" fill="${color}" ${tip(`${name}: ${n}`)}></path>`; }).join("");
  const legend = rows.map(([name, n, color]) => `<li><i style="background:${color}"></i>${esc(name)} <b>${n}</b></li>`).join("");
  return `<div class="chart"><div class="pie"><svg viewBox="0 0 160 160" width="160" height="160" role="img">${paths}</svg><ul>${legend}</ul></div></div>`;
};
/** Two-ring donut: inner ring is the key signature (hue), outer ring the keys within it (shade), named on hover. Legend lists the inner ring. */
const keyDonut = (keys) => {
  const fams = {};
  for (const [k, n] of keys) (fams[family(k) ?? "Other"] ??= []).push([k, n]);
  const rows = Object.entries(fams).map(([f, ks]) => [f, ks, ks.reduce((n, [, c]) => n + c, 0)]).sort((a, b) => b[2] - a[2]);
  const total = rows.reduce((n, [, , c]) => n + c, 0), C = 80;
  let a = -Math.PI / 2, paths = "";
  rows.forEach(([f, ks, n], i) => {
    const color = PIE[i % PIE.length], b = a + 2 * Math.PI * n / total;
    paths += `<path d="${arc(C, C, 0, 48, a, b)}" fill="${color}" ${tip(`${f}: ${n}`)}></path>`;
    let x = a;
    for (const [k, c] of ks.sort((p, q) => (MODES[p[0].split(" ")[1]] ?? 0) - (MODES[q[0].split(" ")[1]] ?? 0))) {
      const y = x + 2 * Math.PI * c / total, op = 1 - 0.22 * Object.keys(MODES).indexOf(k.split(" ")[1]);
      paths += `<path d="${arc(C, C, 52, 78, x, y)}" fill="${color}" fill-opacity="${op}" ${tip(`${k}: ${c}`)}></path>`;
      x = y;
    }
    a = b;
  });
  const legend = rows.map(([f, , n], i) => `<li><i style="background:${PIE[i % PIE.length]}"></i>${esc(f)} <b>${n}</b></li>`).join("");
  return `<div class="chart"><div class="pie"><svg viewBox="0 0 160 160" width="160" height="160" role="img" aria-label="Tunes by key signature">${paths}</svg><ul>${legend}</ul></div></div>`;
};
/** Stacked column per half hour: one segment per tune type (grey for untyped), tap or hover for the breakdown. */
const columns = (slots) => {
  const max = Math.max(...slots.map(([, l]) => l.length));
  const cols = slots.map(([t, l]) => {
    const parts = [...Object.keys(TYPES), ""].map((d) => [d, l.filter((x) => (x.dance ?? "") === d).length]).filter(([, n]) => n);
    const text = `${t}: ${l.length} ${l.length === 1 ? "tune" : "tunes"}` + (l.length ? " · " + parts.map(([d, n]) => `${n} ${d || "other"}${n > 1 && d ? "s" : ""}`).join(", ") : "");
    const segs = parts.map(([d, n]) => `<i style="height:${(100 * n / max).toFixed(1)}%;background:${d ? TYPES[d][1] : "var(--muted)"}"></i>`).join("");
    return `<div class="col" ${tip(text)}><b>${l.length || ""}</b>${segs}<span>${t}</span></div>`;
  }).join("");
  return `<div class="chart"><div class="cols">${cols}</div></div>`;
};
const MIN_SERIES = 5; // tunes of a type before its tempo line says anything
/** Inline SVG: a moving-average tempo line per tune type with at least MIN_SERIES tempos; x = time, y = bpm. Empty when no type qualifies. */
const tempoChart = (tunes, times, t0, t1) => {
  const series = Object.keys(TYPES).map((d) => [d, tunes.map((t, i) => [times[i], t.tempo]).filter(([, b], i) => b && tunes[i].dance === d)]).filter(([, p]) => p.length >= MIN_SERIES);
  if (!series.length) return "";
  const W = 320, H = 120, PAD = 24;
  const bpms = series.flatMap(([, p]) => p.map(([, b]) => b)), lo = Math.floor((Math.min(...bpms) - 5) / 10) * 10, hi = Math.ceil((Math.max(...bpms) + 5) / 10) * 10;
  const x = (m) => PAD + (W - PAD - 4) * (m - t0) / Math.max(1, t1 - t0), y = (b) => H - 16 - (H - 24) * (b - lo) / (hi - lo);
  const hhmm = (m) => `${String(Math.floor(m / 60) % 24).padStart(2, "0")}:${String(m % 60).padStart(2, "0")}`;
  // Each line is a centred moving average over MIN_SERIES tunes of that type.
  const smooth = (p) => p.map(([m], i) => { const w = p.slice(Math.max(0, i - 2), i + 3); return [m, w.reduce((a, [, b]) => a + b, 0) / w.length]; });
  const pt = ([m, b]) => `${x(m).toFixed(1)},${y(b).toFixed(1)}`;
  const lines = series.map(([d, p]) => `<polyline stroke="${TYPES[d][1]}" points="${smooth(p).map(pt).join(" ")}"><title>${cap(d)}</title></polyline>`).join("");
  const legend = series.map(([d]) => `<li><i style="background:${TYPES[d][1]}"></i>${cap(d)}</li>`).join("");
  return `<svg class="tempo" viewBox="0 0 ${W} ${H}" role="img" aria-label="Tempo over the evening by tune type">
<text x="${PAD - 4}" y="${y(hi) + 4}" text-anchor="end">${hi}</text><text x="${PAD - 4}" y="${y(lo) + 4}" text-anchor="end">${lo}</text>
<line x1="${PAD}" y1="${y(hi)}" x2="${W - 4}" y2="${y(hi)}"/><line x1="${PAD}" y1="${y(lo)}" x2="${W - 4}" y2="${y(lo)}"/>
<text x="${PAD}" y="${H - 2}">${hhmm(t0)}</text><text x="${W - 4}" y="${H - 2}" text-anchor="end">${hhmm(t1)}</text>${lines}</svg><ul class="legend">${legend}</ul>`;
};

/** Session statistics as HTML, hidden behind a <details> toggle; empty when there are fewer than two tunes. */
export function analysis(tunes) {
  if (tunes.length < 2) return "";
  const times = tunes.map((t) => minutes(t.t)).map((m, i, a) => m < a[0] ? m + 1440 : m); // past midnight
  const span = times[times.length - 1] - times[0];
  const typed = tunes.filter((t) => t.dance);
  const byType = Object.keys(TYPES).map((d) => [d, typed.filter((t) => t.dance === d)]).filter(([, l]) => l.length);
  const sets = times.reduce((n, m, i) => n + (i === 0 || m - times[i - 1] > 4 ? 1 : 0), 0);
  const tempos = tunes.map((t) => t.tempo).filter(Boolean);
  const facts = [
    [`${Math.floor(span / 60)} h ${span % 60} min`, "playing"],
    [sets, sets === 1 ? "set" : "sets"],
    [(tunes.length / sets).toFixed(1), "tunes per set"],
    [span ? Math.round(60 * tunes.length / span) : "–", "tunes per hour"],
    [median(tempos) ?? "–", "median bpm"],
  ].map(([v, l]) => `<div class="fact"><b>${v}</b><span>${l}</span></div>`).join("");
  const sections = [`<div class="facts">${facts}</div>`];
  if (byType.length) sections.push(`<h2>Tunes by type</h2>` + pieChart(byType.map(([d, l]) => [cap(d), l.length, TYPES[d][1]])));
  const keys = Object.entries(tunes.reduce((m, t) => (t.key && (m[t.key] = (m[t.key] ?? 0) + 1), m), {})).sort((a, b) => b[1] - a[1]);
  if (keys.length) sections.push(`<h2>Keys</h2>` + keyDonut(keys));
  const tempoRows = byType.map(([d, l]) => [d, l.map((t) => t.tempo).filter(Boolean)]).filter(([, t]) => t.length)
    .map(([d, t]) => [d, t, Math.round(t.reduce((a, b) => a + b) / t.length)]).sort((a, b) => a[2] - b[2]); // slowest type first
  if (tempoRows.length) {
    // Axis hugs the tempos actually played, rounded out to tens, so the ranges are not squashed into a 60–180 scale.
    const all = tempoRows.flatMap(([, t]) => t), a0 = Math.floor((Math.min(...all) - 5) / 10) * 10, a1 = Math.ceil((Math.max(...all) + 5) / 10) * 10;
    const x = (v) => ((v - a0) / (a1 - a0) * 100).toFixed(1);
    sections.push(`<h2>Tempo by type</h2><div class="chart"><div class="bars">` + tempoRows.map(([d, t, avg]) => {
      const lo = Math.min(...t), hi = Math.max(...t);
      const label = `${cap(d)}: ${lo === hi ? lo : `${lo}–${hi}`} bpm, average ${avg}`;
      return `<div class="bar wide"><span class="l">${cap(d)}</span><span class="range" data-tip="${esc(label)}" tabindex="0" aria-label="${esc(label)}"><i style="left:${x(lo)}%;width:${(x(hi) - x(lo)) || 0.8}%;background:${TYPES[d][1]}"></i><u style="left:${x(avg)}%"></u></span></div>`;
    }).join("") + `</div><p class="axis"><span>${a0}</span><span>${(a0 + a1) / 2}</span><span>${a1} bpm</span></p></div>`);
  }
  if (span >= 60) {
    const start = Math.floor(times[0] / 30) * 30, slots = [];
    for (let m = start; m <= times[times.length - 1]; m += 30) slots.push([`${String(Math.floor(m / 60) % 24).padStart(2, "0")}:${String(m % 60).padStart(2, "0")}`, tunes.filter((_, i) => times[i] >= m && times[i] < m + 30)]);
    sections.push(`<h2>Tunes per half hour</h2>` + columns(slots));
    const chart = tempoChart(tunes, times, times[0], times[times.length - 1]);
    if (chart) sections.push(`<h2>Tempo over the evening</h2>` + chart);
  }
  return `<details class="analysis"><summary>Session analysis</summary>${sections.join("")}</details>`;
}

const MARK = `<svg class="mark" viewBox="0 0 100 100" width="22" height="22" aria-hidden="true"><g transform="rotate(60 50 50)"><circle cx="46" cy="28" r="5.5"/><path d="M51,28 V8" stroke-width="5" stroke-linecap="round" fill="none"/><path d="M51,8 C62,10 63,19 58,23 C61,17 58,13 51,13.5 Z M51,15 C62,17 63,26 58,30 C61,24 58,20 51,20.5 Z"/></g><g transform="rotate(180 50 50)"><circle cx="46" cy="28" r="5.5"/><path d="M51,28 V8" stroke-width="5" stroke-linecap="round" fill="none"/><path d="M51,8 C62,10 63,19 58,23 C61,17 58,13 51,13.5 Z M51,15 C62,17 63,26 58,30 C61,24 58,20 51,20.5 Z"/></g><g transform="rotate(300 50 50)"><circle cx="46" cy="28" r="5.5"/><path d="M51,28 V8" stroke-width="5" stroke-linecap="round" fill="none"/><path d="M51,8 C62,10 63,19 58,23 C61,17 58,13 51,13.5 Z M51,15 C62,17 63,26 58,30 C61,24 58,20 51,20.5 Z"/></g><circle cx="50" cy="18" r="9"/><g transform="rotate(120 50 50)"><circle cx="50" cy="18" r="9"/></g><g transform="rotate(240 50 50)"><circle cx="50" cy="18" r="9"/></g></svg>`;

/** Page shell: brand line, Open Graph tags for chat-app link previews, footer. `description` and `origin` feed the preview. */
function layout(title, body, description = "Tune lists identified live with Tunestream.", origin = "") {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(title)} · Tunestream</title><link rel="icon" href="/favicon.svg">
<meta property="og:site_name" content="Tunestream"><meta property="og:type" content="website"><meta property="og:title" content="${esc(title)}"><meta property="og:description" content="${esc(description)}"><meta property="og:image" content="${origin}/og.png"><meta property="og:image:width" content="1200"><meta property="og:image:height" content="630"><meta name="twitter:card" content="summary_large_image"><meta name="description" content="${esc(description)}"><style>
:root{color-scheme:light dark;--fg:#171717;--muted:#666;--bg:#fff;--line:#e5e5e5;--accent:#16a34a}
@media(prefers-color-scheme:dark){:root{--fg:#f5f5f4;--muted:#999;--bg:#0a0a0a;--line:#262626;--accent:#4ade80}}
body{margin:0;padding:24px 16px;font:16px/1.5 system-ui,sans-serif;color:var(--fg);background:var(--bg);max-width:560px;margin-inline:auto}
.brand{display:flex;align-items:center;gap:8px;margin:0 0 18px;color:var(--fg);text-decoration:none;font-weight:600;font-size:15px;letter-spacing:-.01em}.brand .mark{fill:var(--accent);stroke:var(--accent)}
h1{font-size:22px;margin:0 0 4px}.count{margin:0 0 16px;color:var(--muted)}ol{list-style:none;padding:0;margin:0;border-top:1px solid var(--line)}
li{display:flex;gap:12px;padding:10px 0;border-bottom:1px solid var(--line)}.t{color:var(--muted);font-variant-numeric:tabular-nums}.n{flex:1}
.pill{flex:none;width:22px;height:22px;border-radius:50%;display:inline-flex;align-items:center;justify-content:center;font:700 10px/1 system-ui,sans-serif;color:#0a0a0a;margin-top:2px}.pill.none{background:var(--line)}
.analysis{border:1px solid var(--line);border-radius:10px;padding:10px 14px;margin:0 0 16px}summary{cursor:pointer;font-weight:600}.analysis h2{font-size:14px;margin:18px 0 6px;color:var(--muted);text-transform:uppercase;letter-spacing:.04em}
.facts{display:flex;flex-wrap:wrap;gap:12px 20px;margin-top:12px}.fact b{display:block;font-size:20px}.fact span{color:var(--muted);font-size:13px}
.bars{display:grid;gap:6px}.bar{display:grid;grid-template-columns:7em 1fr auto;align-items:center;gap:8px;font-size:14px}.bar .l{color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.bar i{display:block;height:12px;border-radius:3px;min-width:2px}.bar b{font-weight:500;font-variant-numeric:tabular-nums;white-space:nowrap}.bar.wide{grid-template-columns:7em 1fr}.range:focus{outline:2px solid var(--fg);outline-offset:2px}
.range{position:relative;display:block;height:12px;background:var(--line);border-radius:3px}.range i{position:absolute;top:0;height:12px}.range u{position:absolute;top:-2px;width:2px;height:16px;background:var(--fg)}
.pie{display:flex;align-items:center;justify-content:center;gap:28px;flex-wrap:wrap}.pie svg{flex:none}.pie path{stroke:var(--bg);stroke-width:1.5}.pie ul{list-style:none;margin:0;padding:0;font-size:14px}.pie li{break-inside:avoid;display:flex;align-items:center;gap:6px;border:0;padding:2px 0}.pie i{width:10px;height:10px;border-radius:2px;flex:none}.pie b{font-weight:500;margin-left:auto;padding-left:6px}
.cols{display:flex;align-items:flex-end;gap:4px;height:140px}.col{flex:1;display:flex;flex-direction:column;align-items:center;justify-content:flex-end;height:100%;min-width:0}.col b{font-size:12px;font-weight:500}.col i{display:block;width:100%;min-height:1px}.col i:first-of-type{border-radius:3px 3px 0 0}.col{cursor:default}.col span{font-size:10px;color:var(--muted);margin-top:4px;white-space:nowrap}
.tempo{width:100%;height:auto;display:block}.tempo text{font-size:9px;fill:var(--muted)}.tempo line{stroke:var(--line)}.tempo polyline{fill:none;stroke-width:2;stroke-linejoin:round}.legend{list-style:none;margin:6px 0 0;padding:0;display:flex;gap:14px;font-size:13px;color:var(--muted)}.legend li{display:flex;align-items:center;gap:6px;border:0;padding:0}.legend i{width:10px;height:10px;border-radius:2px}
.pie path,.range,.col{cursor:default}#pop{position:absolute;z-index:1;pointer-events:none;background:var(--fg);color:var(--bg);font-size:13px;line-height:1.3;padding:6px 9px;border-radius:6px;max-width:260px;box-shadow:0 2px 8px rgba(0,0,0,.3)}#pop[hidden]{display:none}
.axis{display:flex;justify-content:space-between;margin:4px 0 0 calc(7em + 8px);color:var(--muted);font-size:12px}.note{color:var(--muted);font-size:14px}
.steps .t{flex:none;width:22px;height:22px;border-radius:50%;background:var(--line);text-align:center;font:600 13px/22px system-ui,sans-serif;color:var(--fg)}.steps .n{align-self:center}
.road .done .t{background:var(--accent)}.road .done .t::before{content:"✓";color:#0a0a0a}.road .now .t{box-shadow:inset 0 0 0 2px var(--accent)}.road .n{align-self:start}h2{font-size:14px;margin:22px 0 10px;color:var(--muted);text-transform:uppercase;letter-spacing:.04em}
.meter{margin:0 0 12px}.meter b{display:block;font-size:20px;font-weight:600}.meter small{font-size:14px;font-weight:400}.meter i{display:block;height:10px;background:var(--line);border-radius:3px;margin-top:4px}.meter u{display:block;height:100%;background:var(--accent);border-radius:3px}
small{color:var(--muted)}a{color:var(--accent);text-decoration:none}a:hover{text-decoration:underline}footer{margin-top:24px;color:var(--muted);font-size:14px;display:flex;gap:10px;align-items:flex-start}footer .mark{flex:none;width:18px;height:18px;fill:var(--muted);stroke:var(--muted);margin-top:2px}
</style></head><body><a class="brand" href="/">${MARK}<span>Tunestream</span></a><h1>${esc(title)}</h1>${body}<footer>${MARK}<span>Identified live with Tunestream · testing on Android, ask for an invite · contains information from <a href="https://thesession.org">The Session</a>, which is made available here under the <a href="https://opendatacommons.org/licenses/odbl/1-0/">Open Database License (ODbL)</a> · <a href="/credits">Credits</a></span></footer>
<div id="pop" hidden></div>
<script src="/tips.js"></script></body></html>`;
}

function landing() {
  return layout("Shared tune lists", "<p>Tune lists shared from the Tunestream app live here. Each list has its own link.</p>");
}

function credits() {
  return layout("Credits", `<p>Tune data: contains information from <a href="https://thesession.org">The Session</a>, which is made available here under the <a href="https://opendatacommons.org/licenses/odbl/1-0/">Open Database License (ODbL)</a>.</p>
<p>Tune matching by <a href="https://github.com/TomWyllie/folkfriend">FolkFriend</a>, © Tom Wyllie, modified for Tunestream.</p>
<p>Tunestream is free software under the <a href="https://www.gnu.org/licenses/gpl-3.0.html">GNU General Public License, version 3</a>, and comes with no warranty. Source code: <a href="${SOURCE}">${SOURCE.slice(8)}</a>.</p>
<p>Built with AndroidX and Kotlin (Apache 2.0) and Rust crates under MIT and Apache 2.0 licences.</p>`);
}

function privacy() {
  return layout("Privacy policy", `<p>Tunestream listens to the microphone to identify traditional tunes. The audio is analysed on the phone and is never recorded, stored or sent anywhere.</p>
<p>The app keeps a history of identified tunes on the phone. When you choose to share a list, the tune names, times and keys in that list are sent to this server and published at a link that anyone who has it can open. Nothing else is sent: no account, no location, no device identifiers. The phone that shared a list can remove it: tap share on that day again, then <b>Remove the shared link</b> (app versions from December 2026). Anyone can also use the <b>Report this list</b> link on its page, or email <a href="mailto:${CONTACT}">${CONTACT}</a> with the link.</p>
<p>To stop one network flooding the server, it counts how many lists each network shares in a day. It keeps a one-way hash of your network address and the date, never the address itself, and deletes the count when the day is over.</p>
<p>When sharing, you can tag the list with a session from thesession.org. To offer nearby sessions the app sends your approximate location (if you allow it) or your search text to thesession.org. Your location is not sent to this server and is not stored; only the session you pick is published with the list.</p>
<p>No analytics or advertising libraries are used.</p>`);
}

// ponytail: edit and `npm run deploy` to update; a D1 row and a PUT route if that gets old
const TESTING = {
  testers: 6, needed: 12, // count of ~/.tunestream/testers.txt (one email per line, never in the repo or the page)
  closedSince: null, // "2026-11-20" once the closed test starts; Play wants `needed` testers for `days` days
  days: 14,
};

export function testers(t = TESTING, today = new Date()) {
  const elapsed = t.closedSince ? Math.min(t.days, Math.floor((today - new Date(t.closedSince)) / 864e5)) : 0;
  const meter = (n, of, label) => `<div class="meter" ${tip(`${n} of ${of} ${label}`)}><b>${n}<small> / ${of} ${label}</small></b><i><u style="width:${(100 * n / of).toFixed(1)}%"></u></i></div>`;
  const steps = [
    ["done", "Internal test open", "Testers can install the app from Google Play today."],
    [t.closedSince ? "done" : "now", "Enough testers", `Google asks for ${t.needed} testers before a closed test can start.`],
    [t.closedSince ? (elapsed >= t.days ? "done" : "now") : "", "Closed test for 14 days", "The testers have to stay opted in for 14 days in a row."],
    ["", "Production", "After that, anyone can find Tunestream on Google Play."],
  ];
  return layout("Try Tunestream", `<p class="count">Tunestream listens at a session and names the tunes as they are played. It is on Google Play as a test build for Android.</p>
<ol class="steps">
<li><span class="t">1</span><span class="n">Email <a href="mailto:thomas.oneill@gmail.com">thomas.oneill@gmail.com</a> with the Google account on your phone.</span></li>
<li><span class="t">2</span><span class="n">Once you hear back, open <a href="https://play.google.com/apps/internaltest/4701565063436166423">the invitation</a> on the phone, tap <b>Become a tester</b>, then install Tunestream from Google Play.</span></li>
<li><span class="t">3</span><span class="n">Updates arrive on their own. Tell me what it got wrong.</span></li>
</ol>
<h2>Road to release</h2>
${meter(t.testers, t.needed, "testers")}${meter(elapsed, t.days, "days of closed testing")}
<ol class="steps road">${steps.map(([s, h, p]) => `<li class="${s}"><span class="t"></span><span class="n"><b>${h}</b><br><small>${p}</small></span></li>`).join("")}</ol>
<p class="note">Nothing is recorded: audio is analysed on the phone. <a href="/privacy">Privacy policy</a>.</p>`,
    "Tunestream names Irish traditional tunes as they are played. Join the test on Google Play.");
}

function random(n) {
  const bytes = crypto.getRandomValues(new Uint8Array(n));
  return Array.from(bytes, (b) => ALPHABET[b % ALPHABET.length]).join("");
}

export function esc(s) {
  return String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
}

// D1 holds only the token's hash, so a leaked database can't be used to edit or delete lists.
const sha256 = async (s) => Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s))), (b) => b.toString(16).padStart(2, "0")).join("");
const bearer = (req) => (req.headers.get("Authorization") ?? "").replace(/^Bearer\s+/i, "");
const fail = (status, message) => Object.assign(new Error(message), { status });
const text = (s, status) => new Response(s, { status, headers: { "content-type": "text/plain; charset=utf-8" } });
const json = (o, status) => new Response(JSON.stringify(o), { status, headers: { "content-type": "application/json" } });
const html = (s, status) => new Response(s, { status, headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" } });
