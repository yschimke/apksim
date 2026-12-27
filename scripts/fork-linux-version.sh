#!/bin/bash
# The version linux-release.yml publishes the commit that is checked out as, one line each to $GITHUB_OUTPUT or stdout:
# - sha: the commit.
# - version: YYYY.MM.DD (UTC), and .1, .2... after it once the day has a release. Empty when there is nothing to publish:
#   the commit is in the last release already, or only the docs have changed since.
# - previous: the last release's tag that this commit has in its history, for the notes; empty for the first one.
#   scripts/fork-linux-version.sh   (in a clone with its tags; DAY=YYYY.MM.DD in place of today)
set -euo pipefail
cd "$(dirname "$0")/.."
day="${DAY:-$(date -u +%Y.%m.%d)}"
sha="$(git rev-parse HEAD)"
version=""
# (Read before the tests: a git that fails there, as in a shallow clone, would count as an answer.)
released="$(git tag --contains HEAD --list 'linux-*')"
previous="$(git tag --merged HEAD --list 'linux-*' --sort=-version:refname)"
previous="${previous%%$'\n'*}"
changed=""
[[ -z "$previous" ]] || changed="$(git diff --no-renames --name-only "$previous..HEAD" | GITHUB_OUTPUT='' scripts/ci-changes.sh --files)"
if [[ -n "$released" ]]; then
  echo "$sha is in a release already" >&2
elif grep -qx code=false <<<"$changed"; then
  echo "only the docs have changed since $previous" >&2
else
  version="$day"
  n=0
  while git rev-parse -q --verify "refs/tags/linux-$version" >/dev/null; do version="$day.$((++n))"; done
fi
printf '%s\n' "sha=$sha" "version=$version" "previous=$previous" | tee -a "${GITHUB_OUTPUT:-/dev/null}"
