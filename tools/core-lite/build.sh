#!/usr/bin/env bash
# The lite sing-box core for small routers: shtorm-7/sing-box-extended built by LimCore from its
# own source, with only the features LimCore uses on a router, and published on
# limcore.org/updates/core/ (core_mgmt.uc on the router reads update.json there).
#
#   tools/core-lite/build.sh [tag]        # build, e.g. v1.14.3-extended-2.7.3 (default: latest)
#   tools/core-lite/build.sh [tag] --publish
#
# Same version as the full core plus "-lite". The source is checked out unpatched at the tag;
# Go from PATH (GOTOOLCHAIN fetches the version go.mod asks for). Static, CGO off, one gzipped
# binary per Go architecture; the router maps its OpenWrt arch to one of them (lite_arch()).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK="${LIMCORE_CORE_LITE_WORK:-$ROOT/../core-lite-build}"
REPO="${LIMCORE_CORE_LITE_REPO:-$ROOT/../LimCore-Core}"
UPSTREAM=https://github.com/shtorm-7/sing-box-extended

TAG="${1:-}"
PUBLISH=0
for a in "$@"; do [ "$a" = --publish ] && PUBLISH=1; done
[ "$TAG" = --publish ] && TAG=""
if [ -z "$TAG" ]; then
    TAG=$(git ls-remote --tags --refs "$UPSTREAM" 'v*-extended-*' | sed 's#.*refs/tags/##' |
        grep -E '^v[0-9]+\.[0-9]+\.[0-9]+-extended-[0-9.]+$' | sort -V | tail -1)
fi
[ -n "$TAG" ] || { echo "Could not find the latest upstream tag" >&2; exit 1; }
VERSION="${TAG#v}-lite"

# What LimCore's router app uses: QUIC (Hysteria2/TUIC), WireGuard and AmneziaWG, uTLS (REALITY),
# gVisor (TUN stacks, WireGuard), Clash API (delays, groups, node choice), DHCP DNS. Left out:
# Tailscale, OpenVPN, OpenConnect, MASQUE, Cloudflared, ACME, admin panel and the rest.
TAGS="with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_clash_api,badlinkname,tfogo_checklinkname0"

mkdir -p "$WORK"
SRC="$WORK/src"
rm -rf "$SRC"
git clone -q -c advice.detachedHead=false --depth 1 --branch "$TAG" "$UPSTREAM" "$SRC"
COMMIT=$(git -C "$SRC" rev-parse HEAD)
LDFLAGS_SHARED=$(cat "$SRC/release/LDFLAGS")
echo "Building $VERSION from $COMMIT"

OUT="$WORK/out"
rm -rf "$OUT"
mkdir -p "$OUT/lite"
# name GOARCH extra-env
TARGETS="arm64:arm64: armv7:arm:GOARM=7 armv5:arm:GOARM=5 mips:mips:GOMIPS=softfloat mipsle:mipsle:GOMIPS=softfloat amd64:amd64: 386:386:GO386=softfloat riscv64:riscv64:"
for t in $TARGETS; do
    name="${t%%:*}"; rest="${t#*:}"; goarch="${rest%%:*}"; extra="${rest#*:}"
    echo "  $name"
    (
        cd "$SRC"
        export GOOS=linux GOARCH="$goarch" CGO_ENABLED=0
        [ -n "$extra" ] && export "$extra"
        go build -trimpath -tags "$TAGS" \
            -ldflags "-X 'github.com/sagernet/sing-box/constant.Version=$VERSION' $LDFLAGS_SHARED -s -w -buildid=" \
            -o "$OUT/sing-box-$name" ./cmd/sing-box
    )
    gzip -9 -n -c "$OUT/sing-box-$name" > "$OUT/lite/sing-box-lite-$name.gz"
done

export LIMCORE_CORE_REPO="$REPO"
PY="$(command -v python3 >/dev/null && python3 -c "" 2>/dev/null && echo python3 || echo python)"
"$PY" - "$OUT" "$VERSION" "$TAG" "$COMMIT" "$TAGS" <<'PY'
import datetime, hashlib, json, os, sys
out, version, tag, commit, tags = sys.argv[1:]
files = {}
for gz in sorted(os.listdir(os.path.join(out, "lite"))):
    name = gz[len("sing-box-lite-"):-len(".gz")]
    data = open(os.path.join(out, "lite", gz), "rb").read()
    files[name] = {
        "file": "lite/" + gz,
        "size": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "unpacked": os.path.getsize(os.path.join(out, "sing-box-" + name)),
    }
# The full core's mirror (tools/core-full/sync.sh) lives in the same update.json: keep it.
full = None
try:
    full = json.load(open(os.path.join(os.environ["LIMCORE_CORE_REPO"], "update.json"), encoding="utf-8")).get("full")
except (OSError, ValueError, KeyError):
    pass
manifest = {
    "version": version,
    "date": datetime.date.today().isoformat(),
    "upstream": {"repo": "shtorm-7/sing-box-extended", "tag": tag, "commit": commit},
    "tags": tags,
    "files": files,
}
if full:
    manifest["full"] = full
open(os.path.join(out, "update.json"), "w", encoding="utf-8", newline="\n").write(json.dumps(manifest, indent=2) + "\n")
for k, v in files.items():
    print("  %-8s %5.1f MB packed, %5.1f MB unpacked" % (k, v["size"] / 1048576, v["unpacked"] / 1048576))
PY

[ "$PUBLISH" = 1 ] || { echo "Built in $OUT (not published; add --publish)"; exit 0; }

# The snapshot lives in a local git folder like the other platforms' (no remote).
[ -d "$REPO/.git" ] || { mkdir -p "$REPO" && git -C "$REPO" init -q -b main; }
rm -rf "$REPO/lite"
cp -r "$OUT/lite" "$REPO/lite"
cp "$OUT/update.json" "$REPO/update.json"
printf 'update.json text eol=lf\nlite/** binary\n' > "$REPO/.gitattributes"
git -C "$REPO" add -A
git -C "$REPO" commit -q -m "Lite core $VERSION" || true
bash "$ROOT/tools/publish-to-site.sh" "$REPO" core
echo "Published lite core $VERSION"
