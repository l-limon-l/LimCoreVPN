#!/usr/bin/env bash
# Builds and uploads to limcore.cc/updates/routing/ (or routing-dev/ with "dev"). What the snapshot no
# longer has is removed. Needs LIMCORE_SITE_UPLOAD_KEY (see site/README.md). On Windows (Git Bash)
# the build runs in WSL ($LIMCORE_WSL, LimCoreUbuntu by default) and the upload here.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CHANNEL="${1:-release}"
case "$CHANNEL" in
    release) DIST=dist; FOLDER=routing ;;
    dev) DIST=dist-dev; FOLDER=routing-dev ;;
    *) echo "usage: $0 [dev|release]" >&2; exit 2 ;;
esac
[ -n "${LIMCORE_SITE_UPLOAD_KEY:-}" ] || { echo "LIMCORE_SITE_UPLOAD_KEY is not set" >&2; exit 1; }
if [ "$(uname -s)" = Linux ]; then
    bash "$HERE/build.sh" "$CHANNEL"
else
    WIN="$(cygpath -m "$HERE")"
    DRIVE="$(printf '%s' "${WIN%%:*}" | tr 'A-Z' 'a-z')"
    MSYS_NO_PATHCONV=1 wsl -d "${LIMCORE_WSL:-LimCoreUbuntu}" --exec bash "/mnt/$DRIVE${WIN#*:}/build.sh" "$CHANNEL"
fi
PY=python3
"$PY" -c "" 2>/dev/null || PY=python
cd "$HERE/$DIST"
mapfile -t FILES < <(find . -type f \( -name '*.srs' -o -name '*.txt' \) | sed 's#^\./##' | sort)
"$PY" "$HERE/../site-upload.py" sync "$(pwd)" "$FOLDER" "${FILES[@]}"
echo "Site: https://limcore.cc/updates/$FOLDER/ updated"
