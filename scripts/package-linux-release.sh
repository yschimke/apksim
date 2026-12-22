#!/bin/bash
# Packages a built Linux checkout as a self-contained tarball (no Docker required):
#   dist/apksim-VERSION-linux-<arch>.tar.gz + SHA256SUMS
# Usage: scripts/package-linux-release.sh VERSION [OUTDIR]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VERSION="${1:?usage: package-linux-release.sh VERSION [OUTDIR]}"
OUTDIR="${2:-$ROOT/dist}"

ARCH="$(uname -m)"
case "$ARCH" in
  x86_64|amd64) ARCH="x64" ;;
  aarch64|arm64) ARCH="arm64" ;;
esac
NAME="apksim-$VERSION-linux-$ARCH"

[[ -f "$ROOT/work/apksim.jar" ]] || { echo "package-linux-release.sh: run scripts/build.sh first" >&2; exit 2; }
[[ -d "$ROOT/work/runtime/lib" ]] || { echo "package-linux-release.sh: work/runtime/lib missing" >&2; exit 2; }

mkdir -p "$OUTDIR"
OUTDIR="$(cd "$OUTDIR" && pwd)"
STAGE="$(mktemp -d "$OUTDIR/stage-linux.XXXXXX")"
trap 'rm -rf "$STAGE"' EXIT

D="$STAGE/$NAME"
mkdir -p "$D/scripts" "$D/work"
cp "$ROOT/apksim" "$ROOT/LICENSE" "$ROOT/NOTICE" "$ROOT/README.md" "$D/"
cp "$ROOT/work/apksim.jar" "$D/work/"
cp -RL "$ROOT/work/runtime" "$D/work/runtime"
rm -f "$D/work/runtime/lib/.stamp" "$D/work/runtime/android-all-flat.jar.stamp"
for f in jdk.sh train.sh ctl.py drive.py instrument.py snapshot.py launch-options.tsv build-plugin.sh; do
  [[ -f "$ROOT/scripts/$f" ]] && cp "$ROOT/scripts/$f" "$D/scripts/"
done
if [[ -f "$ROOT/work/app.aot" ]]; then
  cp "$ROOT/work/app.aot" "$D/work/"
fi

TAR="$OUTDIR/$NAME.tar.gz"
tar -C "$STAGE" -czf "$TAR" "$NAME"
(cd "$OUTDIR" && sha256sum "$NAME.tar.gz" > "$NAME.SHA256SUMS")
echo "packaged $TAR"
cat "$OUTDIR/$NAME.SHA256SUMS"
