#!/usr/bin/env bash
# Publishes the Windows installer to github.com/l-limon-l/LimCore-Desktop, where the app's
# updater (desktop core/Updater.kt) looks for it. Bump appVersion in desktop/build.gradle.kts
# first. Needs what `./gradlew :desktop:packageInstaller` needs (JDK 17+, Go, Wintun, Inno Setup; see CLAUDE.md).
#
#   tools/publish-desktop-release.sh <notes-ru.md> <notes-en.md> [path to the LimCore-Desktop clone]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NOTES_RU="$1"
NOTES_EN="$2"
REPO="${3:-$ROOT/../LimCore-Desktop}"

[ -d "$REPO/.git" ] || git clone https://github.com/l-limon-l/LimCore-Desktop "$REPO"
# A brand-new repository has no main branch yet.
git -C "$REPO" pull --ff-only origin main 2>/dev/null || true

# On Windows "python3" may be the Microsoft Store stub; take the first one that runs.
PYTHON=""
for candidate in python3 python py; do
    if command -v "$candidate" >/dev/null && "$candidate" -c "pass" 2>/dev/null; then PYTHON="$candidate"; break; fi
done
[ -n "$PYTHON" ] || { echo "Python 3 not found" >&2; exit 1; }

VERSION=$(grep -m1 '^val appVersion = ' "$ROOT/desktop/build.gradle.kts" | grep -o '"[^"]*"' | tr -d '"')
(cd "$ROOT" && ./gradlew -q :desktop:packageInstaller)
EXE="$ROOT/desktop/build/installer/LimCore-Setup-$VERSION.exe"
[ -f "$EXE" ] || { echo "no installer at $EXE" >&2; exit 1; }

# One installer under a fixed name: update.json points at it, older ones stay in git history.
mkdir -p "$REPO/installer"
cp "$EXE" "$REPO/installer/LimCore-Setup.exe"

"$PYTHON" - "$REPO" "$VERSION" "$NOTES_RU" "$NOTES_EN" <<'PY'
import datetime, hashlib, json, os, sys
repo, version, notes_ru, notes_en = sys.argv[1:]
path = "installer/LimCore-Setup.exe"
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
# Newest release first in the changelog.
changelog = os.path.join(repo, "CHANGELOG.md")
old = open(changelog, encoding="utf-8").read().split("\n", 2)[2] if os.path.exists(changelog) else ""
entry = f"## {version} — {manifest['date']}\n\n{ru}\n\n"
open(changelog, "w", encoding="utf-8").write("# Изменения\n\n" + entry + old)
readme = os.path.join(repo, "README.md")
if not os.path.exists(readme):
    open(readme, "w", encoding="utf-8").write(
        "# LimCore для Windows\n\n"
        "Установщик: [installer/LimCore-Setup.exe](installer/LimCore-Setup.exe). "
        "Приложение само проверяет обновления по `update.json`.\n\n"
        "Список изменений — в [CHANGELOG.md](CHANGELOG.md).\n")
PY

git -C "$REPO" add -A
git -C "$REPO" commit -m "LimCore $VERSION"
git -C "$REPO" push origin HEAD:main
echo "Published $VERSION"
