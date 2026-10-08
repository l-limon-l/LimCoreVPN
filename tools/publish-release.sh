#!/usr/bin/env bash
# Publishes the release APKs to github.com/l-limon-l/LimCore-Android, where the in-app
# updater looks for them. Bump versionCode/versionName in app/build.gradle.kts first.
#
#   tools/publish-release.sh <notes-ru.md> <notes-en.md> [path to the LimCore-Android clone]
#
# APK_DIR=<dir> takes already built release APKs (app-<abi>-release.apk) from there.
set -euo pipefail
# Windows Python reads files in the ANSI code page otherwise; the notes are UTF-8.
export PYTHONUTF8=1

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NOTES_RU="$1"
NOTES_EN="$2"
REPO="${3:-$ROOT/../LimCore-Android}"

[ -d "$REPO/.git" ] || git clone https://github.com/l-limon-l/LimCore-Android "$REPO"
git -C "$REPO" pull --ff-only

if [ -n "${APK_DIR:-}" ]; then
    OUT="$APK_DIR"
else
    (cd "$ROOT" && ./gradlew -q assembleRelease)
    OUT="$ROOT/app/build/outputs/apk/release"
fi
VERSION_CODE=$(grep -m1 'versionCode = ' "$ROOT/app/build.gradle.kts" | grep -o '[0-9]\+')
VERSION_NAME=$(grep -m1 'versionName = ' "$ROOT/app/build.gradle.kts" | grep -o '"[^"]*"' | tr -d '"')

mkdir -p "$REPO/apk"
for abi in arm64-v8a armeabi-v7a x86_64 universal; do
    cp "$OUT/app-$abi-release.apk" "$REPO/apk/LimCore-$abi.apk"
done

"$(command -v python3 >/dev/null && python3 -c "" 2>/dev/null && echo python3 || echo python)" - "$REPO" "$VERSION_CODE" "$VERSION_NAME" "$NOTES_RU" "$NOTES_EN" <<'PY'
import datetime, hashlib, json, os, sys
repo, code, name, notes_ru, notes_en = sys.argv[1:]
apks = {}
for abi in ["arm64-v8a", "armeabi-v7a", "x86_64", "universal"]:
    path = f"apk/LimCore-{abi}.apk"
    data = open(os.path.join(repo, path), "rb").read()
    apks[abi] = {"file": path, "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
ru, en = open(notes_ru).read().strip(), open(notes_en).read().strip()
manifest = {
    "versionCode": int(code), "versionName": name,
    "date": datetime.date.today().isoformat(),
    "notes": {"ru": ru, "en": en},
    "apks": apks,
}
open(os.path.join(repo, "update.json"), "w").write(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
# Newest release first in the changelog.
changelog = os.path.join(repo, "CHANGELOG.md")
old = open(changelog).read().split("\n", 2)[2] if os.path.exists(changelog) else ""
entry = f"## {name} — {manifest['date']}\n\n{ru}\n\n"
open(changelog, "w").write("# Изменения\n\n" + entry + old)
PY

git -C "$REPO" add -A
# Commits in the public repo are the owner's, not the assistant's; no releases/tags, files live in apk/.
git -C "$REPO" commit -m "LimCore $VERSION_NAME"
git -C "$REPO" push origin HEAD:main
# The download page (github.com/l-limon-l/LimCore) shows the versions: refresh its README now
# instead of waiting for its schedule.
gh workflow run update-readme.yml -R l-limon-l/LimCore >/dev/null 2>&1 || echo "l-limon-l/LimCore README not refreshed (run its workflow by hand)" >&2
echo "Published $VERSION_NAME ($VERSION_CODE)"
