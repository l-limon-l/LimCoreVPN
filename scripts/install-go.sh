#!/usr/bin/env bash
set -euo pipefail
VERSION=go1.27.1
DEST="${1:-/opt/limcore-go}"
if [[ -x "$DEST/bin/go" ]] && [[ "$(GOTOOLCHAIN=local "$DEST/bin/go" version)" == "go version $VERSION "* ]]; then exit 0; fi
[[ "$(uname -s)" == Linux && "$(uname -m)" == x86_64 ]] || { echo 'Linux x86_64 required' >&2; exit 1; }
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
FILE="$VERSION.linux-amd64.tar.gz"
curl -fL --retry 3 'https://go.dev/dl/?mode=json&include=all' -o "$TMP/releases.json"
SHA=$(python3 - "$TMP/releases.json" "$FILE" <<'PY'
import json, sys
items=[f['sha256'] for r in json.load(open(sys.argv[1])) for f in r['files'] if f['filename']==sys.argv[2]]
if len(items)!=1: raise SystemExit('Pinned Go release not found in official metadata')
print(items[0])
PY
)
curl -fL --retry 3 "https://go.dev/dl/$FILE" -o "$TMP/go.tar.gz"
printf '%s  %s\n' "$SHA" "$TMP/go.tar.gz" | sha256sum -c -
mkdir -p "$DEST"
tar -xzf "$TMP/go.tar.gz" --strip-components=1 -C "$DEST"
