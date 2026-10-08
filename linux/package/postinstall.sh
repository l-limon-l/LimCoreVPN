#!/bin/sh
# After the .deb or .rpm is installed or updated: sets up (or updates) the LimCore service, so
# TUN mode needs no password later. The users allowed to use it are the one who installed the
# package (sudo, pkexec — the app's own updater) or, from a software centre, every person's
# account. Without systemd it's left to the app, which offers to install it.
core=/usr/lib/limcore/share/limcore/limcore-core
uid="${PKEXEC_UID:-${SUDO_UID:-}}"
if [ -z "$uid" ]; then
    uid=$(awk -F: '$3 >= 1000 && $3 < 60000 { printf "%s%s", sep, $3; sep = "," }' /etc/passwd)
fi
if [ -n "$uid" ] && [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1; then
    "$core" -install /usr/lib/limcore/share/limcore "$uid" \
        || echo "LimCore: the service wasn't set up, the app will offer it" >&2
fi
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database -q /usr/share/applications || true
command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q -t /usr/share/icons/hicolor || true
exit 0
