#!/usr/bin/env bash
# Removes a reported share page: ./takedown.sh <id>, the 10 characters after /s/ in its link. The app that made it sees the link as gone.
set -euo pipefail
cd "$(dirname "$0")"
[[ "${1:-}" =~ ^[A-Za-z0-9]{10}$ ]] || { echo "usage: $0 <10-character share id>" >&2; exit 2; }
npx wrangler d1 execute tunestream --remote --command "UPDATE shares SET deleted = 1, json = '{}' WHERE id = '$1'"
