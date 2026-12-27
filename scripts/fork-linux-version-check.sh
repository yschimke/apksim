#!/bin/bash
# Checks scripts/fork-linux-version.sh, which decides what linux-release.yml publishes and as what, in a repository of its
# own: a first release, one that is out already, only docs since it, more of them on one day, and a git that fails.
set -euo pipefail
cd "$(dirname "$0")/.."
repo="$(mktemp -d)"
trap 'rm -rf "$repo"' EXIT
mkdir "$repo/scripts"
cp scripts/fork-linux-version.sh scripts/ci-changes.sh "$repo/scripts/"
cd "$repo"
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE  # as in a git hook
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
failed=0
commit() {  # commit FILE: a change of it
  mkdir -p "$(dirname "$1")"
  echo x >> "$1"
  git add -A
  git -c user.name=check -c user.email=check@example.invalid -c commit.gpgsign=false commit -qm "$1"
}
want() {  # want WHAT DAY VERSION PREVIOUS
  local got
  got="$(DAY="$2" GITHUB_OUTPUT='' scripts/fork-linux-version.sh 2>/dev/null | sed 1d | tr '\n' ' ')" || got="failed"
  [[ "$got" == "version=$3 previous=$4 " ]] || { echo "FAIL $1: $got" >&2; failed=1; }
}
git init -q
commit runtime/A.java
want "the first release" 2026.12.09 2026.12.09 ""
git tag linux-2026.12.09
want "a commit that is out already" 2026.12.10 "" linux-2026.12.09
commit docs/a.md
want "only docs since" 2026.12.10 "" linux-2026.12.09
commit runtime/A.java
want "the next day" 2026.12.10 2026.12.10 linux-2026.12.09
want "a second one that day" 2026.12.09 2026.12.09.1 linux-2026.12.09
for n in "" .1 .2 .3 .4 .5 .6 .7 .8 .9 .10; do git tag "linux-2026.12.10$n"; commit runtime/A.java; done
want "after the tenth of a day" 2026.12.10 2026.12.10.11 linux-2026.12.10.10
commit runtime/A.java
git tag linux-2026.12.11
git checkout -q HEAD~1
want "one without a tag that a later release has" 2026.12.12 "" linux-2026.12.10.10
git checkout -q linux-2026.12.10
want "older than the last release" 2026.12.11 "" linux-2026.12.10
# A git that cannot answer is not "nothing is released".
git checkout -q -
rm -f ".git/objects/$(git rev-parse HEAD~3 | sed 's,^..,&/,')"
if DAY=2026.12.11 GITHUB_OUTPUT='' scripts/fork-linux-version.sh >/dev/null 2>&1; then
  echo "FAIL a history with a commit missing: no failure" >&2
  failed=1
fi
[[ "$failed" == 0 ]] && echo "fork-linux-version-check: ok"
exit "$failed"
