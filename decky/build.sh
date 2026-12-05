#!/usr/bin/env bash
# Builds the Decky Loader plugin (LimCore in the Steam Deck's Quick Access menu):
#   decky/build.sh   →   decky/out/LimCore-decky.zip
# Needs Node.js and pnpm (corepack enable). On the Deck: Decky → Settings → Developer mode on →
# Developer → Install plugin from ZIP (or from URL: the release repo's decky/LimCore-decky.zip).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
cd "$here"
pnpm install --frozen-lockfile
pnpm run typecheck
pnpm run build
stage="$here/out/stage/LimCore"
rm -rf "$here/out"
mkdir -p "$stage/dist"
cp plugin.json package.json main.py LICENSE-LSFG-VK "$stage/"
cp "$here/../LICENSE" "$stage/LICENSE"
cp dist/index.js "$stage/dist/"
(cd "$here/out/stage" && zip -qr "$here/out/LimCore-decky.zip" LimCore)
rm -rf "$here/out/stage"
echo "$here/out/LimCore-decky.zip"
