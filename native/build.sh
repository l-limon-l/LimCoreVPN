#!/usr/bin/env bash
# Builds the Go core (Xray-core) into app/libs/libcore.aar with gomobile.
# Requires ANDROID_HOME with an NDK installed (scripts/setup-android-sdk.sh --ndk).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/native/libcore"
OUT="$ROOT/app/libs/libcore.aar"
BIN="$ROOT/native/build/bin"

# Xray-core requires a recent Go; let the go command fetch it if the local one is older.
export GOTOOLCHAIN="${GOTOOLCHAIN:-go1.27.1}"
export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  ANDROID_NDK_HOME="$(find "$ANDROID_HOME/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1)"
  export ANDROID_NDK_HOME
fi
if [ ! -d "${ANDROID_NDK_HOME:-}" ]; then
  echo "NDK not found; run scripts/setup-android-sdk.sh --ndk" >&2
  exit 1
fi

cd "$SRC"
mkdir -p "$BIN" "$(dirname "$OUT")"
# Xray with LimCore's patches (native/xray-patch) in native/build/xray-core, which go.mod points at.
go run ./cmd/xray-patch >/dev/null
# Build the gomobile/gobind versions pinned in go.mod; gomobile finds gobind on PATH.
go build -o "$BIN/" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
export PATH="$BIN:$PATH"

# -checklinkname=0: github.com/wlynxg/anet (used by Xray) links to net internals.
gomobile bind \
  -target=android/arm64,android/arm,android/amd64 \
  -androidapi 26 \
  -trimpath \
  -ldflags="-s -w -buildid= -checklinkname=0" \
  -o "$OUT" \
  .

rm -f "${OUT%.aar}-sources.jar"
echo "Built $OUT ($(du -h "$OUT" | cut -f1))"
