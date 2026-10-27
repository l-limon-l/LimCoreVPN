#!/bin/sh
# Regression: a checkout and signing shell created with umask 077 shipped JS as 0600.
set -eu
base=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT HUP INT TERM
umask 077
mkdir -p "$scratch/www/luci-static/resources/view/limcore" "$scratch/etc/init.d"     "$scratch/etc/config" "$scratch/etc/limcore/certs" "$scratch/usr/bin"     "$scratch/usr/share/limcore/scripts" "$scratch/usr/lib/lua/luci/i18n"
for file in www/luci-static/resources/limcore.js www/luci-static/resources/view/limcore/diagnostics.js etc/init.d/limcore     etc/config/limcore usr/bin/limcore-update usr/share/limcore/scripts/core_mgmt.uc     usr/lib/lua/luci/i18n/limcore.ru.lmo; do
    printf fixture > "$scratch/$file"
done
[ "$(stat -c %a "$scratch/www/luci-static/resources/view/limcore/diagnostics.js")" = 600 ]
sh "$base/build/normalize-package-modes.sh" "$scratch"
for file in www/luci-static/resources/limcore.js www/luci-static/resources/view/limcore/diagnostics.js usr/lib/lua/luci/i18n/limcore.ru.lmo; do
    [ "$(stat -c %a "$scratch/$file")" = 644 ]
done
for file in etc/init.d/limcore usr/bin/limcore-update usr/share/limcore/scripts/core_mgmt.uc; do
    [ "$(stat -c %a "$scratch/$file")" = 755 ]
done
[ "$(stat -c %a "$scratch/etc/config/limcore")" = 600 ]
[ "$(stat -c %a "$scratch/etc/limcore/certs")" = 700 ]
[ "$(stat -c %a "$scratch/www/luci-static/resources/view/limcore")" = 755 ]
# A second pass is safe, and does not turn the user config into a public file.
sh "$base/build/normalize-package-modes.sh" "$scratch"
[ "$(stat -c %a "$scratch/etc/config/limcore")" = 600 ]
# Exercise the real web-repair blocks from both installation paths, in the fixture.
for installer in "$base/install.sh" "$base/root/etc/uci-defaults/luci-app-limcore"; do
    chmod 0600 "$scratch/www/luci-static/resources/limcore.js" "$scratch/www/luci-static/resources/view/limcore/diagnostics.js"
    chmod 0700 "$scratch/www/luci-static/resources/view/limcore"
    { printf '%s\n' 'set -eu' 'die() { exit 1; }'
      awk '/^for asset in \/www\/luci-static\/resources\/limcore.js / { copying=1 } copying { print } copying && /^done$/ { exit }' "$installer" |
          sed "s|/www/luci-static/resources|$scratch/www/luci-static/resources|g"
    } > "$scratch/repair.sh"
    sh "$scratch/repair.sh"
    [ "$(stat -c %a "$scratch/www/luci-static/resources/limcore.js")" = 644 ]
    [ "$(stat -c %a "$scratch/www/luci-static/resources/view/limcore/diagnostics.js")" = 644 ]
    [ "$(stat -c %a "$scratch/www/luci-static/resources/view/limcore")" = 755 ]
    [ "$(stat -c %a "$scratch/etc/config/limcore")" = 600 ]
done
printf '%s\n' 'PASS: restrictive-umask package has readable web assets, executable scripts and private settings'
