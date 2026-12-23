#!/bin/bash
# Publishes apksim's modular JVM artifacts to the local Maven repository (~/.m2/repository)
# under a configurable Maven groupId (default: dev.apksim; e.g. GROUP_ID=ee.schimke.apksim).
#
# Artifacts published:
#   - <GROUP_ID>:apksim-launcher:<VERSION>    (zero runtime deps)
#   - <GROUP_ID>:apksim-plugin-api:<VERSION>  (zero runtime deps)
#   - <GROUP_ID>:apksim-dex:<VERSION>         (ASM-only DEX-to-JVM translator)
#
# Usage:
#   GROUP_ID=ee.schimke.apksim VERSION=0.1.0-SNAPSHOT scripts/publish-maven-local.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GROUP_ID="${GROUP_ID:-dev.apksim}"
VERSION="${VERSION:-0.1.0-SNAPSHOT}"
M2_REPO="${M2_REPO:-$HOME/.m2/repository}"
GROUP_PATH="${GROUP_ID//./\/}"

"$ROOT/scripts/build-client.sh"

# Two more jars, out of the runtime's: the plugin interfaces, and the DEX translator (it needs only ASM).
source "$ROOT/scripts/jdk.sh"
[[ -f "$ROOT/work/apksim.jar" ]] || { echo "publish-maven-local.sh: run scripts/build.sh first" >&2; exit 2; }
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
for part in plugin:plugin-api dex:dex; do
  out="$ROOT/work/dist/apksim-${part#*:}.jar"
  mkdir "$TMP/${part%%:*}"
  (cd "$TMP/${part%%:*}" && "$JDK/bin/jar" xf "$ROOT/work/apksim.jar" "dev/apksim/${part%%:*}")
  "$JDK/bin/jar" cf "$out.new" -C "$TMP/${part%%:*}" .
  mv -f "$out.new" "$out"
done

ASM_VER="$(ls "$ROOT"/work/runtime/lib/asm-[0-9]*.jar 2>/dev/null | sed -E 's/.*asm-([0-9][^/]*)\.jar/\1/' | sort -V | tail -1 || echo "9.7.1")"

publish_artifact() {
  local artifact="$1"
  local jar="$2"
  local desc="$3"
  local deps="$4"
  [[ -f "$jar" ]] || { echo "publish-maven-local.sh: missing $jar" >&2; exit 2; }

  local dir="$M2_REPO/$GROUP_PATH/$artifact/$VERSION"
  mkdir -p "$dir"
  cp -f "$jar" "$dir/$artifact-$VERSION.jar"

  cat > "$dir/$artifact-$VERSION.pom" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>$GROUP_ID</groupId>
  <artifactId>$artifact</artifactId>
  <version>$VERSION</version>
  <packaging>jar</packaging>
  <name>$artifact</name>
  <description>$desc</description>
  <licenses>
    <license>
      <name>Apache License, Version 2.0</name>
      <url>https://www.apache.org/licenses/LICENSE-2.0.txt</url>
    </license>
  </licenses>
$deps</project>
EOF

  local updated
  updated="$(date -u +%Y%m%d%H%M%S)"
  cat > "$M2_REPO/$GROUP_PATH/$artifact/maven-metadata-local.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<metadata>
  <groupId>$GROUP_ID</groupId>
  <artifactId>$artifact</artifactId>
  <versioning>
    <versions>
      <version>$VERSION</version>
    </versions>
    <lastUpdated>$updated</lastUpdated>
  </versioning>
</metadata>
EOF
  echo "published $GROUP_ID:$artifact:$VERSION -> $dir"
}

publish_artifact "apksim-launcher" "$ROOT/work/dist/apksim-launcher.jar" \
  "Zero-dependency pure-JVM client and launcher library for apksim" ""

publish_artifact "apksim-plugin-api" "$ROOT/work/dist/apksim-plugin-api.jar" \
  "Opt-in plugin SPI for apksim external SDK integrations" ""

DEX_DEPS="  <dependencies>
    <dependency>
      <groupId>org.ow2.asm</groupId>
      <artifactId>asm</artifactId>
      <version>$ASM_VER</version>
    </dependency>
    <dependency>
      <groupId>org.ow2.asm</groupId>
      <artifactId>asm-tree</artifactId>
      <version>$ASM_VER</version>
    </dependency>
  </dependencies>
"
publish_artifact "apksim-dex" "$ROOT/work/dist/apksim-dex.jar" \
  "Fast on-demand DEX-to-JVM bytecode translator from apksim" "$DEX_DEPS"
