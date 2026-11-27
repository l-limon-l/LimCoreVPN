#!/bin/bash
# Runs the real openwrt/install.sh on a PC (Linux / WSL) to see its dialog: the questions,
# steps, spinners and the final screen, exactly as on a router, while nothing is installed.
# Every absolute path of the script is moved into a temporary folder and the router's own
# commands (uci, apk/opkg, ucode, jsonfilter, the init scripts) are stand-ins that answer like
# a router. update.json and the app package do come from limcore.org (the real download and
# size/SHA-256 check), so the version shown is the current one.
#
#   bash tools/installer-preview.sh [install.sh arguments, e.g. --channel=dev --core=lite]
#   PREVIEW_PM=opkg PREVIEW_VER=23.05.5 PREVIEW_FREE_MB=20 PREVIEW_CORE=1 bash tools/installer-preview.sh
#
# PREVIEW_PM       apk (default) or opkg
# PREVIEW_VER      OpenWrt version (24.10.4; 23.05.x shows the legacy path)
# PREVIEW_FREE_MB  free flash in MB (80; under ~50 the full core "does not fit", lite is advised)
# PREVIEW_CORE     1 = a core is already installed (the "update" look: "Не трогать ядро")
# PREVIEW_THEME    1 = the LimCore theme is already installed (no theme question)
# PREVIEW_RAM_MB   RAM in MB (256)
# PREVIEW_MODEL    router model line
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SB=$(mktemp -d "$HOME/.limcore-preview.XXXXXX")
trap 'rm -rf "$SB"' EXIT
PM=${PREVIEW_PM:-apk}
VER=${PREVIEW_VER:-24.10.4}
FREE_KB=$(( ${PREVIEW_FREE_MB:-80} * 1024 ))
mkdir -p "$SB/bin" "$SB/etc/init.d" "$SB/etc/apk" "$SB/tmp/sysinfo" "$SB/usr/bin" \
	"$SB/usr/share/limcore/scripts" "$SB/www/luci-static/resources"
: > "$SB/etc/apk/world"
: > "$SB/usr/share/limcore/scripts/core_mgmt.uc"
printf '%s\n' "${PREVIEW_MODEL:-Xiaomi AX3000T (демо)}" > "$SB/tmp/sysinfo/model"
cat > "$SB/etc/openwrt_release" <<EOF
DISTRIB_ID='OpenWrt'
DISTRIB_RELEASE='$VER'
DISTRIB_ARCH='aarch64_cortex-a53'
EOF

# The installer with its paths moved into the sandbox.
sed -e "s#/etc/openwrt_release#$SB/etc/openwrt_release#g" \
    -e "s#/tmp/#$SB/tmp/#g" \
    -e "s#/usr/bin/sing-box#$SB/usr/bin/sing-box#g" \
    -e "s#/usr/bin/limcore-update#$SB/usr/bin/limcore-update#g" \
    -e "s#/etc/init.d/#$SB/etc/init.d/#g" \
    -e "s#/usr/share/limcore/#$SB/usr/share/limcore/#g" \
    -e "s#/www/#$SB/www/#g" \
    -e "s#/etc/apk/world#$SB/etc/apk/world#g" \
    -e "s#/proc/meminfo#$SB/meminfo#g" \
    "$ROOT/openwrt/install.sh" > "$SB/install.sh"

stub() { printf '#!/bin/bash\n%s\n' "$2" > "$SB/bin/$1"; chmod +x "$SB/bin/$1"; }
printf 'MemTotal:       %s kB\n' $(( ${PREVIEW_RAM_MB:-256} * 1024 )) > "$SB/meminfo"
stub df "echo 'Filesystem 1K-blocks Used Available Use% Mounted on'; echo 'overlayfs:/overlay 92160 1000 $FREE_KB 1% /overlay'"
stub id 'if [ "$1" = -u ]; then echo 0; else /usr/bin/id "$@"; fi'
stub uci 'for a; do case "$a" in -q) ;; get) g=1 ;; add) echo cfg0a1b2c; exit 0 ;; network.lan.ipaddr) [ -n "$g" ] && echo 192.168.1.1 ;; esac; done; exit 0'
stub jsonfilter 'f=""; e=""; while [ $# -gt 0 ]; do case "$1" in -i) f=$2; shift ;; -e) e=$2; shift ;; esac; shift; done
python3 - "$f" "$e" <<"PY"
import json, sys
v = json.load(open(sys.argv[1]))
for k in sys.argv[2].lstrip("@").strip(".").split("."):
    v = v.get(k) if isinstance(v, dict) else None
    if v is None: sys.exit(1)
print(v if not isinstance(v, bool) else str(v).lower())
PY'
THEME_RC=1; [ "${PREVIEW_THEME:-0}" = 1 ] && THEME_RC=0
if [ "$PM" = apk ]; then
	stub apk "case \"\$1\" in
	info) case \"\$*\" in *luci-theme-limcore*) exit $THEME_RC ;; esac; exit 1 ;;
	list) printf 'luci-app-firewall-26.1\nluci-app-package-manager-26.1\nluci-app-attendedsysupgrade-26.1\n' ;;
	add) sleep 2 ;;
esac; exit 0"
else
	stub opkg "case \"\$1\" in
	status) case \"\$*\" in *luci-theme-limcore*) [ $THEME_RC = 0 ] && echo 'Status: install ok installed' ;; esac ;;
	list-installed) printf 'luci-app-firewall - 26.1\nluci-app-opkg - 26.1\n' ;;
	update) sleep 3 ;;
	install) sleep 2 ;;
esac; exit 0"
fi
# core_mgmt.uc through ucode: the figures the router would report, with the pauses of a download.
stub ucode "cmd=\$2; sb='$SB'
case \"\$cmd\" in
	info) echo '{\"lite_arch\":\"arm64\",\"overlay_free_kb\":$FREE_KB,\"core_kb\":0,\"full_need_kb\":51200,\"lite_need_kb\":24576}' ;;
	prepare_install) sleep 2; echo \"\$3\" > \"\$sb/tmp/choice\"
		if [ \"\$3\" = lite ]; then echo '{\"dl_url\":\"https://limcore.org/updates/core/x\",\"tmp_path\":\"/tmp/c\",\"pkg_manager\":\"$PM\",\"dl_size\":13107200,\"version\":\"1.14.3-extended-2.7.3-lite\",\"sha256\":\"0\"}'
		else echo '{\"dl_url\":\"https://github.com/x\",\"tmp_path\":\"/tmp/c\",\"pkg_manager\":\"$PM\",\"dl_size\":27262976,\"version\":\"1.14.3-extended-2.7.3\",\"sha256\":\"0\"}'; fi ;;
	download_pkg) sleep 4; echo '{\"result\":true}' ;;
	install_pkg) sleep 2; v=1.14.3-extended-2.7.3; [ \"\$(cat \"\$sb/tmp/choice\")\" = lite ] && v=\$v-lite
		printf '#!/bin/sh\necho \"sing-box version %s\"\n' \"\$v\" > \"\$sb/usr/bin/sing-box\"; chmod +x \"\$sb/usr/bin/sing-box\"
		echo '{\"result\":true}' ;;
	install_kmods) sleep 2; echo '{\"result\":true}' ;;
esac"
for s in rpcd limcore; do printf '#!/bin/sh\n[ "$1" = running ] && exit 1\nexit 0\n' > "$SB/etc/init.d/$s"; chmod +x "$SB/etc/init.d/$s"; done
if [ "${PREVIEW_CORE:-0}" = 1 ]; then
	printf '#!/bin/sh\necho "sing-box version 1.14.3-extended-2.7.2"\n' > "$SB/usr/bin/sing-box"; chmod +x "$SB/usr/bin/sing-box"
fi
[ "$PM" = apk ] || rm -f "$SB/bin/apk"
command -v apk >/dev/null 2>&1 && [ "$PM" = opkg ] && echo "(apk is installed on this PC; the preview may take the apk path)" >&2

printf '\033[2m(предпросмотр установщика: ничего не ставится, команды роутера — заглушки)\033[0m\n'
PATH="$SB/bin:$PATH" sh "$SB/install.sh" "$@"
