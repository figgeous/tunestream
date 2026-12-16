#!/usr/bin/env bash
# Builds the signed release bundle and, when ~/.tunestream/play-service-account.json exists, uploads it to the Play internal track.
set -euo pipefail
cd "$(dirname "$0")"
# cargo and gradle come from the Nix shell; re-exec inside it when run from outside.
[ -n "${ANDROID_HOME:-}" ] || exec direnv exec .. "$PWD/release.sh" "$@"
./sync-native.sh
if [ -f ~/.tunestream/play-service-account.json ]; then
  gradle --no-daemon -q publishBundle
  echo "uploaded versionCode $((1000 + $(git rev-list --count HEAD))) to the internal track"
else
  gradle --no-daemon -q bundleRelease
  echo "built app/build/outputs/bundle/release/app-release.aab (no service account, upload it in Play Console)"
fi
