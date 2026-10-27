#!/bin/sh
# Test the production auto-update branch without packages, network or real services.
set -eu
base=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT HUP INT TERM
awk '/^if \[ "\$APP_UPGRADE_ONLY" = 1 \]; then/ { copying=1 } copying { print } copying && /^fi$/ { exit }' "$base/install.sh" |
    sed -e 's|/etc/init.d/limcore|limcore_service|g' -e 's|/etc/init.d/rpcd|rpcd_service|g' > "$scratch/branch.sh"
for running in 0 1; do
    cat > "$scratch/run.sh" <<'SH'
set -eu
ok() { :; }
die() { exit 1; }
limcore_service() { printf '%s\n' "$1" >> "$TRACE"; return 0; }
rpcd_service() { printf '%s\n' rpcd >> "$TRACE"; return 0; }
APP_UPGRADE_ONLY=1
. "$BRANCH"
exit 42
SH
    TRACE="$scratch/trace-$running" BRANCH="$scratch/branch.sh" APP_WAS_RUNNING="$running" sh "$scratch/run.sh"
    if [ "$running" = 1 ]; then
        [ "$(cat "$scratch/trace-$running")" = "$(printf 'rpcd\nreload\nrunning')" ]
    else
        [ "$(cat "$scratch/trace-$running")" = rpcd ]
    fi
done
printf '%s\n' 'PASS: automatic app update preserves stopped state and only reloads an already running VPN'
