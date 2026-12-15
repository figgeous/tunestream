#!/usr/bin/env python3
"""Turns finished labelling sheets (web/src/label.js) into a set-mode truth file.

    cd web && npx wrangler d1 execute tunestream --remote --json \\
        --command 'select id, json from label_sheets' > /tmp/sheets.json
    python3 -I scripts/sheets-to-truth.py /tmp/sheets.json audio/axel > truth-axel.csv

Only sheets ticked "finished" that cover a whole recording are used. Rows the listener marked
correct keep the detector's tune; a missed tune gets its id from a thesession.org link or an
exact name match in the tune index, otherwise `?` (played, not named). Wrong announcements and
"no tune playing" rows add nothing.
"""
import csv, json, os, re, sys

sheets_json, d = sys.argv[1:]
aliases = json.load(open(os.path.expanduser("~/.folkfriend/folkfriend-non-user-data.json")))["aliases"]
norm = lambda s: re.sub(r"[^a-z0-9 ]", "", re.sub(r"^the |, the$", "", s.lower().strip()).replace("-", " "))
by_name = {}
for tid, names in aliases.items():
    for n in names:
        by_name.setdefault(norm(n), set()).add(tid)
files = {os.path.splitext(r["file"])[0]: r["file"] for r in csv.DictReader(open(os.path.join(d, "MANIFEST.csv")))}
secs = lambda t: int(t.split(":")[0]) * 60 + int(t.split(":")[1])
# The truth file is split on commas from the right, so a name may not contain one.
clean = lambda s: re.sub(r"^(.*), The$", r"The \1", s).replace(",", "")

print("file,start_sec,tune_ids,name")
for row in json.load(open(sheets_json))[0]["results"]:
    sheet = json.loads(row["json"])
    if not sheet.get("done") or row["id"] not in files:
        print(f"skipped {row['id']}: not finished or not a whole recording", file=sys.stderr)
        continue
    seen = set()
    for r in sorted(sheet["rows"], key=lambda r: secs(r["t"])):
        if r["verdict"] == "correct":
            ids, name = r["det_id"], r["det"]
        elif r["verdict"] in ("missed", "unknown"):
            link = re.search(r"thesession\.org/tunes/(\d+)", r["name"] + " " + r["note"])
            name = re.sub(r"\s*-?\s*https?://\S+", "", r["name"]).strip()
            match = by_name.get(norm(name), set()) if name else set()
            ids = link[1] if link else "|".join(sorted(match, key=int)) or "?"
            if name and ids == "?":
                print(f"{row['id']} {r['t']}: no tune called {name!r} in the index, written as unnamed", file=sys.stderr)
            name = name or "(unnamed)"
        else:
            continue
        if ids in seen:  # played again later: set mode scores a tune once per file
            continue
        seen.add(ids) if ids != "?" else None
        print(f"{os.path.join(d, files[row['id']])},?,{ids},{clean(name)}")
