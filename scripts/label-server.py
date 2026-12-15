#!/usr/bin/env python3
"""Labelling page for one long recording that the app also listened to, with the audio.

    scripts/label-server.py audio/zoom/label [port, default 8790]

Serves http://127.0.0.1:<port>/<key>/ : every tune only one of the app and the detector announced, a player
that jumps to each, and the listener's answers saved to <dir>/labels.json as they type.
<key> is read from <dir>/key (created on first run); whoever has the link can edit, like web/src/label.js,
whose row format (t, det, det_id, verdict, name, note) this keeps, plus `by` and `clock`.
<dir> needs: one .mp3, app-share.json ({"tunes": [...]} from the shares table) and, to seed labels.json,
the constants below. Put it behind `tailscale funnel`; it listens on localhost only.
"""
import json, os, re, secrets, sys, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

DIR = Path(sys.argv[1])
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8790
AUDIO = next(DIR.glob("*.mp3"))
LABELS = DIR / "labels.json"
# This evening: the two detector result files with where each half starts in the joined mp3,
# and the phone's clock at the start of the recording (recorder clock ran 78 min 20 s fast).
HALVES = [(DIR / "../results/zoom_2026-11-24_1.mp3.txt", 0.0), (DIR / "../results/zoom_2026-11-24_2.mp3.txt", 7456.085)]
PHONE_START = 19 * 3600 + 2 * 60 + 33
VERDICTS = ["", "correct", "wrong", "none", "unknown", "missed"]
LOCK = threading.Lock()

def seed():
    dupes = json.load(open(DIR / "../../../core/dupes.json"))
    canon = lambda i: dupes.get(str(i), [str(i)])[0]
    mmss = lambda s: f"{int(s) // 60}:{int(s) % 60:02}"
    clock = lambda s: f"{int(s + PHONE_START) // 3600:02}:{int(s + PHONE_START) % 3600 // 60:02}"
    det = [(off + int(t), tid, name.strip().title()) for path, off in HALVES
           for name, tid, t in re.findall(r"^  \? (.*) \[(\d+)\]\s+(\d+)s", path.read_text(), re.M)]
    rows, heard = [], set()
    for a in json.load(open(DIR / "app-share.json"))["tunes"]:
        h, m = map(int, a["t"].split(":"))
        same = [d for d in det if canon(d[1]) == canon(a["tune_id"])]
        s = same[0][0] if same else max(0, h * 3600 + m * 60 - PHONE_START)
        heard.update(d[1] for d in same)
        if not same:  # tunes both heard are taken as right and not asked about
            rows.append((s, dict(det=a["name"], det_id=a["tune_id"], by="app")))
    rows += [(s, dict(det=name, det_id=tid, by="recorder")) for s, tid, name in det if tid not in heard]
    rows = [dict(t=mmss(s), clock=clock(s), verdict="", name="", note="", **r) for s, r in sorted(rows, key=lambda r: r[0])]
    return dict(rows=rows, done=False, notes="")

def validate(body):
    """Keeps only the fields a sheet stores, with bounded sizes; raises on anything malformed."""
    def text(v, n):
        if not isinstance(v, str) or len(v) > n: raise ValueError("bad field")
        return v
    if not isinstance(body, dict) or not isinstance(body.get("rows"), list) or len(body["rows"]) > 400: raise ValueError("bad rows")
    rows = []
    for r in body["rows"]:
        if not isinstance(r, dict) or not re.fullmatch(r"\d{1,3}:[0-5]\d", text(r.get("t"), 6)) or r.get("verdict") not in VERDICTS \
                or not re.fullmatch(r"\d{0,8}", text(r.get("det_id", ""), 8)) or r.get("by", "") not in ("", "both", "app", "recorder") \
                or not re.fullmatch(r"(\d\d:\d\d)?", text(r.get("clock", ""), 5)):
            raise ValueError("bad row")
        rows.append(dict(t=r["t"], clock=r.get("clock", ""), det=text(r.get("det", ""), 120), det_id=r.get("det_id", ""), by=r.get("by", ""),
                         verdict=r["verdict"], name=text(r.get("name", ""), 200), note=text(r.get("note", ""), 500)))
    return dict(rows=rows, done=body.get("done") is True, notes=text(body.get("notes", ""), 2000))

def byte_range(header, size):
    """(start, end inclusive) for a `Range: bytes=a-b` header, or None when it is absent or unusable."""
    m = re.fullmatch(r"bytes=(\d*)-(\d*)", header or "")
    if not m or not (m[1] or m[2]): return None
    start = int(m[1]) if m[1] else max(0, size - int(m[2]))
    end = min(int(m[2]), size - 1) if m[1] and m[2] else size - 1
    return (start, end) if start <= end < size else None

class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def reply(self, status, body=b"", ctype="text/plain; charset=utf-8", extra=()):
        self.send_response(status)
        for k, v in [("Content-Type", ctype), ("Content-Length", str(len(body))), ("Cache-Control", "no-store"), ("X-Robots-Tag", "noindex"), *extra]:
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def route(self):
        # Works at the root and behind a path prefix (tailscale --set-path): only the part from the key on matters.
        parts = self.path.split("?")[0].split("/")
        return parts[parts.index(KEY) + 1:] if KEY in parts else None

    def do_GET(self):
        r = self.route()
        if r == []:  # link pasted without its final slash; relative, so it also works behind a path prefix
            return self.reply(301, extra=[("Location", KEY + "/")])
        if r == [""]:
            return self.reply(200, PAGE.replace("__DATA__", json.dumps(json.loads(LABELS.read_text())).replace("<", "\\u003c")).encode(), "text/html; charset=utf-8")
        if r == ["audio.mp3"]:
            size = AUDIO.stat().st_size
            rng = byte_range(self.headers.get("Range"), size)
            start, end = rng or (0, size - 1)
            self.send_response(206 if rng else 200)
            for k, v in [("Content-Type", "audio/mpeg"), ("Accept-Ranges", "bytes"), ("Content-Length", str(end - start + 1)), ("Cache-Control", "private, max-age=86400")] \
                    + ([("Content-Range", f"bytes {start}-{end}/{size}")] if rng else []):
                self.send_header(k, v)
            self.end_headers()
            try:
                with open(AUDIO, "rb") as f:
                    f.seek(start)
                    left = end - start + 1
                    while left > 0 and (chunk := f.read(min(65536, left))):
                        self.wfile.write(chunk)
                        left -= len(chunk)
            except (BrokenPipeError, ConnectionResetError):
                pass  # the browser stops a download whenever the listener seeks
            return
        self.reply(404, b"Not found")

    do_HEAD = do_GET

    def do_PUT(self):
        n = int(self.headers.get("Content-Length") or 0)
        if self.route() != ["labels"] or not 0 < n <= 300_000:
            return self.reply(404 if self.route() != ["labels"] else 413, b"Not found")
        try:
            sheet = validate(json.loads(self.rfile.read(n)))
        except (ValueError, TypeError):
            return self.reply(400, b"Bad sheet")
        with LOCK:  # write beside, then rename: a crash never leaves half a file of someone's answers
            tmp = LABELS.with_suffix(".tmp")
            tmp.write_text(json.dumps(sheet, ensure_ascii=False, indent=1))
            os.replace(tmp, LABELS)
        self.reply(200, b"Saved")

    def log_message(self, *a):
        pass

PAGE = r"""<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex">
<title>Session 24 November: which tunes?</title><style>
:root{color-scheme:light dark;--fg:#171717;--muted:#666;--bg:#fff;--line:#d4d4d4;--accent:#15803d;--ok:#f0fdf4}
@media(prefers-color-scheme:dark){:root{--fg:#f5f5f4;--muted:#a3a3a3;--bg:#0a0a0a;--line:#404040;--accent:#4ade80;--ok:#0f1f14}}
body{margin:0 auto;padding:24px 16px 48px;font:16px/1.5 system-ui,sans-serif;color:var(--fg);background:var(--bg);max-width:640px}
h1{font-size:22px;margin:0 0 4px}.muted,small{color:var(--muted)}a{color:var(--accent)}
details{border:1px solid var(--line);border-radius:10px;padding:10px 14px;margin:12px 0}summary{cursor:pointer;font-weight:600}details ul{padding-left:20px;margin:8px 0 0}
#player{position:sticky;top:0;background:var(--bg);padding:8px 0;border-bottom:1px solid var(--line);z-index:1}audio{width:100%}
.row{border:1px solid var(--line);border-radius:10px;padding:10px 12px;margin:10px 0;display:grid;gap:8px}.row.ok{background:var(--ok)}.row.now{border-color:var(--accent);border-width:2px}
.head{display:flex;gap:10px;align-items:center;flex-wrap:wrap}.t{font-variant-numeric:tabular-nums;font-weight:600}input.t{width:5.5em}.det{flex:1;min-width:0;overflow-wrap:anywhere}
input,select,textarea,button{font:inherit;color:inherit;background:var(--bg);border:1px solid var(--line);border-radius:8px;padding:8px 10px;width:100%;box-sizing:border-box;min-height:44px}
button{width:auto;cursor:pointer}.bad{border-color:#dc2626}.blk{display:grid;gap:6px;margin:16px 0}.chk{display:flex;gap:10px;align-items:center}.chk input{width:22px;min-height:22px;height:22px}
</style></head><body><h1>Session 24 November: which tunes?</h1>
<p class="muted">Your recording of the whole evening (3 h 54 min), with the tunes we are unsure of: the ones only the phone app, or only the detector run on your recording, thought it heard.</p>
<details open><summary>How to fill this in</summary><ul>
<li>Each row is a tune that was announced, with the clock time that evening. <b>Listen</b> plays the recording from about a minute before, since a tune is announced a while after it starts.</li>
<li>Pick <b>Correct</b> if that tune was being played around then. Otherwise pick what fits and, if you know it, type the real tune name (or paste its thesession.org link).</li>
<li>Tunes that both the phone app and the recording agreed on are left out. Rows close together in time are often the same playing given two different names: at most one of them is right.</li>
<li>If a tune was played that has no row, find it in the player and press <b>Add a missed tune</b>.</li>
<li>Everything saves as you go. You can stop and come back to this link later.</li></ul></details>
<div id="player"><audio id="a" controls preload="metadata" src="audio.mp3"></audio><small id="pos"></small></div>
<div id="rows"></div>
<p><button id="add" type="button">+ Add a missed tune at the player's position</button></p>
<label class="blk">Notes about the evening<textarea id="notes" rows="3"></textarea></label>
<label class="chk"><input id="done" type="checkbox"> I have finished</label>
<p id="status" class="muted" role="status"></p>
<script>
const S = __DATA__;
const V = {"": "–", correct: "Correct", wrong: "Wrong tune", none: "No tune playing (talk, noise)", unknown: "A tune, but I can't name it"};
const BY = {both: "Phone app and recording", app: "Phone app only", recorder: "Recording only"};
const e = (s) => String(s).replace(/[&<>"']/g, (c) => "&#" + c.charCodeAt(0) + ";");
const secs = (t) => { const [m, s] = t.split(":").map(Number); return m * 60 + s; };
const mmss = (s) => Math.floor(s / 60) + ":" + String(Math.floor(s % 60)).padStart(2, "0");
const $ = (id) => document.getElementById(id), a = $("a");
function draw() {
  $("rows").innerHTML = S.rows.map((r, i) => {
    const missed = r.verdict === "missed";
    const listen = '<button type="button" data-go="' + i + '">Listen</button>';
    const head = missed
      ? '<input class="t" data-i="' + i + '" data-f="t" value="' + e(r.t) + '" inputmode="numeric" aria-label="Start time in the recording, minutes:seconds"> <span class="det">Missed tune</span> ' + listen + ' <button type="button" data-del="' + i + '" aria-label="Remove this row">Remove</button>'
      : '<span class="t">' + e(r.clock) + '</span> <span class="det">' + (r.det_id ? '<a target="_blank" rel="noopener" href="https://thesession.org/tunes/' + e(r.det_id) + '">' + e(r.det) + '</a>' : e(r.det)) + '<br><small>' + e(BY[r.by] || "") + ' · ' + e(r.t) + ' into the recording</small></span> ' + listen;
    const verdict = missed ? "" : '<select data-i="' + i + '" data-f="verdict" aria-label="Was this the tune?">' +
      Object.entries(V).map(([k, l]) => '<option value="' + k + '"' + (k === r.verdict ? " selected" : "") + '>' + e(l) + '</option>').join("") + '</select>';
    return '<div class="row' + (r.verdict ? " ok" : "") + '" data-row="' + i + '"><div class="head">' + head + '</div>' + verdict +
      '<input data-i="' + i + '" data-f="name" value="' + e(r.name) + '" placeholder="' + (missed ? "Tune name" : "Real tune name, if different") + '" aria-label="Tune name">' +
      '<input data-i="' + i + '" data-f="note" value="' + e(r.note) + '" placeholder="Note (optional)" aria-label="Note"></div>';
  }).join("");
}
let timer, dirty = false;
function changed() { dirty = true; $("status").textContent = "Saving…"; clearTimeout(timer); timer = setTimeout(save, 700); }
async function save() {
  try {
    const r = await fetch("labels", { method: "PUT", body: JSON.stringify(S), keepalive: true });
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
$("rows").addEventListener("click", (ev) => {
  const { go, del } = ev.target.dataset;
  if (go !== undefined) { const r = S.rows[go]; a.currentTime = Math.max(0, secs(r.t) - (r.verdict === "missed" ? 0 : 75)); a.play(); }
  if (del !== undefined) { S.rows.splice(del, 1); draw(); changed(); }
});
a.ontimeupdate = () => {
  $("pos").textContent = mmss(a.currentTime) + " into the recording";
  // the row whose announcement the player is nearest before
  const next = S.rows.findIndex((r) => r.verdict !== "missed" && secs(r.t) >= a.currentTime - 15);
  document.querySelectorAll(".row").forEach((el) => el.classList.toggle("now", +el.dataset.row === next));
};
$("add").onclick = () => { S.rows.push({ t: mmss(a.currentTime), clock: "", det: "", det_id: "", by: "", verdict: "missed", name: "", note: "" }); draw(); changed(); const n = document.querySelectorAll('.row:last-child input[data-f="name"]'); n[0].focus(); };
$("notes").value = S.notes; $("notes").oninput = (ev) => { S.notes = ev.target.value; changed(); };
$("done").checked = S.done; $("done").onchange = (ev) => { S.done = ev.target.checked; changed(); };
addEventListener("beforeunload", (ev) => { if (dirty) { save(); ev.preventDefault(); } });
// Added rows move into time order on the next page load: re-drawing while someone types would drop their focus.
S.rows.sort((x, y) => secs(x.t) - secs(y.t));
draw();
</script></body></html>"""

if __name__ == "__main__":
    assert byte_range("bytes=10-19", 100) == (10, 19) and byte_range("bytes=90-", 100) == (90, 99) and byte_range("bytes=-10", 100) == (90, 99)
    assert byte_range("bytes=100-", 100) is None and byte_range(None, 100) is None and byte_range("bytes=5-500", 100) == (5, 99)
    ok = dict(t="12:05", verdict="correct", det="X", det_id="12", by="app", clock="19:14", name="", note="")
    assert validate(dict(rows=[ok], done=True, notes="n")) == dict(rows=[ok], done=True, notes="n")
    for bad in (dict(ok, t="1:99"), dict(ok, verdict="yes"), dict(ok, det_id="1;2"), dict(ok, note="x" * 501), dict(ok, name=5)):
        try: validate(dict(rows=[bad])); raise SystemExit(f"accepted {bad}")
        except ValueError: pass
    key_file = DIR / "key"
    if not key_file.exists():
        key_file.write_text(secrets.token_urlsafe(18).replace("-", "x").replace("_", "y"))
        key_file.chmod(0o600)
    KEY = key_file.read_text().strip()
    if not LABELS.exists():  # never re-seeded: that would wipe a listener's answers
        LABELS.write_text(json.dumps(seed(), ensure_ascii=False, indent=1))
    print(f"http://127.0.0.1:{PORT}/{KEY}/", flush=True)
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
