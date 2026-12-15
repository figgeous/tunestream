#!/usr/bin/env python3
"""Turn `tunestream dupes` output into core/dupes.json: {extra_id: [canonical_id, canonical_name]}.

Pairs scoring >= THRESHOLD are joined into groups (union-find); the lowest tune ID in a group is
canonical, its name is the one the matcher shows for it.
usage: tunestream dupes --min-score 0.5 > dupes.csv && python3 dupes.py dupes.csv [threshold]
"""
import csv, json, sys

THRESHOLD = float(sys.argv[2]) if len(sys.argv) > 2 else 0.9
# Groups the live detector alternates between but whose stored contours differ in rhythm
# (reel vs slide settings of the same melody), so the pass scores them below the threshold.
MANUAL = [("1437", "8690", "6764")]  # The Ballintore Fancy
parent, names = {}, {}


def find(x):
    while parent.setdefault(x, x) != x:
        parent[x] = parent[parent[x]]
        x = parent[x]
    return x


for r in csv.DictReader(open(sys.argv[1])):
    names[r["tune_id"]] = r["name"]
    names[r["other_id"]] = r["other_name"]
    if float(r["score"]) >= THRESHOLD:
        a, b = find(r["tune_id"]), find(r["other_id"])
        if a != b:
            parent[max(a, b, key=int)] = min(a, b, key=int)

for group in MANUAL:
    for x in group:
        parent[find(x)] = find(group[0])
        names.setdefault(x, "")
out = {}
for x in list(parent):
    root = find(x)
    if root != x:
        out[x] = [root, names[root]]
json.dump(out, open("core/dupes.json", "w"), indent=0, sort_keys=True)
groups = len({find(x) for x in parent if find(x) != x})
print(f"{len(out)} tune IDs folded into {groups} canonical tunes at threshold {THRESHOLD}")
