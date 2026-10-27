#!/bin/sh
# Package metadata must not inherit a source checkout's restrictive umask.
set -eu
root=${1:?package staging directory required}
[ -d "$root" ] || exit 1
find "$root" -type d -exec chmod 0755 {} +
find "$root" -type f -exec chmod 0644 {} +
for dir in etc/init.d etc/uci-defaults etc/limcore/scripts usr/bin usr/share/limcore/scripts usr/share/rpcd/ucode; do
    [ ! -d "$root/$dir" ] || find "$root/$dir" -type f -exec chmod 0755 {} +
done
# Installed settings can hold subscription URLs and credentials.
[ ! -f "$root/etc/config/limcore" ] || chmod 0600 "$root/etc/config/limcore"
[ ! -d "$root/etc/limcore/certs" ] || chmod 0700 "$root/etc/limcore/certs"
