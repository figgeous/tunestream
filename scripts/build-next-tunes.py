#!/usr/bin/env python3
"""Build android/app/src/main/assets/next-tunes.json from thesession.org's sets dump.

For every tune, the five tunes most often played directly after it in member-saved sets:
{"<tune_id>": [["<follower_id>", "<name>", <count>, "<mode>", "<meter>", "<opening bars, ABC>"], ...]}.
Counts are kept so the app can weight a random pick. The bars come from the setting most often used in sets
in that mode, so they agree with the key shown beside them. Reads csv/sets.csv from github.com/adactio/TheSession-data (ODbL for the database, plus a contents licence that prohibits LLM use; see its LICENSE.md).

Usage: scripts/build-next-tunes.py [path/to/sets.csv]   (downloads it when omitted)
"""
import collections, csv, json, re, sys, urllib.request
from pathlib import Path

URL = "https://raw.githubusercontent.com/adactio/TheSession-data/main/csv/sets.csv"
OUT = Path(__file__).resolve().parent.parent / "android/app/src/main/assets/next-tunes.json"
TOP = 5
BARS = 4

def opening(abc):
    """The first BARS bars as one line of ABC, plus the pickup when there is one; chord symbols, grace notes and decorations dropped."""
    abc = re.sub(r'"[^"]*"|\{[^}]*\}|![^!]*!|\\', "", abc)
    chunks = [" ".join(c.split()) for c in re.split(r"\|\]|\[\||\|\||\|:|:\||::|\|", abc)]
    chunks = [re.sub(r"^\[?\d ?", "", c) for c in chunks if re.search(r"[A-Ga-gz]", c)]  # also drops a first/second-ending number
    notes = lambda c: len(re.findall(r"[A-Ga-gz]", c))
    # shortcut: a first bar with under half the notes of the second is taken as a pickup; count durations if that misjudges tunes that open on long notes.
    pickup = len(chunks) > 1 and notes(chunks[0]) * 2 < notes(chunks[1])
    return "|".join(chunks[:BARS + pickup]) + "|"

assert opening('|:D|Eeed e2 BA|GBAF GFEF|Dddc d2 AF|GBAG FDDF|\r\nEeed efge|') == "D|Eeed e2 BA|GBAF GFEF|Dddc d2 AF|GBAG FDDF|"
assert opening('A2 FA|dBAF|1 dBAF ADDB:|[2 dBAF ADD2|GABc|') == "A2 FA|dBAF|dBAF ADDB|dBAF ADD2|"
assert opening('"G"G3A {c}Bcdg|e~B3 eBdB|\r\n~G3A B2dB|ABBA GEDE|~G3A Bcdg|') == "G3A Bcdg|e~B3 eBdB|~G3A B2dB|ABBA GEDE|"

csv.field_size_limit(10**8)
src = open(sys.argv[1], encoding="utf-8") if len(sys.argv) > 1 else urllib.request.urlopen(URL)
if not hasattr(src, "encoding"):
    import io; src = io.TextIOWrapper(src, encoding="utf-8")

sets, names, modes = collections.defaultdict(list), {}, collections.defaultdict(collections.Counter)
settings, bars = collections.defaultdict(collections.Counter), {}  # (tune, mode) -> setting use counts; setting -> (meter, opening bars)
for r in csv.DictReader(src):
    sets[r["tuneset"]].append((int(r["settingorder"]), r["tune_id"]))
    names[r["tune_id"]] = r["name"]
    modes[r["tune_id"]][r["mode"]] += 1
    settings[r["tune_id"], r["mode"]][r["setting_id"]] += 1
    if r["setting_id"] not in bars: bars[r["setting_id"]] = (r["meter"], opening(r["abc"]))

following = collections.defaultdict(collections.Counter)
for members in sets.values():
    ids = [t for _, t in sorted(members)]
    for a, b in zip(ids, ids[1:]):
        if a != b:
            following[a][b] += 1

def display(name):  # "Kesh, The" -> "The Kesh"
    head, sep, art = name.rpartition(", ")
    return f"{art} {head}" if sep and art in ("The", "A", "An") else name

def row(b, n):
    mode = modes[b].most_common(1)[0][0]
    return [b, display(names[b]), n, mode, *bars[settings[b, mode].most_common(1)[0][0]]]

table = {a: [row(b, n) for b, n in c.most_common(TOP)] for a, c in following.items()}
OUT.write_text(json.dumps(table, separators=(",", ":"), ensure_ascii=False))
assert table["27"][0][1] == "Cooley's", table["27"]  # Drowsy Maggie -> Cooley's
print(f"{len(sets)} sets, {len(table)} tunes with followers, {OUT.stat().st_size // 1024} KB -> {OUT}")
