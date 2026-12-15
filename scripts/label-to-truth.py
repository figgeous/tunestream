#!/usr/bin/env python3
"""Turns a label-server.py sheet into a set-mode truth file.

    scripts/label-to-truth.py audio/zoom/label \\
        audio/zoom/zoom_2026-11-24_1.mp3:0 audio/zoom/zoom_2026-11-24_2.mp3:7456.085 > truth-zoom.csv

Each file:offset is a recording and where it starts in the joined audio. Used: agreed.json (tunes
the app and the detector both heard), rows marked correct, and rows marked wrong/missed/unknown
that carry a thesession.org link to what was really played. Everything else adds nothing.
"""
import json, os, re, sys

d, *parts = sys.argv[1:]
parts = sorted(((float(o), f) for f, o in (p.rsplit(":", 1) for p in parts)), reverse=True)
secs = lambda t: int(t.split(":")[0]) * 60 + int(t.split(":")[1])
# The truth file is split on commas from the right, so a name may not contain one.
clean = lambda s: re.sub(r"^(.*), The$", r"The \1", s, flags=re.I).replace(",", "")
load = lambda n: json.load(open(os.path.join(d, n)))

rows = [dict(r, verdict="correct") for r in load("agreed.json")] + load("labels.json")["rows"]
seen = set()
print("file,start_sec,tune_ids,name")
for r in sorted(rows, key=lambda r: secs(r["t"])):
    link = re.search(r"thesession\.org/tunes/(\d+)", r["name"] + " " + r["note"])
    if r["verdict"] == "correct":
        tid, name = r["det_id"], r["det"]
    elif r["verdict"] in ("wrong", "missed", "unknown") and link:
        tid, name = link[1], re.sub(r"\s*-?\s*https?://\S+", "", r["name"]).strip() or "(unnamed)"
    else:
        if r["verdict"] and r["verdict"] != "none" and (r["name"] or r["note"]):
            print(f"{r['t']}: {r['verdict']} without a thesession.org link, left out: {r['name']!r}", file=sys.stderr)
        continue
    f = next(f for o, f in parts if secs(r["t"]) >= o)
    if (f, tid) not in seen:  # played again later: set mode scores a tune once per file
        seen.add((f, tid))
        print(f"{f},?,{tid},{clean(name)}")
