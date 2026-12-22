#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# The default configuration, the menu, the ACL and uci-defaults (over a stand-in for uci).
set -u
base=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
root=$base/root
scratch=$(mktemp -d /tmp/limcore-defaults.XXXXXX)
trap 'rm -rf "$scratch"' EXIT
trap 'exit 1' HUP INT TERM
export LC_ALL=C
passed=0 failed=0

check() { # <name> <got> <want>
	if [ "$2" = "$3" ]; then
		passed=$((passed + 1))
	else
		failed=$((failed + 1))
		printf 'FAIL %s\n' "$1"
		printf '%s\n' "$3" > "$scratch/want"
		printf '%s\n' "$2" | diff -u "$scratch/want" - | sed 1,2d
	fi
}

# --- Default configuration

config=$root/etc/config/limcore
check 'limcore.default is the same' "$(cmp "$config" "$root/usr/share/limcore/limcore.default" 2>&1)" ''
check 'one comment' "$(grep -c '#' "$config")" 1
check 'nothing but sections and options' "$(grep -vE "^$|^#|^config limcore '[a-z]+'\$|^	option [a-z0-9_]+ '[^']*'\$" "$config")" ''
check 'contents' "$(awk -v q="'" '
	{ gsub(q, "") }
	$1 == "config" { section = $3; print section }
	$1 == "option" { print section "." $2 "=" $3 }
' "$config" | sort)" "$(sort <<'EOF'
config
config.main_node=nil
config.main_udp_node=same
config.routing_mode=proxy_banned_ru
config.proxy_mode=redirect_tproxy
config.ipv6_support=0
config.no_proxy_torrents=1
config.dns_through_vpn=0
config.log_level=debug
infra
infra.common_port=22,53,80,143,443,465,587,853,873,993,995,5222,8080,8443,9418
infra.mixed_port=5330
infra.redirect_port=5331
infra.tproxy_port=5332
infra.dns_port=5333
infra.dns_redirect=1
infra.tun_name=singtun0
infra.tun_addr4=172.19.0.1/30
infra.tun_addr6=fdfe:dcba:9876::1/126
infra.tun_mtu=9000
infra.table_mark=100
infra.self_mark=100
infra.tproxy_mark=101
infra.tun_mark=102
control
control.lan_proxy_mode=disabled
routing
routing.default_outbound=direct-out
routing.default_outbound_dns=default-dns
dns
dns.dns_strategy=prefer_ipv4
dns.default_server=local-dns
subscription
subscription.auto_update=0
subscription.allow_insecure=0
subscription.packet_encoding=xudp
subscription.update_via_proxy=0
server
server.enabled=0
server.log_level=warn
netpause
netpause.enabled=1
migration
EOF
)"

# --- Menu and ACL

query() { # <file> <ucode expression over j>
	ucode -e "let j = json(require('fs').readfile('$1')); $2"
}

menu=$root/usr/share/luci/menu.d/luci-app-limcore.json
check 'menu' "$(query "$menu" 'for (let k, v in j) if (v.action.type != "alias") print(join(" | ", [ replace(k, "admin/vpn/limcore", "…"), v.title, k == "admin/vpn/limcore" ? "" : v.order, v.action.path ?? v.action.type ]), "\n");')" '… | LimCore |  | firstchild
…/overview | Overview | 10 | limcore/overview
…/node | Nodes | 20 | limcore/node
…/routing | Routing | 30 | limcore/routing
…/dns | DNS | 40 | limcore/dns
…/devices | Devices | 60 | firstchild
…/devices/control | Device Control | 10 | limcore/devices
…/devices/access | Access policies | 20 | limcore/access
…/system | System tools | 70 | firstchild
…/system/core | Core and updates | 10 | limcore/status
…/system/server | Server Settings | 20 | limcore/server
…/system/diagnostics | Diagnostics | 30 | limcore/diagnostics
…/system/support | Support | 40 | limcore/support'
check 'menu: depends' "$(query "$menu" 'printf("%J", j["admin/vpn/limcore"].depends);')" '{ "acl": [ "luci-app-limcore" ], "uci": { "limcore": true } }'
# LimCore lived under Services until 2.5.2: old links and bookmarks land on the VPN pages
check 'menu: old path' "$(query "$menu" 'let o = j["admin/services/limcore"]; printf("%s %s %s", o.title ?? "-", o.action.type, o.action.path);')" '- alias admin/vpn/limcore'

# In the whole tree every view of the menu exists; here there may be no views at all
views=$base/htdocs/luci-static/resources/view
if [ -d "$views" ]; then
	for view in $(query "$menu" 'for (let k, v in j) if (v.action.type == "view" && v.action.path) print(v.action.path, "\n");'); do
		check "view $view" "$(ls "$views/$view.js" 2>&1)" "$views/$view.js"
	done
fi

acl=$root/usr/share/rpcd/acl.d/luci-app-limcore.json
check 'ACL' "$(query "$acl" 'let a = j["luci-app-limcore"];
	for (let mode in [ "read", "write" ])
		for (let scope, what in a[mode])
			for (let k, v in what)
				print(mode, " ", scope, " ", type(what) == "array" ? v ?? k : `${k} ${join(",", v)}`, "\n");' | sort)" 'read file /etc/limcore/scripts/update_subscriptions.uc exec
read file /usr/share/limcore/scripts/core_mgmt.uc exec
read file /var/run/limcore/core.log read
read file /var/run/limcore/daemon.log read
read ubus luci.limcore *
read ubus rc list
read ubus service list
read uci limcore
write file /tmp/limcore_certificate.tmp write
write ubus rc init
write uci limcore'
check 'no interpreter in the ACL' "$(grep -c /usr/bin/ucode "$acl")" 0
check 'no capabilities' "$(ls "$root/etc/capabilities" 2> /dev/null)" ''

# --- uci-defaults

for file in "$root"/etc/uci-defaults/*; do
	check "syntax of ${file##*/}" "$(sh -n "$file" 2>&1)" ''
	check "last line of ${file##*/}" "$(tail -n 1 "$file")" 'exit 0'
done

# uci over a file of "key=value" lines; a section is a line "section=type"
mkdir "$scratch/bin"
cat > "$scratch/bin/uci" <<'EOF'
#!/bin/sh
store=$SCRATCH/uci
[ "$1" != -q ] || shift
case "$1" in
get)
	key=$(printf '%s' "$2" | sed 's/@device\[\([0-9]*\)\]/device\1/')
	grep "^$key=" "$store" | cut -d = -f 2- | grep .
	;;
show) grep "^$2\." "$store" ;;
set)
	grep -v "^${2%%=*}=" "$store" > "$store.new"
	mv "$store.new" "$store"
	echo "$2" >> "$store"
	;;
add)
	id=new$(grep -c '=device$' "$store")
	echo "$2.$id=$3" >> "$store"
	echo "$id"
	;;
commit) echo "commit $2" >> "$SCRATCH/trace" ;;
*) echo "uci $*" >> "$SCRATCH/trace" ;;
esac
EOF
cat > "$scratch/bin/ucode" <<'EOF'
#!/bin/sh
echo "ucode $*" >> "$SCRATCH/trace"
exit 1
EOF
chmod 755 "$scratch/bin/uci" "$scratch/bin/ucode"

# The real scripts with their absolute paths inside the scratch folder
for script in luci-app-limcore luci-app-limcore-migration; do
	sed -E "s#(^|[ '(])/(etc|tmp|www|usr|sys)/#\\1$scratch/\\2/#g" "$root/etc/uci-defaults/$script" > "$scratch/$script"
done

defaults() { # runs uci-defaults as the package does
	mkdir -p "$scratch/etc/init.d" "$scratch/etc/limcore/scripts" "$scratch/tmp" "$scratch/sys/class/net/br-lan" "$scratch/usr/share/limcore/scripts" "$scratch/www/luci-static/resources/view/limcore"
	echo 02:00:00:00:00:01 > "$scratch/sys/class/net/br-lan/address"
	echo "echo includes >> $scratch/trace" > "$scratch/etc/limcore/scripts/firewall_includes.sh"
	printf '#!/bin/sh\necho "netpause $1" >> %s\n' "$scratch/trace" > "$scratch/etc/init.d/limcore-netpause"
	: > "$scratch/usr/share/limcore/scripts/netpause_apply.uc"
	: > "$scratch/tmp/limcore-update-check.json"
	: > "$scratch/www/luci-static/resources/limcore.js"
	chmod 600 "$scratch/etc/init.d/limcore-netpause" "$scratch/usr/share/limcore/scripts/netpause_apply.uc" "$scratch/www/luci-static/resources/limcore.js"
	: > "$scratch/trace"
	( export PATH="$scratch/bin:$PATH" SCRATCH="$scratch"; cd "$scratch/etc" && . "$scratch/luci-app-limcore" ) > "$scratch/out" 2>&1
	echo "exit $?"
	cat "$scratch/trace" "$scratch/out"
}

: > "$scratch/uci"
check 'first run' "$(defaults)" 'exit 0
commit limcore
includes
netpause enable
netpause start'
hash=$(printf '02:00:00:00:00:01' | md5sum)
check 'hwid' "$(cat "$scratch/uci")" "limcore.config.hwid=$(echo "$hash" | sed -E 's/^(.{8})(.{4}).(.{3}).(.{3})(.{12}).*/\1-\2-4\3-a\4-\5/')"
check 'modes' "$(stat -c %a "$scratch/etc/init.d/limcore-netpause" "$scratch/usr/share/limcore/scripts/netpause_apply.uc" "$scratch/www/luci-static/resources/limcore.js" | tr '\n' ' ')" '755 755 644 '
check 'update cache' "$(ls "$scratch/tmp")" ''

echo 'limcore.config.hwid=mine' > "$scratch/uci"
check 'hwid kept' "$(defaults; cat "$scratch/uci")" 'exit 0
includes
netpause enable
netpause start
limcore.config.hwid=mine'

: > "$scratch/uci"
rm -r "$scratch/sys"
echo machine > "$scratch/etc/machine-id"
PATH="$scratch/bin:$PATH" SCRATCH="$scratch" sh "$scratch/luci-app-limcore" > /dev/null 2>&1
check 'hwid from machine-id' "$(cut -c 1-28 "$scratch/uci")" "limcore.config.hwid=$(printf machine | md5sum | cut -c 1-8)"

mkdir -p "$scratch/etc/config"
: > "$scratch/etc/config/netpause"
cat > "$scratch/uci" <<'EOF'
limcore.config.hwid=mine
netpause.device0.mac=aa
netpause.device0.label=TV set
netpause.device0.paused=1
netpause.device1.mac=bb
netpause.device1.note=kids
netpause.device1.paused=0
EOF
check 'netpause adopted' "$(defaults; grep ^limcore "$scratch/uci")" 'exit 0
commit limcore
includes
netpause enable
netpause start
limcore.config.hwid=mine
limcore.new0=device
limcore.new0.mac=aa
limcore.new0.label=TV set
limcore.new0.paused=1
limcore.new1=device
limcore.new1.mac=bb
limcore.new1.note=kids'
before=$(cat "$scratch/uci")
check 'netpause adopted once' "$(defaults | head -n 2; cat "$scratch/uci")" "exit 0
includes
$before"

: > "$scratch/trace"
check 'migration: exit 0 when the script fails' "$(PATH="$scratch/bin:$PATH" SCRATCH="$scratch" sh "$scratch/luci-app-limcore-migration"; echo $?)" 0
check 'migration: the script' "$(cat "$scratch/trace")" "ucode $scratch/etc/limcore/scripts/migrate_config.uc"

echo "test_defaults: $passed passed, $failed failed"
[ "$failed" = 0 ]
