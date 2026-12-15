#!/usr/bin/env python3
"""Import a zip of session recordings into a directory under ASCII names.

    nix-shell --run "python3 -I scripts/import-recordings.py dump.zip audio/axel"

<dest>/MANIFEST.csv records file, original name, sha256, bytes, duration and source zip.
A recording whose sha256 is already in the manifest is skipped, so a later dump that
repeats old recordings imports only the new ones.
"""
import csv, hashlib, os, re, subprocess, sys, zipfile

MONTHS = {m: i + 1 for i, m in enumerate("jan feb mar apr maj jun jul aug sep okt nov dec".split())}
MONTHS |= {"may": 5, "oct": 10}
FIELDS = ["file", "original", "sha256", "bytes", "duration_s", "source"]


def slug(s):
    for a, b in ("æ", "ae"), ("ø", "oe"), ("å", "aa"):
        s = s.lower().replace(a, b)
    return re.sub(r"[^a-z0-9]+", "-", s).strip("-")


def new_name(original):
    folder, base = os.path.split(original)
    stem, ext = os.path.splitext(base)
    m = re.search(r"(\d+)\. (\w{3})\.?\s*(.*)$", stem)
    if not m or m[2].lower() not in MONTHS:
        return slug(stem).replace("-", "_") + ext.lower()
    parts = [slug(folder or stem[: m.start()]), f"{MONTHS[m[2].lower()]:02}-{int(m[1]):02}", slug(m[3])]
    return "_".join(p for p in parts if p) + ext.lower()


def main(zip_path, dest):
    manifest = os.path.join(dest, "MANIFEST.csv")
    rows = list(csv.DictReader(open(manifest))) if os.path.exists(manifest) else []
    seen = {r["sha256"] for r in rows}
    names = {r["file"] for r in rows}
    with zipfile.ZipFile(zip_path) as z:
        for info in z.infolist():
            if info.is_dir():
                continue
            data = z.read(info)
            sha = hashlib.sha256(data).hexdigest()
            if sha in seen:
                print(f"skip (already imported) {info.filename}")
                continue
            name = new_name(info.filename)
            assert name not in names, f"{info.filename}: {name} is taken by a different recording, rename by hand"
            path = os.path.join(dest, name)
            with open(path, "wb") as f:
                f.write(data)
            dur = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", path],
                                 capture_output=True, text=True, check=True).stdout.strip()
            rows.append(dict(file=name, original=info.filename, sha256=sha, bytes=len(data),
                             duration_s=round(float(dur)), source=os.path.basename(zip_path)))
            seen.add(sha)
            names.add(name)
            print(f"{info.filename} -> {name}")
    with open(manifest, "w", newline="") as f:
        w = csv.DictWriter(f, FIELDS)
        w.writeheader()
        w.writerows(rows)


if __name__ == "__main__":
    assert new_name("Mønten/Mønten 19. Jul..m4a") == "moenten_07-19.m4a"
    assert new_name("Klosterkælderen/Klosterkældee 24. Sep. Hamish jigs.m4a") == "klosterkaelderen_09-24_hamish-jigs.m4a"
    assert new_name("Mopf/MOPF 2026.wav") == "mopf_2026.wav"
    main(*sys.argv[1:])
