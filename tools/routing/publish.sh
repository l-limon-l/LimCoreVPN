#!/usr/bin/env bash
# Builds the routing rule-sets and puts them on limcore.org/updates/routing/ (what the snapshot no
# longer has is removed). Needs LIMCORE_SITE_UPLOAD_KEY (see site/README.md). On Windows (Git Bash)
# the build runs in WSL ($LIMCORE_WSL, LimCoreUbuntu by default) and the upload here.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
[ -n "${LIMCORE_SITE_UPLOAD_KEY:-}" ] || { echo "LIMCORE_SITE_UPLOAD_KEY is not set" >&2; exit 1; }
if [ "$(uname -s)" = Linux ]; then
    bash "$HERE/build.sh"
else
    WIN="$(cygpath -m "$HERE")"   # E:/LimCoreVPN/tools/routing → /mnt/e/LimCoreVPN/tools/routing
    DRIVE="$(printf '%s' "${WIN%%:*}" | tr 'A-Z' 'a-z')"
    MSYS_NO_PATHCONV=1 wsl -d "${LIMCORE_WSL:-LimCoreUbuntu}" -- bash "/mnt/$DRIVE${WIN#*:}/build.sh"
fi
PY=python3
"$PY" -c "" 2>/dev/null || PY=python
cd "$HERE/dist"
mapfile -t FILES < <(find . -type f \( -name '*.srs' -o -name '*.txt' \) | sed 's#^\./##' | sort)
"$PY" "$HERE/../site-upload.py" sync "$(pwd)" routing "${FILES[@]}"
echo "Site: https://limcore.org/updates/routing/ updated"
