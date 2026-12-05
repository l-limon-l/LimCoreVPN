#!/usr/bin/env bash
# Marks the commit a published build was made from: tag <platform>-<version> on HEAD of this
# repository, pushed to GitHub, so the source of every released binary can be found (GPL).
#   tools/release-tag.sh android 2.3.44
# A republished version moves its tag. Uncommitted changes in the source folders are warned
# about: the build then differs from the tagged commit.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[ $# -eq 2 ] || { echo "usage: $0 <android|windows|linux|openwrt> <version>" >&2; exit 2; }
TAG="$1-$2"
if [ -n "$(git -C "$ROOT" status --porcelain --untracked-files=no -- app shared native windows linux decky openwrt)" ]; then
    echo "warning: uncommitted changes in the sources; $TAG marks HEAD without them" >&2
fi
git -C "$ROOT" tag -f "$TAG" HEAD >/dev/null
git -C "$ROOT" push -q -f origin "refs/tags/$TAG" || echo "warning: could not push tag $TAG" >&2
echo "Tagged $TAG ($(git -C "$ROOT" rev-parse --short HEAD))"
