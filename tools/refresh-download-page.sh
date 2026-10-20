#!/usr/bin/env bash
# Explicit manual replacement for the old scheduled README workflow.
set -euo pipefail
REPO="${1:-}"
if [[ -z "$REPO" ]]; then
    REPO=$(mktemp -d)
    trap 'rm -rf "$REPO"' EXIT
    git clone --depth 1 https://github.com/l-limon-l/LimCore.git "$REPO"
fi
git -C "$REPO" pull --ff-only origin main
(cd "$REPO" && node scripts/update-readme.mjs)
git -C "$REPO" add README.md
if ! git -C "$REPO" diff --cached --quiet; then
    git -C "$REPO" -c user.name=l-limon-l -c user.email=231210146+l-limon-l@users.noreply.github.com commit -m 'Refresh published application versions'
    git -C "$REPO" push origin HEAD:main
fi
