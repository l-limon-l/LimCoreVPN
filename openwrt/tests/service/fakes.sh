# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
# Unpacks the router's fakes into the root $R (test_service.sh). nft, ip and flock are real, in a network
# namespace of the test's own.

fake() { # <path>: an executable from stdin
	mkdir -p "$R/${1%/*}"
	cat > "$R/$1"
	chmod +x "$R/$1"
}

# What the service uses of rc.common, functions.sh and procd.sh; "procd" keeps its processes in /fake/procd.
fake etc/rc.common <<'X'
#!/bin/sh
initscript=$1
action=${2:-help}
shift 2
P=/fake/procd

# busybox prefers its own applets to files in PATH; functions come before both
uname() { [ "$1" = -r ] && cat /fake/kernel; }
ip() { echo "ip $*" >> /fake/calls; /bin/busybox ip "$@"; }
# A router without them: with the first file start-stop-daemon fails, with the second setsid is missing
[ ! -f /fake/no_ssd ] || alias start-stop-daemon=false
[ ! -f /fake/no_setsid ] || command() { false; }

config_load() {
	local word type rest name
	for word in $(set | sed -n 's/^\(CONFIG_[A-Za-z0-9_]*\)=.*/\1/p'); do unset "$word"; done
	[ -f "/etc/config/$1" ] || return 1
	while read -r word type rest; do
		rest="${rest#[\'\"]}"
		rest="${rest%[\'\"]}"
		case "$word" in
		config) name=$rest ;;
		option) eval "CONFIG_${name}_$type=\$rest" ;;
		esac
	done < "/etc/config/$1"
}
config_get() { eval "$1=\"\${CONFIG_$2_$3:-\$4}\""; }
config_get_bool() {
	local _v
	config_get _v "$2" "$3" "$4"
	case "$_v" in
	1|on|true|yes|enabled) _v=1 ;;
	0|off|false|no|disabled) _v=0 ;;
	*) _v=$4 ;;
	esac
	eval "$1=$_v"
}

procd_lock() {
	flock -n 1000 2>/dev/null && return
	exec 1000>/var/lock/procd_limcore.lock
	flock 1000
}
procd_open_service() { procd_lock; rm -rf $P/new; mkdir -p $P/new; }
procd_open_instance() { INST=$1; : > "$P/new/$INST"; }
procd_set_param() {
	local key=$1
	shift
	[ "$key" != file ] || set -- "$1" "$(md5sum < "$1")"
	[ "$key" != env ] || echo "$*" > "$P/env.$INST"
	echo "$key $*" >> "$P/new/$INST"
}
procd_close_instance() { :; }
alive() { [ -f "$P/pid.$1" ] && kill -0 "$(cat "$P/pid.$1")" 2>/dev/null; }
procd_close_service() {
	local f i
	: > /fake/triggers
	service_triggers
	for f in $P/def.*; do
		[ -f "$f" ] || continue
		i=${f#$P/def.}
		[ -f "$P/new/$i" ] || { kill "$(cat "$P/pid.$i")" 2>/dev/null; rm -f "$f" "$P/pid.$i"; }
	done
	for f in $P/new/*; do
		[ -f "$f" ] || continue
		i=${f##*/}
		if cmp -s "$f" "$P/def.$i" && alive "$i"; then continue; fi
		! alive "$i" || kill "$(cat "$P/pid.$i")"
		cp "$f" "$P/def.$i"
		(
			exec 1000>&- </dev/null >/dev/null 2>&1
			unset GOMEMLIMIT QUIC_GO_DISABLE_GSO
			! grep -q '^env ' "$f" || export $(cat "$P/env.$i")
			exec $(sed -n 's/^command //p' "$f")
		) &
		echo $! > "$P/pid.$i"
	done
}
procd_kill() {
	local f
	for f in $P/pid.*; do
		[ ! -f "$f" ] || kill "$(cat "$f")" 2>/dev/null
	done
	rm -f $P/pid.* $P/def.* $P/env.*
	: > /fake/triggers
}
procd_send_signal() { echo "signal $*" >> /fake/calls; kill -"$3" "$(cat "$P/pid.$2")"; }
procd_add_reload_trigger() { echo "reload $*" >> /fake/triggers; }
procd_add_interface_trigger() { echo "interface $*" >> /fake/triggers; }

enabled() { [ -e /etc/rc.d/S99limcore ]; }

. "$initscript"

start() { procd_open_service; start_service "$@"; procd_close_service; service_started; }
# The fake core is a shell process without sockets.
dns_ready() { core_running; }
stop() { procd_lock; stop_service "$@"; procd_kill; service_stopped; }
reload() { procd_lock; reload_service "$@"; }
restart() { stop "$@"; start "$@"; }

case " start stop restart reload $EXTRA_COMMANDS " in
*" $action "*) "$action" "$@" ;;
*) echo "no such action: $action"; exit 1 ;;
esac
X

fake usr/bin/ubus <<'X'
#!/bin/sh
[ "$*" = 'call service list {"name":"limcore"}' ] || { echo "ubus: $*" >> /fake/unexpected; exit 1; }
[ -f /fake/procd/pid.limcore ] || { echo '{ "limcore": { } }'; exit 0; }
pid=$(cat /fake/procd/pid.limcore)
running=false
kill -0 "$pid" 2>/dev/null && running=true
echo "{ \"limcore\": { \"instances\": { \"limcore\": { \"running\": $running, \"pid\": $pid } } } }"
X

fake usr/bin/jsonfilter <<'X'
#!/bin/sh
case "$2" in
@.limcore.instances.limcore.running|@.limcore.instances.limcore.pid)
	sed -n "s/.*\"${2##*.}\": \([a-z0-9]*\).*/\1/p" ;;
*) echo "jsonfilter: $*" >> /fake/unexpected; exit 1 ;;
esac
X

# A package is a flat list of "package.section[.option]=value" lines in /fake/uci, as "uci -X show" prints it.
fake usr/bin/uci <<'X'
#!/bin/sh
while :; do
	case "$1" in
	-q) shift ;;
	-X) X=1; shift ;;
	*) break ;;
	esac
done
cmd=$1
shift
change() { # <set|delete> <argument>
	f=/fake/uci/${2%%.*}
	touch "$f"
	case "$1" in
	set)
		key=${2%%=*} value=${2#*=}
		value=${value#\'} value=${value%\'}
		case "$key" in *.*.*) value="'$value'" ;; esac
		line="$key=$value" awk -v k="$key" '
			index($0, k "=") == 1 { print ENVIRON["line"]; found = 1; next }
			{ print }
			END { if (!found) print ENVIRON["line"] }' "$f" > "$f.t" ;;
	delete)
		awk -v k="$2" 'index($0, k "=") != 1 && index($0, k ".") != 1' "$f" > "$f.t"
		! cmp -s "$f" "$f.t" || { rm "$f.t"; return 1; } ;;
	*) echo "uci: $*" >> /fake/unexpected; return 1 ;;
	esac
	mv "$f.t" "$f"
}
case "$cmd" in
show)
	[ -n "$X" ] || echo "uci show without -X" >> /fake/unexpected
	case "$1" in
	'dhcp.@dnsmasq[0]') cat /fake/uci/dhcp ;;
	*) cat "/fake/uci/$1" ;;
	esac ;;
set|delete) change "$cmd" "$1" ;;
batch) while read -r c a; do [ -z "$c" ] || change "$c" "$a"; done ;;
commit) echo "uci commit $1" >> /fake/calls ;;
*) echo "uci: $cmd $*" >> /fake/unexpected ;;
esac
X

# As fw4 does: empties the table's rules, keeps the chains and sets it does not know.
fake usr/bin/fw4 <<'X'
#!/bin/sh
echo "fw4 $*" >> /fake/calls
[ ! -f /fake/fw4_fails ] || exit 1
include() { [ ! -f "/var/run/limcore/$1" ] || echo "include \"/var/run/limcore/$1\""; }
{
	printf 'table inet fw4\nflush table inet fw4\ntable inet fw4 {\n'
	for chain in input forward; do
		printf 'chain %s {\ntype filter hook %s priority 0; policy accept;\n' $chain $chain
		include fw4_$chain.nft
		echo '}'
	done
	include fw4_post.nft
	echo '}'
} > /fake/ruleset
nft -f /fake/ruleset 2>>/fake/fw4_errors
X

fake usr/bin/ucode <<'X'
#!/bin/sh
echo "ucode $*" >> /fake/calls
case "$1" in
/etc/limcore/scripts/generate_client.uc)
	[ ! -f /fake/generated ] || cp /fake/generated "$LIMCORE_CORE_OUT" ;;
/etc/limcore/scripts/firewall.uc)
	[ ! -f /fake/firewall_fails ] || exit 1
	for f in forward input post; do
		[ ! -f /fake/fw/$f ] || cp /fake/fw/$f "$LIMCORE_FW_DIR/fw4_$f.nft"
	done ;;
/etc/limcore/scripts/protect_dns.uc) echo '// protected' >> "$2" ;;
/etc/limcore/scripts/ip_lists.uc) cat /fake/ip_lists 2>/dev/null ;;
*) echo "ucode: $*" >> /fake/unexpected; exit 1 ;;
esac
X

fake usr/bin/sing-box <<'X'
#!/bin/sh
echo "core $* GOMEMLIMIT=$GOMEMLIMIT GSO=$QUIC_GO_DISABLE_GSO" >> /fake/calls
case "$1" in
version) printf 'sing-box version 1.13.5-test\n\nEnvironment: go1.27\n' ;;
check)
	[ "$2" = -c ] || exit 1
	! grep -q BAD "$3" || { printf '\033[31mFATAL\033[0m[0000] unknown field\n' >&2; exit 1; }
	! grep -q WARN "$3" || echo "WARN deprecated option" >&2
	! grep -q KILLED "$3" || exit 137 ;;
run)
	[ "$2" = --config ] || exit 1
	exec 7>>/var/run/limcore/core.log
	# The handlers only take notes: this old ash may hang in a command run by one
	trap 'term=1' TERM
	trap 'hup=1' HUP
	echo "run $(cat "$3")" >> /fake/core_events
	echo "core $$ is up" >&7
	while [ -z "$term" ]; do
		[ -z "$hup" ] || { hup=; echo "hup $(cat "$3")" >> /fake/core_events; }
		usleep 100000
	done
	sleep "$(cat /fake/exit_delay)"
	[ -f /fake/same_cache ] || echo "cache of $$" > /var/run/limcore/cache.db
	echo "last words of $$" >&7 ;;
esac
X

# Whether the redirect is there at the moment dnsmasq rereads its files
fake etc/init.d/dnsmasq <<'X'
#!/bin/sh
redirect=plain
[ ! -s /tmp/dnsmasq.cfg01411c.d/dnsmasq-limcore.conf ] || redirect=redirected
echo "dnsmasq $1 $redirect" >> /fake/calls
X

fake etc/init.d/cron <<'X'
#!/bin/sh
echo "cron $1" >> /fake/calls
X

# Notes its session and the service's lock; with /fake/update_restarts it acts as the installer.
fake usr/bin/limcore-update <<'X'
#!/bin/sh
echo $$ > /tmp/limcore-update.pid
session=foreign lock=free
[ "$(awk '{ print $6 }' /proc/$$/stat)" = "$(awk '{ print $6 }' /proc/1/stat)" ] || session=own
[ ! -e /proc/$$/fd/1000 ] || lock=held
echo "update $* session=$session lock=$lock" >> /fake/updates
echo "update output"
if [ -f /fake/update_restarts ]; then
	/etc/init.d/limcore restart
	echo "restarted" >> /fake/updates
fi
[ ! -f /fake/update_stays ] || exec sleep 300
rm -f /tmp/limcore-update.pid
X

for script in health_probe.sh pin_watch.sh clean_log.sh; do
	fake "etc/limcore/scripts/$script" <<'X'
#!/bin/sh
exec sleep 1000
X
done
