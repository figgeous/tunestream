// Label sheet editor: the sheet and the verdict names come from the page's <script type="application/json" id="sheet">.
const { S, V } = JSON.parse(document.getElementById("sheet").textContent);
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
  if (f === "t" && !/^\d{1,3}:[0-5]\d$/.test(ev.target.value)) return ev.target.classList.add("bad");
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
