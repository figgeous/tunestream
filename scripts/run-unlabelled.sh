#!/usr/bin/env bash
# Runs every recording in a directory through the detector with no ground truth and
# writes the announced tunes (time, name, thesession id) to <dir>/results/<file>.txt.
# Smallest file first; a recording with a result file is skipped, so it resumes and
# only new recordings run after another import.
#   nix-shell --run "scripts/run-unlabelled.sh audio/axel [results dir, default audio/axel/results]"
set -euo pipefail
dir=${1:?usage: run-unlabelled.sh <audio dir>}
out_dir=${2:-$dir/results}
mkdir -p "$out_dir"
truth=$(mktemp)
trap 'rm -f "$truth"' EXIT
# ls fails when an extension has no files; that must not end the script under pipefail. -L sizes the audio behind a symlink.
{ ls -LSr "$dir"/*.{m4a,mp3,wav} 2>/dev/null || true; } | while read -r f; do
    out="$out_dir/$(basename "$f").txt"
    [ -s "$out" ] && continue
    echo "$(date +%T) $f"
    printf 'file,start_sec,tune_ids,name\n%s,?,0,(unlabelled)\n' "$f" > "$truth"
    # Written under a temporary name so an interrupted run leaves no result behind.
    nice -n 19 ./target/release/tunestream eval "$truth" > "$out.part"
    mv "$out.part" "$out"
done
echo "$(date +%T) done"
