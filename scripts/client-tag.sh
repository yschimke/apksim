#!/bin/bash
# Prints the release tag of the JVM client as it is in this checkout: client-HASH, over its sources and the script that
# builds it. client-release.yml publishes under it, so a client that did not change is never published twice.
set -euo pipefail
cd "$(dirname "$0")/.."
printf 'client-%s\n' "$(git ls-tree -r HEAD -- client/src scripts/build-client.sh | sha256sum | cut -c1-12)"
