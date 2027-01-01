#!/usr/bin/env bash
# Builds the OpenWrt routing rule-sets into tools/routing/dist/: google_ai, aws/ip.json and spotify/ip.json are composed
# again from their upstream lists, then every source JSON is compiled with a pinned sing-box.
# itdoginfo and Re:filter are copied in beside them (mirror_lists.py), and every set with addresses gets a text
# list beside it for the OpenWrt app's interception by rules (scripts/ip_lists.py). Linux x86_64 (or WSL) with
# python3, curl and tar. "build.sh dev" stages and checks the beta in a separate directory.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CHANNEL="${1:-release}"
case "$CHANNEL" in
    release) DEST="$HERE/dist" ;;
    dev) DEST="$HERE/dist-dev" ;;
    *) echo "usage: $0 [dev|release]" >&2; exit 2 ;;
esac
VER=1.11.15
SHA=950af37eb2d7e55dddae34a18411cd617303fd99d2dc75bc76b6dd9fcd97d9c5
BIN="$HERE/.tools/sing-box-$VER"

if [ ! -x "$BIN" ]; then
    mkdir -p "$HERE/.tools"
    tmp="$(mktemp -d)"
    curl -fsSL -o "$tmp/sb.tar.gz" "https://github.com/SagerNet/sing-box/releases/download/v$VER/sing-box-$VER-linux-amd64.tar.gz"
    echo "$SHA  $tmp/sb.tar.gz" | sha256sum -c --quiet
    tar -xzf "$tmp/sb.tar.gz" -C "$tmp"
    install -m 755 "$tmp/sing-box-$VER-linux-amd64/sing-box" "$BIN"
    rm -rf "$tmp"
fi

work="$(mktemp -d "$HERE/.tools/build.XXXXXXXX")"
cleanup() {
    if [ -d "$work/previous" ] && [ ! -e "$DEST" ]; then
        mv "$work/previous" "$DEST" || return 1
    fi
    rm -rf "$work"
}
trap cleanup EXIT
mkdir "$work/out"
generated="$HERE"
if [ "$CHANNEL" = dev ]; then
    generated="$work"
    mkdir "$work"/{google_ai,aws,spotify}
fi
python3 "$HERE/scripts/compose_google_ai.py" "$generated/google_ai/domain.json"
python3 "$HERE/scripts/compose_aws.py" "$generated/aws/ip.json"
python3 "$HERE/scripts/compose_spotify.py" "$generated/spotify/ip.json"

compile() { "$BIN" rule-set compile --output "$work/out/$1.srs" "${3:-$HERE}/$2"; }
compile spotify spotify/domain.json
compile spotify_ip spotify/ip.json "$generated"
if [ "$CHANNEL" = dev ]; then
    mkdir "$work/out/ai"
    compile ai/claude_ip ai/ip.json
else
    compile ai ai/domain.json
    compile ai_ip ai/ip.json
    compile google_ai google_ai/domain.json "$generated"
fi
compile epicgames epicgames/domain.json
compile anydesk anydesk/domain.json
compile steam steam/domain.json
compile steam_ip steam/ip.json
compile github github/domain.json
compile github_ip github/ip.json
compile aws aws/domain.json
compile aws_ip aws/ip.json "$generated"
python3 "$HERE/mirror_lists.py" "$BIN" "$work/out" "$CHANNEL"
if [ "$CHANNEL" = dev ]; then
    python3 "$HERE/scripts/compose_dev.py" "$BIN" "$work/out" "$generated/google_ai/domain.json"
fi
python3 "$HERE/scripts/ip_lists.py" "$BIN" "$work/out" "$CHANNEL"
if [ "$CHANNEL" = dev ]; then
    python3 "$HERE/scripts/check_dev.py" "$BIN" "$work/out"
fi
# Keep the previous snapshot until every source and check succeeded.
if [ -d "$DEST" ]; then mv "$DEST" "$work/previous"; fi
mv "$work/out" "$DEST"
find "$DEST" -type f | wc -l
