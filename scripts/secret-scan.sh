#!/usr/bin/env bash
# Pre-push gate: gitleaks over every commit being pushed (all paths, vendor/ included). Fails closed.
# Called from .beads/hooks/pre-push with the remote name as $1 and git's pre-push lines on stdin.
set -euo pipefail
root=$(git rev-parse --path-format=absolute --git-common-dir)/.. # the main checkout: direnv is allowed there, and a worktree may not be
# gitleaks lives in the Nix shell; from a plain shell, go through direnv.
if command -v gitleaks >/dev/null; then gl=(gitleaks); else gl=(direnv exec "$root" gitleaks); fi
zero=0000000000000000000000000000000000000000
while read -r _local_ref local_sha _remote_ref remote_sha; do
  [ "$local_sha" = "$zero" ] && continue # branch delete
  if [ "$remote_sha" = "$zero" ]; then range="$local_sha --not --remotes=$1"; else range="$remote_sha..$local_sha"; fi
  if ! "${gl[@]}" git --no-banner --redact -v --log-opts="$range" . >&2; then
    echo >&2 "secret-scan: push blocked (gitleaks found a secret, or could not run). Fix the commit; never --no-verify a real key."
    exit 1
  fi
done
