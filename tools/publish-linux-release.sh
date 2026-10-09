#!/usr/bin/env bash
# Publishes the Linux AppImage, .deb, .rpm and the Decky plugin to github.com/l-limon-l/LimCore-Linux, where the
# app's updater (windows/src/core/Updater, Linux part) looks for them. Bump the version in
# windows/CMakeLists.txt (project(LimCore VERSION ...)) and push the linux branch first: the files
# are the ones CI built (.github/workflows/linux.yml) for that commit, unless an AppImage is given
# (the .deb, .rpm and LimCore-decky.zip are then taken from its folder).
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
    gh run download "$RUN" -R l-limon-l/LimCoreVPN -n LimCore-packages -D "$DIR"
    gh run download "$RUN" -R l-limon-l/LimCoreVPN -n LimCore-decky -D "$DIR"
    IMAGE="$DIR/LimCore-$VERSION-x86_64.AppImage"
fi
[ -f "$IMAGE" ] || { echo "no AppImage at $IMAGE" >&2; exit 1; }
FILES="$(dirname "$IMAGE")"
for kind in deb rpm; do
    [ -f "$FILES/LimCore-$VERSION-x86_64.$kind" ] || { echo "no .$kind at $FILES/LimCore-$VERSION-x86_64.$kind" >&2; exit 1; }
done
[ -f "$FILES/LimCore-decky.zip" ] || { echo "no LimCore-decky.zip in $FILES (decky/build.sh)" >&2; exit 1; }

[ -d "$REPO/.git" ] || git clone https://github.com/l-limon-l/LimCore-Linux "$REPO"
git -C "$REPO" pull --ff-only origin main 2>/dev/null || true

PYTHON=""
for candidate in python3 python py; do
    if command -v "$candidate" >/dev/null && "$candidate" -c "pass" 2>/dev/null; then PYTHON="$candidate"; break; fi
done
[ -n "$PYTHON" ] || { echo "Python 3 not found" >&2; exit 1; }

# One AppImage under a fixed name: update.json points at it, older ones stay in git history.
mkdir -p "$REPO/appimage" "$REPO/deb" "$REPO/rpm" "$REPO/decky"
cp "$IMAGE" "$REPO/appimage/LimCore-x86_64.AppImage"
cp "$FILES/LimCore-$VERSION-x86_64.deb" "$REPO/deb/LimCore-x86_64.deb"
cp "$FILES/LimCore-$VERSION-x86_64.rpm" "$REPO/rpm/LimCore-x86_64.rpm"
cp "$FILES/LimCore-decky.zip" "$REPO/decky/LimCore-decky.zip"

"$PYTHON" - "$REPO" "$VERSION" "$NOTES_RU" "$NOTES_EN" <<'PY'
import datetime, hashlib, json, os, sys
repo, version, notes_ru, notes_en = sys.argv[1:]
def asset(path):
    data = open(os.path.join(repo, path), "rb").read()
    return {"file": path, "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
ru, en = open(notes_ru, encoding="utf-8").read().strip(), open(notes_en, encoding="utf-8").read().strip()
manifest = {
    "version": version,
    "date": datetime.date.today().isoformat(),
    "notes": {"ru": ru, "en": en},
    **asset("appimage/LimCore-x86_64.AppImage"),
    # LimCore installed as a .deb or .rpm updates with its own kind of package.
    "packages": {"deb": asset("deb/LimCore-x86_64.deb"), "rpm": asset("rpm/LimCore-x86_64.rpm")},
}
open(os.path.join(repo, "update.json"), "w", encoding="utf-8").write(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
changelog = os.path.join(repo, "CHANGELOG.md")
old = open(changelog, encoding="utf-8").read().split("\n", 2)[2] if os.path.exists(changelog) else ""
entry = f"## {version} — {manifest['date']}\n\n{ru}\n\n"
open(changelog, "w", encoding="utf-8").write("# Изменения\n\n" + entry + old)
open(os.path.join(repo, "README.md"), "w", encoding="utf-8").write(
    "# LimCore для Linux\n\n"
    "- [appimage/LimCore-x86_64.AppImage](appimage/LimCore-x86_64.AppImage): любой дистрибутив и Steam Deck (SteamOS). "
    "Сделайте файл исполняемым и запустите: откроется установщик.\n"
    "- [deb/LimCore-x86_64.deb](deb/LimCore-x86_64.deb): Debian, Ubuntu, Linux Mint. `sudo apt install ./LimCore-x86_64.deb`\n"
    "- [rpm/LimCore-x86_64.rpm](rpm/LimCore-x86_64.rpm): Fedora, openSUSE. `sudo dnf install ./LimCore-x86_64.rpm`\n"
    "- [decky/LimCore-decky.zip](decky/LimCore-decky.zip): плагин Decky Loader для игрового режима Steam Deck "
    "(VPN из меню быстрого доступа). Сначала установите AppImage в режиме рабочего стола, затем в Decky: "
    "Настройки → Режим разработчика → Install Plugin from URL: "
    "`https://github.com/l-limon-l/LimCore-Linux/raw/main/decky/LimCore-decky.zip`\n\n"
    "Нужен glibc 2.35 или новее (Ubuntu 22.04, Debian 12, Fedora 36 и новее). "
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
