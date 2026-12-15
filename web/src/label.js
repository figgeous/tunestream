// Labelling sheets: one per recording, pre-filled with what the detector announced, corrected by a listener.
// GET /label/<key> -> list of sheets; GET /label/<key>/<id> -> one sheet
// PUT /api/label/<key>/<id> {rows, done, notes} -> saves the listener's answers
// <key> is the LABEL_KEY secret: no accounts, whoever has the link can edit. Sheets are seeded by scripts/label-sheets.py.
import { esc } from "./index.js";

const VERDICTS = { "": "–", correct: "Correct", wrong: "Wrong tune", none: "No tune playing (talk, noise)", unknown: "A tune, but I can't name it", missed: "Missed by the detector" };

export async function label(req, env, url) {
  const m = url.pathname.match(/^\/(api\/)?label\/([A-Za-z0-9]{16,64})(?:\/([a-z0-9_.-]{1,80}))?\/?$/);
  if (!m || !env.LABEL_KEY || m[2] !== env.LABEL_KEY) return respond("Not found", 404, "text/plain");
  const [, api, key, id] = m;
  if (!api && !id && req.method === "GET") {
    const { results } = await env.DB.prepare("SELECT id, json FROM label_sheets ORDER BY id").all();
    return respond(index(key, results.map((r) => ({ id: r.id, ...JSON.parse(r.json) }))), 200);
  }
  if (!id) return respond("Not found", 404, "text/plain");
  const row = await env.DB.prepare("SELECT json FROM label_sheets WHERE id = ?").bind(id).first();
  if (!row) return respond("Not found", 404, "text/plain");
  const sheet = JSON.parse(row.json);
  if (!api && req.method === "GET") return respond(sheetPage(key, id, sheet), 200);
  if (api && req.method === "PUT") {
    const raw = await req.text();
    if (raw.length > 200_000) return respond("Too large", 413, "text/plain");
    let answers;
    try { answers = validateSheet(JSON.parse(raw)); } catch { return respond("Bad sheet", 400, "text/plain"); }
    await env.DB.prepare("UPDATE label_sheets SET json = ?, updated = ? WHERE id = ?").bind(JSON.stringify({ ...sheet, ...answers }), Date.now(), id).run();
    return respond("Saved", 200, "text/plain");
  }
  return respond("Not found", 404, "text/plain");
}

/** Keeps only the fields a sheet stores, with bounded sizes; throws on anything malformed. */
export function validateSheet(body) {
  const str = (v, max) => { if (typeof v !== "string" || v.length > max) throw new Error("bad field"); return v; };
  if (!Array.isArray(body?.rows) || body.rows.length > 400) throw new Error("bad rows");
  const rows = body.rows.map((r) => {
    if (!/^\d{1,3}:[0-5]\d$/.test(r?.t) || !(r.verdict in VERDICTS) || !/^\d{0,8}$/.test(str(r.det_id ?? "", 8))) throw new Error("bad row");
    return { t: r.t, det: str(r.det ?? "", 120), det_id: r.det_id ?? "", verdict: r.verdict, name: str(r.name ?? "", 200), note: str(r.note ?? "", 500) };
  });
  return { rows, done: body.done === true, notes: str(body.notes ?? "", 2000) };
}

const answered = (s) => s.rows.filter((r) => r.verdict).length;

function index(key, sheets) {
  const items = sheets.map((s) => `<li><a href="/label/${key}/${esc(s.id)}">${esc(s.title)}</a><small>${esc(s.span)} · ${answered(s)}/${s.rows.length} rows answered${s.done ? " · <b>done</b>" : ""}</small></li>`).join("");
  return layout("Tune labelling", `<p>Each recording below has a sheet listing the tunes the detector thought it heard. Open one, listen to the recording, and say what was really played. Everything saves as you go.</p><ul class="idx">${items}</ul>`);
}

export function sheetPage(key, id, sheet) {
  const data = JSON.stringify({ rows: sheet.rows, done: !!sheet.done, notes: sheet.notes ?? "" }).replace(/</g, "\\u003c");
  return layout(sheet.title, `<p class="muted">${esc(sheet.span)} · <a href="/label/${key}">all recordings</a></p>
<details open><summary>How to fill this in</summary><ul>
<li>Each row is a tune the detector announced, at the time shown in the recording. The tune usually started 20–60 seconds earlier.</li>
<li>Pick <b>Correct</b> if that tune was being played. Otherwise pick what fits and, if you know it, type the real tune name (or paste its thesession.org link).</li>
<li>If a tune was played that has no row, use <b>Add a missed tune</b> with the rough time it started.</li>
<li>Please cover every tune in this recording, in order. A tune you can't name still gets a row.</li></ul></details>
<div id="rows"></div>
<p><button id="add" type="button">+ Add a missed tune</button></p>
<label class="blk">Notes about this recording<textarea id="notes" rows="3"></textarea></label>
<label class="chk"><input id="done" type="checkbox"> I have finished this recording</label>
<p id="status" class="muted" role="status"></p>
<script>
const S = ${data}, V = ${JSON.stringify(VERDICTS)};
const e = (s) => String(s).replace(/[&<>"']/g, (c) => "&#" + c.charCodeAt(0) + ";");
const secs = (t) => { const [m, s] = t.split(":").map(Number); return m * 60 + s; };
const $ = (id) => document.getElementById(id);
function draw() {
  $("rows").innerHTML = S.rows.map((r, i) => {
    const missed = r.verdict === "missed";
    const head = missed
      ? '<input class="t" data-i="' + i + '" data-f="t" value="' + e(r.t) + '" inputmode="numeric" aria-label="Start time, minutes:seconds"> <span class="det">Missed by the detector</span> <button type="button" class="del" data-del="' + i + '" aria-label="Remove this row">Remove</button>'
      : '<span class="t">' + e(r.t) + '</span> <span class="det">' + (r.det_id ? '<a target="_blank" rel="noopener" href="https://thesession.org/tunes/' + e(r.det_id) + '">' + e(r.det) + '</a>' : e(r.det)) + '</span>';
    const verdict = missed ? "" : '<select data-i="' + i + '" data-f="verdict" aria-label="Was the detector right?">' +
      Object.entries(V).filter(([k]) => k !== "missed").map(([k, l]) => '<option value="' + k + '"' + (k === r.verdict ? " selected" : "") + '>' + e(l) + '</option>').join("") + '</select>';
    return '<div class="row' + (r.verdict ? " ok" : "") + '"><div class="head">' + head + '</div>' + verdict +
      '<input data-i="' + i + '" data-f="name" value="' + e(r.name) + '" placeholder="' + (missed ? "Tune name" : "Real tune name, if different") + '" aria-label="Tune name">' +
      '<input data-i="' + i + '" data-f="note" value="' + e(r.note) + '" placeholder="Note (optional)" aria-label="Note"></div>';
  }).join("");
}
let timer, dirty = false;
function changed() { dirty = true; $("status").textContent = "Saving…"; clearTimeout(timer); timer = setTimeout(save, 700); }
async function save() {
  try {
    const r = await fetch("/api" + location.pathname, { method: "PUT", body: JSON.stringify(S), keepalive: true });
    if (!r.ok) throw new Error(r.status);
    dirty = false; $("status").textContent = "Saved " + new Date().toLocaleTimeString();
  } catch (err) { $("status").textContent = "Not saved yet (" + err.message + "). Retrying…"; timer = setTimeout(save, 5000); }
}
$("rows").addEventListener("input", (ev) => {
  const { i, f } = ev.target.dataset;
  if (f === undefined) return;
  if (f === "t" && !/^\\d{1,3}:[0-5]\\d$/.test(ev.target.value)) return ev.target.classList.add("bad");
  ev.target.classList.remove("bad");
  S.rows[i][f] = ev.target.value;
  if (f === "verdict") ev.target.closest(".row").classList.toggle("ok", !!ev.target.value);
  changed();
});
$("rows").addEventListener("click", (ev) => { const d = ev.target.dataset.del; if (d !== undefined) { S.rows.splice(d, 1); draw(); changed(); } });
$("add").onclick = () => { S.rows.push({ t: S.rows.length ? S.rows[S.rows.length - 1].t : "0:00", det: "", det_id: "", verdict: "missed", name: "", note: "" }); draw(); changed(); const t = document.querySelectorAll("input.t"); t[t.length - 1].focus(); };
$("notes").value = S.notes; $("notes").oninput = (ev) => { S.notes = ev.target.value; changed(); };
$("done").checked = S.done; $("done").onchange = (ev) => { S.done = ev.target.checked; changed(); };
addEventListener("beforeunload", (ev) => { if (dirty) { save(); ev.preventDefault(); } });
// Added rows move into time order on the next page load: re-drawing while someone types would drop their focus.
S.rows.sort((a, b) => secs(a.t) - secs(b.t));
draw();
</script>`);
}

function layout(title, body) {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex">
<title>${esc(title)}</title><style>
:root{color-scheme:light dark;--fg:#171717;--muted:#666;--bg:#fff;--line:#d4d4d4;--accent:#15803d;--ok:#f0fdf4}
@media(prefers-color-scheme:dark){:root{--fg:#f5f5f4;--muted:#a3a3a3;--bg:#0a0a0a;--line:#404040;--accent:#4ade80;--ok:#0f1f14}}
body{margin:0 auto;padding:24px 16px 48px;font:16px/1.5 system-ui,sans-serif;color:var(--fg);background:var(--bg);max-width:640px}
h1{font-size:22px;margin:0 0 4px;overflow-wrap:anywhere}.muted,small{color:var(--muted)}a{color:var(--accent)}
details{border:1px solid var(--line);border-radius:10px;padding:10px 14px;margin:12px 0}summary{cursor:pointer;font-weight:600}details ul{padding-left:20px;margin:8px 0 0}
.row{border:1px solid var(--line);border-radius:10px;padding:10px 12px;margin:10px 0;display:grid;gap:8px}.row.ok{background:var(--ok)}
.head{display:flex;gap:10px;align-items:center;flex-wrap:wrap}.t{font-variant-numeric:tabular-nums;font-weight:600}input.t{width:5em}.det{flex:1;min-width:0;overflow-wrap:anywhere}
input,select,textarea,button{font:inherit;color:inherit;background:var(--bg);border:1px solid var(--line);border-radius:8px;padding:8px 10px;width:100%;box-sizing:border-box;min-height:44px}
button{width:auto;cursor:pointer}.bad{border-color:#dc2626}.blk{display:grid;gap:6px;margin:16px 0}.chk{display:flex;gap:10px;align-items:center}.chk input{width:22px;min-height:22px;height:22px}
.idx{list-style:none;padding:0}.idx li{border-bottom:1px solid var(--line);padding:12px 0;display:grid;gap:2px}
</style></head><body><h1>${esc(title)}</h1>${body}</body></html>`;
}

const respond = (s, status, type = "text/html") => new Response(s, { status, headers: { "content-type": `${type}; charset=utf-8`, "cache-control": "no-store" } });
