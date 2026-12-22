#!/bin/bash
# Builds the tile host (wear-tile-host/), the APK that draws a Wear OS tile for the `tile` command, into
# work/runtime/wear-tile-host.apk. Needs the Android SDK; nothing else in apksim needs this APK.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
[[ -f "$ROOT/wear-tile-host/local.properties" ]] || printf 'sdk.dir=%s\n' "$SDK" > "$ROOT/wear-tile-host/local.properties"
(cd "$ROOT/wear-tile-host" && ../testapks/composeapp/gradlew -q assembleRelease)
mkdir -p "$ROOT/work/runtime"
# Renamed into place, so an instance that has the old one open keeps reading it.
cp "$ROOT/wear-tile-host/build/outputs/apk/release/wear-tile-host-release.apk" "$ROOT/work/runtime/wear-tile-host.apk.new"
mv -f "$ROOT/work/runtime/wear-tile-host.apk.new" "$ROOT/work/runtime/wear-tile-host.apk"
echo "built work/runtime/wear-tile-host.apk"
