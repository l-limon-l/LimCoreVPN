#!/usr/bin/env bash
# Publishes the Windows installer to github.com/l-limon-l/LimCore-Desktop, where the app's
# updaters (the Qt app's and the older Compose app's) look for it. Bump the version in
# windows/CMakeLists.txt (project(LimCore VERSION ...)) first. Needs what windows\package.ps1
# needs (MSVC, Qt 6.8, Go; see CLAUDE.md). Run from Git Bash.
#
#   tools/publish-desktop-release.sh <notes-ru.md> <notes-en.md> [path to the LimCore-Desktop clone] [installer]
#
# With [installer] (e.g. the one CI built for this commit: gh release download test-build) nothing is
# built here, so no MSVC/Qt/Go is needed.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NOTES_RU="$1"
NOTES_EN="$2"
REPO="${3:-$ROOT/../LimCore-Desktop}"
PREBUILT="${4:-}"

[ -d "$REPO/.git" ] || git clone https://github.com/l-limon-l/LimCore-Desktop "$REPO"
# A brand-new repository has no main branch yet.
git -C "$REPO" pull --ff-only origin main 2>/dev/null || true

# On Windows "python3" may be the Microsoft Store stub; take the first one that runs.
PYTHON=""
for candidate in python3 python py; do
    if command -v "$candidate" >/dev/null && "$candidate" -c "pass" 2>/dev/null; then PYTHON="$candidate"; break; fi
done
[ -n "$PYTHON" ] || { echo "Python 3 not found" >&2; exit 1; }

VERSION=$(grep -m1 -o 'project(LimCore VERSION [0-9.]*' "$ROOT/windows/CMakeLists.txt" | awk '{print $3}')
if [ -n "$PREBUILT" ]; then
    EXE="$PREBUILT"
else
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$(cygpath -w "$ROOT/windows/package.ps1")"
    EXE="$ROOT/windows/build/installer/LimCore-Setup-$VERSION.exe"
fi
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
# The download page (github.com/l-limon-l/LimCore) shows the versions: refresh its README now
# instead of waiting for its schedule.
gh workflow run update-readme.yml -R l-limon-l/LimCore >/dev/null 2>&1 || echo "l-limon-l/LimCore README not refreshed (run its workflow by hand)" >&2
echo "Published $VERSION"
