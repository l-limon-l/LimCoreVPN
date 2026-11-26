#!/bin/sh
# The template and the translations follow the sources: tools/openwrt-i18n.py (run from the repository root).
cd "$(dirname "$0")/../.." && exec python3 tools/openwrt-i18n.py "$@"
