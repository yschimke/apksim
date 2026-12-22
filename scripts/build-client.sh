#!/bin/bash
# Builds the zero-dependency publishable JVM artifacts from #1050 into work/dist/:
#   - apksim-launcher.jar    (dev.apksim.client.*, zero runtime dependencies)
#   - apksim-plugin-api.jar  (dev.apksim.plugin.*, zero runtime dependencies)
#   - apksim-dex.jar         (dev.apksim.dex.*, ASM-only DEX-to-JVM translator)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"

OUT_DIR="$ROOT/work/dist"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-client-build.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$OUT_DIR" "$TMP/launcher" "$TMP/plugin-api" "$TMP/dex"

# 1. apksim-launcher.jar (pure JDK 22, zero dependencies)
find "$ROOT/client/src/main/java" -name "*.java" > "$TMP/launcher-sources.txt"
"$JDK/bin/javac" --release 22 -d "$TMP/launcher" @"$TMP/launcher-sources.txt"
"$JDK/bin/jar" cf "$OUT_DIR/apksim-launcher.jar.new" -C "$TMP/launcher" .
mv -f "$OUT_DIR/apksim-launcher.jar.new" "$OUT_DIR/apksim-launcher.jar"
echo "built $OUT_DIR/apksim-launcher.jar"

# 2. apksim-plugin-api.jar (extracted from work/apksim.jar: dev/apksim/plugin/* only)
if [[ -f "$ROOT/work/apksim.jar" ]]; then
  (cd "$TMP/plugin-api" && "$JDK/bin/jar" xf "$ROOT/work/apksim.jar" dev/apksim/plugin)
  "$JDK/bin/jar" cf "$OUT_DIR/apksim-plugin-api.jar.new" -C "$TMP/plugin-api" .
  mv -f "$OUT_DIR/apksim-plugin-api.jar.new" "$OUT_DIR/apksim-plugin-api.jar"
  echo "built $OUT_DIR/apksim-plugin-api.jar"

  # 3. apksim-dex.jar (extracted from work/apksim.jar: dev/apksim/dex/* only)
  (cd "$TMP/dex" && "$JDK/bin/jar" xf "$ROOT/work/apksim.jar" dev/apksim/dex)
  "$JDK/bin/jar" cf "$OUT_DIR/apksim-dex.jar.new" -C "$TMP/dex" .
  mv -f "$OUT_DIR/apksim-dex.jar.new" "$OUT_DIR/apksim-dex.jar"
  echo "built $OUT_DIR/apksim-dex.jar"
fi
