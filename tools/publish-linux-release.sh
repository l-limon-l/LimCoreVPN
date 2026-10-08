#!/usr/bin/env bash
# Publishes the Linux AppImage to github.com/l-limon-l/LimCore-Linux, where the app's updater
# (windows/src/core/Updater, Linux part) looks for it. Bump the version in windows/CMakeLists.txt
# (project(LimCore VERSION ...)) and push the linux branch first: the AppImage is the one CI built
# (.github/workflows/linux.yml) for that commit, unless one is given.
#
#   tools/publish-linux-release.sh <notes-ru.md> <notes-en.md> [AppImage] [path to the LimCore-Linux clone]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NOTES_RU="$1"
NOTES_EN="$2"
IMAGE="${3:-}"
REPO="${4:-$ROOT/../LimCore-Linux}"
VERSION=$(grep -m1 -o 'project(LimCore VERSION [0-9.]*' "$ROOT/windows/CMakeLists.txt" | awk '{print $3}')

if [ -z "$IMAGE" ]; then
    # The artifact of the newest successful CI run of this commit.
    COMMIT=$(git -C "$ROOT" rev-parse HEAD)
    RUN=$(gh run list -R l-limon-l/LimCoreVPN -w Linux -b linux --status success --json databaseId,headSha \
        -q "map(select(.headSha == \"$COMMIT\")) | .[0].databaseId")
    [ -n "$RUN" ] || { echo "no successful Linux build of $COMMIT yet" >&2; exit 1; }
    DIR=$(mktemp -d)
    gh run download "$RUN" -R l-limon-l/LimCoreVPN -n LimCore-AppImage -D "$DIR"
    IMAGE="$DIR/LimCore-$VERSION-x86_64.AppImage"
fi
[ -f "$IMAGE" ] || { echo "no AppImage at $IMAGE" >&2; exit 1; }

[ -d "$REPO/.git" ] || git clone https://github.com/l-limon-l/LimCore-Linux "$REPO"
git -C "$REPO" pull --ff-only origin main 2>/dev/null || true

PYTHON=""
for candidate in python3 python py; do
    if command -v "$candidate" >/dev/null && "$candidate" -c "pass" 2>/dev/null; then PYTHON="$candidate"; break; fi
done
[ -n "$PYTHON" ] || { echo "Python 3 not found" >&2; exit 1; }

# One AppImage under a fixed name: update.json points at it, older ones stay in git history.
mkdir -p "$REPO/appimage"
cp "$IMAGE" "$REPO/appimage/LimCore-x86_64.AppImage"

"$PYTHON" - "$REPO" "$VERSION" "$NOTES_RU" "$NOTES_EN" <<'PY'
import datetime, hashlib, json, os, sys
repo, version, notes_ru, notes_en = sys.argv[1:]
path = "appimage/LimCore-x86_64.AppImage"
data = open(os.path.join(repo, path), "rb").read()
ru, en = open(notes_ru, encoding="utf-8").read().strip(), open(notes_en, encoding="utf-8").read().strip()
manifest = {
    "version": version,
    "date": datetime.date.today().isoformat(),
    "notes": {"ru": ru, "en": en},
    "file": path,
    "size": len(data),
    "sha256": hashlib.sha256(data).hexdigest(),
}
open(os.path.join(repo, "update.json"), "w", encoding="utf-8").write(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
changelog = os.path.join(repo, "CHANGELOG.md")
old = open(changelog, encoding="utf-8").read().split("\n", 2)[2] if os.path.exists(changelog) else ""
entry = f"## {version} — {manifest['date']}\n\n{ru}\n\n"
open(changelog, "w", encoding="utf-8").write("# Изменения\n\n" + entry + old)
readme = os.path.join(repo, "README.md")
if not os.path.exists(readme):
    open(readme, "w", encoding="utf-8").write(
        "# LimCore для Linux\n\n"
        "Скачайте [appimage/LimCore-x86_64.AppImage](appimage/LimCore-x86_64.AppImage), сделайте его исполняемым "
        "и запустите: откроется установщик. Работает на Steam Deck (SteamOS), Arch, Fedora, Ubuntu 22.04 и новее.\n\n"
        "Приложение само проверяет обновления по `update.json`.\n\n"
        "Список изменений — в [CHANGELOG.md](CHANGELOG.md).\n")
PY

# AppImages are executable; Git keeps the bit.
git -C "$REPO" add -A
git -C "$REPO" update-index --chmod=+x appimage/LimCore-x86_64.AppImage
git -C "$REPO" commit -m "LimCore $VERSION"
git -C "$REPO" push origin HEAD:main
# The download page (github.com/l-limon-l/LimCore) shows the versions: refresh its README now.
gh workflow run update-readme.yml -R l-limon-l/LimCore >/dev/null 2>&1 || echo "l-limon-l/LimCore README not refreshed (run its workflow by hand)" >&2
echo "Published $VERSION"
