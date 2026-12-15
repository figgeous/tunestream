#!/usr/bin/env python3
"""Prints SQL that seeds labelling sheets (web/src/label.js) from detector results.

    scripts/label-sheets.py audio/axel klosterkaelderen_10-29_1.m4a mopf_2026.wav:30-60 > seed.sql
    cd web && npx wrangler d1 execute tunestream --remote --file ../seed.sql

A `:FROM-TO` suffix limits a sheet to those minutes. INSERT OR IGNORE: re-seeding never
overwrites a sheet somebody has started filling in.
"""
import csv, json, os, re, sys, time

d, *specs = sys.argv[1:]
manifest = {r["file"]: r for r in csv.DictReader(open(os.path.join(d, "MANIFEST.csv")))}
for spec in specs:
    file, _, span = spec.partition(":")
    r = manifest[file]
    lo, hi = (int(x) * 60 for x in span.split("-")) if span else (0, int(r["duration_s"]))
    text = open(os.path.join(d, "results", file + ".txt")).read()
    rows = [dict(t=f"{int(t) // 60}:{int(t) % 60:02}", det=name.strip().title(), det_id=tid, verdict="", name="", note="")
            for name, tid, t in re.findall(r"^  \? (.*) \[(\d+)\]\s+(\d+)s", text, re.M) if lo <= int(t) < hi]
    sheet = dict(title=os.path.basename(r["original"]),
                 span=f"Only minutes {span.replace('-', ' to ')} of this recording" if span else f"Whole recording, {round(int(r['duration_s']) / 60)} min",
                 rows=rows)
    sid = os.path.splitext(file)[0] + (f"_{span}" if span else "")
    q = lambda s: "'" + s.replace("'", "''") + "'"
    print(f"INSERT OR IGNORE INTO label_sheets (id, json, updated) VALUES ({q(sid)}, {q(json.dumps(sheet, ensure_ascii=False))}, {int(time.time() * 1000)});")
