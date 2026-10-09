#!/usr/bin/env bash
# Publishes the OpenWrt app to github.com/l-limon-l/LimCoreWRT, which holds only release files:
# install.sh, update.json, packages/ and the signing key. Routers read update.json there
# (install.sh, limcore-update, the LuCI update check). Bump PKG_VERSION in openwrt/Makefile and
# push main first: the packages are the ones CI built (.github/workflows/openwrt.yml) for that
# commit, unless a folder with them is given.
#
#   tools/publish-openwrt-release.sh <notes-ru.md> <notes-en.md> [packages folder] [path to the LimCoreWRT clone]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NOTES_RU="$1"
NOTES_EN="$2"
FILES="${3:-}"
REPO="${4:-$ROOT/../LimCoreWRT}"
VERSION=$(awk -F 'PKG_VERSION:=' 'NF > 1 {print $2}' "$ROOT/openwrt/Makefile" | xargs)

if [ -z "$FILES" ]; then
    # The artifact of the newest successful CI run of this commit.
    COMMIT=$(git -C "$ROOT" rev-parse HEAD)
    RUN=$(gh run list -R l-limon-l/LimCoreVPN -w OpenWrt -b main --status success --json databaseId,headSha \
        -q "map(select(.headSha == \"$COMMIT\")) | .[0].databaseId")
    [ -n "$RUN" ] || { echo "no successful OpenWrt build of $COMMIT yet" >&2; exit 1; }
    FILES=$(mktemp -d)
    gh run download "$RUN" -R l-limon-l/LimCoreVPN -n LimCoreWRT-packages -D "$FILES"
fi
for f in luci-app-limcore_${VERSION}_all.apk luci-app-limcore_${VERSION}_all.ipk luci-app-limcore_${VERSION}_all-legacy.ipk LimCoreWRT.pub; do
    [ -f "$FILES/$f" ] || { echo "no $f in $FILES" >&2; exit 1; }
done

[ -d "$REPO/.git" ] || git clone https://github.com/l-limon-l/LimCoreWRT "$REPO"
git -C "$REPO" rev-parse -q --verify HEAD >/dev/null || { echo "$REPO is not a clone of LimCoreWRT" >&2; exit 1; }
git -C "$REPO" pull --ff-only origin main 2>/dev/null || true

PYTHON=""
for candidate in python3 python py; do
    if command -v "$candidate" >/dev/null && "$candidate" -c "pass" 2>/dev/null; then PYTHON="$candidate"; break; fi
done
[ -n "$PYTHON" ] || { echo "Python 3 not found" >&2; exit 1; }

# Version-free names: update.json points at them, older ones stay in git history.
rm -rf "$REPO/packages"
mkdir -p "$REPO/packages"
for f in "$FILES"/*.apk "$FILES"/*.ipk; do
    b=$(basename "$f")
    cp "$f" "$REPO/packages/${b/_${VERSION}_/_}"
done
cp "$FILES/LimCoreWRT.pub" "$REPO/LimCoreWRT.pub"
cp "$ROOT/openwrt/install.sh" "$ROOT/openwrt/LICENSE" "$ROOT/openwrt/README.md" "$ROOT/openwrt/README_ru.md" "$REPO/"
printf '*.sh text eol=lf\nupdate.json text eol=lf\npackages/** binary\n' > "$REPO/.gitattributes"

"$PYTHON" - "$REPO" "$VERSION" "$NOTES_RU" "$NOTES_EN" <<'PY'
import datetime, hashlib, json, os, sys
repo, version, notes_ru, notes_en = sys.argv[1:]
def asset(path):
    data = open(os.path.join(repo, path), "rb").read()
    return {"file": path, "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
def kinds(name):
    # Keys are jsonfilter paths on the router: no dashes.
    return {
        "apk": asset(f"packages/{name}_all.apk"),
        "ipk": asset(f"packages/{name}_all.ipk"),
        "ipk_legacy": asset(f"packages/{name}_all-legacy.ipk"),
    }
ru, en = open(notes_ru, encoding="utf-8").read().strip(), open(notes_en, encoding="utf-8").read().strip()
manifest = {
    "version": version,
    "date": datetime.date.today().isoformat(),
    "notes": {"ru": ru, "en": en},
    "packages": kinds("luci-app-limcore"),
    "i18n": {
        "ru": kinds("luci-i18n-limcore-ru"),
        "zh_cn": kinds("luci-i18n-limcore-zh-cn"),
        "fa": kinds("luci-i18n-limcore-fa"),
    },
}
open(os.path.join(repo, "update.json"), "w", encoding="utf-8", newline="\n").write(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
changelog = os.path.join(repo, "CHANGELOG.md")
old = open(changelog, encoding="utf-8").read().split("\n", 2)[2] if os.path.exists(changelog) else ""
entry = f"## {version} — {manifest['date']}\n\n{ru}\n\n"
open(changelog, "w", encoding="utf-8", newline="\n").write("# Изменения\n\n" + entry + old)
PY

git -C "$REPO" add -A
git -C "$REPO" commit -m "LimCore $VERSION"
git -C "$REPO" push origin HEAD:main
echo "Published $VERSION"
