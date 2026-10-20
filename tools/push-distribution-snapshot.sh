#!/usr/bin/env bash
# Keep binary distribution repositories at one current snapshot. Never use for source code.
# The caller has staged and committed the new installers, manifest and full CHANGELOG.
set -euo pipefail
REPO="$1"
case "$(git -C "$REPO" remote get-url origin)" in
    *l-limon-l/LimCore-Android|*l-limon-l/LimCore-Android.git|\
    *l-limon-l/LimCore-Desktop|*l-limon-l/LimCore-Desktop.git|\
    *l-limon-l/LimCore-Linux|*l-limon-l/LimCore-Linux.git) ;;
    *) echo "Refusing to rewrite an unexpected distribution repository" >&2; exit 1 ;;
esac

EXPECTED=$(git -C "$REPO" rev-parse refs/remotes/origin/main)
# A stale clone after a previous compaction must be refreshed before publication.
git -C "$REPO" merge-base --is-ancestor "$EXPECTED" HEAD || {
    echo "Local history is stale; clone the distribution repository again" >&2; exit 1;
}
TREE=$(git -C "$REPO" rev-parse 'HEAD^{tree}')
SNAPSHOT=$(git -C "$REPO" log -1 --format=%B | git -C "$REPO" commit-tree "$TREE")
# An intervening release must reject this push instead of losing its changes.
git -C "$REPO" push "--force-with-lease=refs/heads/main:$EXPECTED" origin "$SNAPSHOT:refs/heads/main"
git -C "$REPO" reset --soft "$SNAPSHOT"
