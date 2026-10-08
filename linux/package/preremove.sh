#!/bin/sh
# Before the package goes away (not on an update): the service, its copy of the core and its
# data (/var/lib/limcore) go too. dpkg says "remove"/"purge", rpm says 0.
case "$1" in
    remove | purge | 0)
        /usr/lib/limcore/share/limcore/limcore-core -uninstall >/dev/null 2>&1 || true
        ;;
esac
exit 0
