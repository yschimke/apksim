#!/bin/bash
# --experimental-play-services against the unmodified clients (a manual check, like the pilots' own): each fixture's
# tests pass with all the pilots there, two fixtures at a time. Fixtures that are not built are built first.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-play-services-check.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

# tests FIXTURE [OPTS...]
tests() {
  local name="$1" out="$ROOT/testapks/$1/build/outputs/apk"
  shift
  "$ROOT/apksim" --instrument "$out/androidTest/debug/$name-debug-androidTest.apk" --experimental-play-services "$@" \
    "$out/debug/$name-debug.apk" >"$TMP/$name" 2>&1 || true
  if grep -qE '^OK \([0-9]+ tests\)' "$TMP/$name"; then
    echo "OK: $name, $(grep -oE '^OK \([0-9]+ tests\)' "$TMP/$name" | tr -dc 0-9) tests"
  else
    sed -n '/^There w/,$p' "$TMP/$name" | grep . || tail -20 "$TMP/$name"
    echo "FAIL: $name"
    return 1
  fi
}

ALL=(messaging-fixture signin-fixture play-store-fixture maps-fixture utilities-fixture ads-fixture wallet-fixture cast-fixture nearby-fixture home-fixture)
for name in "${ALL[@]}"; do
  [[ -f "$ROOT/testapks/$name/build/outputs/apk/androidTest/debug/$name-debug-androidTest.apk" ]] && continue
  (cd "$ROOT" && testapks/composeapp/gradlew -p "testapks/$name" assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
done

FAILED=0
tests messaging-fixture --permissions grant & A=$!
tests signin-fixture --jvm "-Dapksim.google.accounts=ada.lovelace@example.com grace@example.com" & B=$!
wait $A || FAILED=1; wait $B || FAILED=1
tests play-store-fixture --start-activities & A=$!
tests maps-fixture & B=$!
wait $A || FAILED=1; wait $B || FAILED=1
tests utilities-fixture --start-activities & A=$!
tests ads-fixture & B=$!
wait $A || FAILED=1; wait $B || FAILED=1
tests wallet-fixture & A=$!
tests cast-fixture & B=$!
wait $A || FAILED=1; wait $B || FAILED=1
tests nearby-fixture & A=$!
tests home-fixture & B=$!
wait $A || FAILED=1; wait $B || FAILED=1
[[ $FAILED == 0 ]] || exit 1
echo "play-services-check: ALL PASSED"
