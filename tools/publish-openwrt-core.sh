#!/usr/bin/env bash
# Publishes LimCore's sing-box-extended build (source: openwrt/core) to LimCoreWRT: the
# OpenWrt packages become assets of a core-<version> release there, and core.json in the
# repo names them per OpenWrt arch with size and sha256. core_mgmt.uc on the router reads
# core.json the way it reads update.json (GitHub first, then the mirror) and installs from
# the release. The release is never marked latest: routers up to 2.0.4 take the latest
# release of LimCoreWRT for an app version, and the bridge release v2.1.0 must stay that.
#
#   tools/publish-openwrt-core.sh [packages folder] [path to the LimCoreWRT clone]
#
# Without a folder it takes the packages of the newest successful "OpenWrt core" CI run of
# this commit. Needs gh with write access to LimCoreWRT (GH_TOKEN in CI).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FILES="${1:-}"
REPO="${2:-$ROOT/../LimCoreWRT}"
VERSION=$(tr -d ' \r\n' < "$ROOT/openwrt/core/VERSION")
TAG="core-$VERSION"

if [ -z "$FILES" ]; then
    COMMIT=$(git -C "$ROOT" rev-parse HEAD)
    RUN=$(gh run list -R l-limon-l/LimCoreVPN -w "OpenWrt core" -b main --status success --json databaseId,headSha \
        -q "map(select(.headSha == \"$COMMIT\")) | .[0].databaseId")
    [ -n "$RUN" ] || { echo "no successful OpenWrt core build of $COMMIT yet" >&2; exit 1; }
    FILES=$(mktemp -d)
    gh run download "$RUN" -R l-limon-l/LimCoreVPN -p 'core-*' -D "$FILES"
    find "$FILES" -mindepth 2 -type f -exec mv -t "$FILES" {} +
fi
ls "$FILES"/sing-box-extended_"${VERSION}"_openwrt_*.apk >/dev/null 2>&1 || { echo "no packages of $VERSION in $FILES" >&2; exit 1; }

[ -d "$REPO/.git" ] || git clone https://github.com/l-limon-l/LimCoreWRT "$REPO"
git -C "$REPO" pull --ff-only origin main 2>/dev/null || true

if gh release view "$TAG" -R l-limon-l/LimCoreWRT >/dev/null 2>&1; then
    gh release upload "$TAG" -R l-limon-l/LimCoreWRT --clobber "$FILES"/sing-box-extended_"${VERSION}"_openwrt_*
else
    gh release create "$TAG" -R l-limon-l/LimCoreWRT --latest=false --title "sing-box-extended $VERSION" \
        --notes "sing-box-extended $VERSION, LimCore's build for OpenWrt (AmneziaWG 3.1 support). Installed by LimCore from core.json." \
        "$FILES"/sing-box-extended_"${VERSION}"_openwrt_*
fi

PYTHON=""
for candidate in python3 python py; do
    if command -v "$candidate" >/dev/null 2>&1 && "$candidate" -c 'import sys' >/dev/null 2>&1; then PYTHON="$candidate"; break; fi
done
[ -n "$PYTHON" ] || { echo "python3 is needed" >&2; exit 1; }

"$PYTHON" - "$FILES" "$REPO" "$VERSION" "$TAG" <<'PY'
import datetime, hashlib, json, os, re, sys
files, repo, version, tag = sys.argv[1:5]
pattern = re.compile(r"^sing-box-extended_" + re.escape(version) + r"_openwrt_(.+)\.(apk|ipk)$")
out = {}
for name in sorted(os.listdir(files)):
    m = pattern.match(name)
    if not m:
        continue
    data = open(os.path.join(files, name), "rb").read()
    out.setdefault(m.group(1), {})[m.group(2)] = {
        "file": name, "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
manifest = {"version": version, "date": datetime.date.today().isoformat(), "tag": tag, "files": out}
open(os.path.join(repo, "core.json"), "w", encoding="utf-8", newline="\n").write(json.dumps(manifest, indent=2) + "\n")
print(f"core.json: {len(out)} archs")
PY

git -C "$REPO" add core.json
git -C "$REPO" commit -m "sing-box-extended $VERSION"
git -C "$REPO" push origin HEAD:main
echo "Published core $VERSION"
