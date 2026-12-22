#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
# Runs the unmodified init script under BusyBox ash in a chroot with namespaces of its own (mounts, processes,
# network). Needs root, a static busybox, nft, flock, unshare.
# usage: [ONLY=<regex of test names>] [VERBOSE=1] test_service.sh [folder with limcore and firewall_includes.sh; the package's by default]
#        test_service.sh --list

TESTS="$(sed -n 's/^\(t_[a-z0-9_]*\)() {$/\1/p' "$0" | grep -E "${ONLY:-.}")"
if [ "$1" = --list ]; then
	echo "$TESTS"
	exit
fi

if [ "$1" != --inside ]; then
	here="$(cd "$(dirname "$0")" && pwd)"
	if [ -n "$1" ]; then
		src="$(cd "$1" && pwd)"
	else	# the package's own files, side by side
		src="$(mktemp -d /tmp/limcore-src.XXXXXX)"
		cp "$here/../../root/etc/init.d/limcore" "$here/../../root/etc/limcore/scripts/firewall_includes.sh" "$src/"
	fi
	[ "$(id -u)" = 0 ] || { echo "needs root"; exit 2; }
	for tool in busybox nft flock unshare; do
		command -v $tool >/dev/null || { echo "no $tool"; exit 2; }
	done

	busybox="$(command -v busybox)"
	sh -n "$src/limcore" && "$busybox" ash -n "$src/limcore" && "$busybox" ash -n "$src/firewall_includes.sh" ||
		{ echo "syntax error"; exit 1; }
	if command -v shellcheck >/dev/null; then
		shellcheck -s dash -e SC2034,SC3043 "$src/limcore" "$src/firewall_includes.sh"
	else
		echo "(no shellcheck here)"
	fi

	R="$(mktemp -d /tmp/limcore-svc.XXXXXX)"
	trap 'rm -rf --one-file-system "$R"' EXIT
	mkdir -p "$R"/bin "$R"/proc "$R"/dev "$R"/sys/class/net/eth0 "$R"/usr/sbin
	cp "$busybox" "$R/bin/busybox"
	"$busybox" --list | while read -r applet; do
		[ "$applet" = busybox ] || [ -e "$R/bin/$applet" ] || ln -s busybox "$R/bin/$applet"
	done
	cp "$(command -v ip)" "$R/usr/sbin/ip-full" # busybox shows no local IPv6 routes
	for tool in nft flock ip; do
		[ $tool = ip ] || cp "$(command -v $tool)" "$R/usr/sbin/$tool"
		ldd "$(command -v $tool)" | grep -o '/[^ ]*' | while read -r lib; do
			mkdir -p "$R${lib%/*}"
			[ -e "$R$lib" ] || cp -L "$lib" "$R$lib"
		done
	done
	. "$here/fakes.sh"
	cp "$src/limcore" "$R/etc/init.d/limcore"
	cp "$src/firewall_includes.sh" "$R/firewall_includes.sh"
	chmod +x "$R/etc/init.d/limcore"
	cp "$0" "$R/test.sh"

	# shellcheck disable=SC2016
	R="$R" unshare -m -p -n -f --kill-child sh -c '
		mount -t proc proc "$R/proc" && mount --bind /dev "$R/dev" || exit 2
		ip link set lo up
		# unshare leaves SIGTERM ignored
		exec env --default-signal=TERM,INT chroot "$R" /bin/busybox env -i VERBOSE="$VERBOSE" ONLY="$ONLY" PATH=/usr/sbin:/usr/bin:/bin /bin/busybox ash /test.sh --inside' &
	inside=$!
	trap 'kill -9 $inside; exit 1' TERM INT HUP
	wait $inside
	exit
fi

# --- Inside --------------------------------------------------------------------

S=service
RUN=/var/run/limcore
CT=/etc/crontabs/root
DM=/tmp/dnsmasq.cfg01411c.d
PASSED=0
FAILED=0
CALL_LIMIT=20 # seconds for one call of the init script
CASE_LIMIT=60 # for a case: then everything it runs is killed, and the test goes on

service() {
	timeout $CALL_LIMIT /etc/init.d/limcore "$@"
	[ $? -lt 128 ] || fail "'$1' ended by the time limit"
}
fail() {
	FAILED=$((FAILED + 1))
	echo "FAIL [$CASE] $1"
}
watch() { # <next case>: ends what still runs of the last one, its watchdog too (this shell is init here)
	kill -9 -1 2>/dev/null
	if [ -s /timed_out ]; then
		fail "time limit reached: $(cat /timed_out)"
		rm /timed_out
	fi
	CASE="$1"
	( sleep $CASE_LIMIT; echo "$CASE" > /timed_out; kill -9 -1 ) &
}

ok() { # <what> <command...>
	local what="$1"
	shift
	if "$@" >/fake/ok_output 2>&1; then
		PASSED=$((PASSED + 1))
	else
		fail "$what: $*"
		cat /fake/ok_output
	fi
}
no() { # <what> <command...>
	local what="$1"
	shift
	ok "$what" not "$@"
}
not() { ! "$@"; }
eq() { [ "$1" = "$2" ] || { echo "  got: $1"; echo "  not: $2"; return 1; }; }
contains() { case "$1" in *"$2"*) ;; *) echo "  got: $1"; return 1 ;; esac; }
count() { grep -c -e "$1" "$2"; }
logged() { grep -qE "^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9:]{8} \[DAEMON\] $1" $RUN/daemon.log; }
called() { grep -qE -- "^$1" /fake/calls; }
cat_calls() { echo "$(grep -E "$1" /fake/calls)"; }
core_up() { [ -f /fake/procd/pid.limcore ] && kill -0 "$(cat /fake/procd/pid.limcore)" 2>/dev/null; }
pid() { cat /fake/procd/pid.limcore; }
ours() { nft -t list table inet fw4 2>/dev/null | grep -E '(chain|set) limcore_'; }
rules() { /bin/busybox ip $1 rule | grep -cE "fwmark (0x)?$2 lookup $3"; }
settle() { usleep 500000; } # for what the core does after a signal

forget() { : > /fake/calls; : > /fake/core_events; rm -f $RUN/daemon.log; }

set_opt() { # <section> <option> <value>: in /etc/config/limcore
	sed -i "/^	option $2 /d" /etc/config/limcore
	sed -i "/^config limcore '$1'/a\\	option $2 '$3'" /etc/config/limcore
}

untouched_network() {
	local f
	no "no dnsmasq redirect" test -e $DM/dnsmasq-limcore.conf
	no "no dnsmasq folder" test -e $DM/dnsmasq-limcore.d
	for f in forward input post; do no "fw4_$f.nft is empty" test -s $RUN/fw4_$f.nft; done
	no "no chains or sets of ours" ours
	ok "no IPv4 rule" eq "$(rules -4 0x65 100)" 0
	ok "no IPv6 rule" eq "$(rules -6 0x65 100)" 0
	ok "no routes" eq "$(ip-full route show table 100; ip-full -6 route show table 100)" ""
	no "no infra.state" test -e $RUN/infra.state
}

new_case() { # <name>: a router just booted, LimCore configured and enabled
	local p
	watch "$1"
	[ -z "$VERBOSE" ] || echo "$(cut -d' ' -f1 /proc/uptime) $CASE"
	umount /proc/meminfo 2>/dev/null
	nft delete table inet fw4 2>/dev/null
	while /bin/busybox ip rule del fwmark 101 2>/dev/null; do :; done
	while /bin/busybox ip -6 rule del fwmark 101 2>/dev/null; do :; done
	/bin/busybox ip route flush table 100
	/bin/busybox ip -6 route flush table 100
	/bin/busybox ip link del tun-lim 2>/dev/null

	for p in /fake/*; do
		case "$p" in /fake/unexpected|/fake/fw4_errors|/fake/ok_output) ;; *) rm -rf "$p" ;; esac
	done
	rm -rf /var /tmp /etc/limcore/cache.db* /etc/limcore/core.json /etc/config /etc/crontabs /etc/rc.d /opt
	mkdir -p /fake/procd /fake/fw /fake/uci /var/run /var/lock /tmp/etc $DM /etc/config /etc/crontabs /etc/rc.d /usr/share/limcore
	: > /fake/calls
	: > /fake/core_events
	: > /fake/updates
	echo 0 > /fake/exit_delay
	echo 5.15.150 > /fake/kernel
	echo "02:00:00:00:00:01" > /sys/class/net/eth0/address
	ln -s ../init.d/limcore /etc/rc.d/S99limcore
	[ -x /usr/bin/sing-box ] || cp /sing-box.kept /usr/bin/sing-box
	: > /usr/bin/limcore-telemetry
	chmod +x /usr/bin/limcore-telemetry

	echo "15 4 * * * reboot" > $CT
	chmod 600 $CT
	echo "dhcp.cfg01411c=dnsmasq" > /fake/uci/dhcp
	printf '# auto-generated\nconf-dir=%s\nuser=dnsmasq\n' $DM > /tmp/etc/dnsmasq.conf.cfg01411c
	echo "{config 1}" > /fake/generated
	cat > /fake/fw/post <<-X
		set limcore_lan { type ipv4_addr; elements = { 192.0.2.1, 192.0.2.2 }; }
		chain limcore_prerouting { type filter hook prerouting priority -150; policy accept;
		ip daddr @limcore_lan return
		jump limcore_proxy
		}
		chain limcore_proxy {
		counter
		}
	X
	echo "meta mark 0x65 jump limcore_proxy" > /fake/fw/forward
	echo "ip daddr @limcore_lan accept" > /fake/fw/input
	cat > /etc/config/limcore <<-X
		config limcore 'config'
		config limcore 'infra'
		config limcore 'subscription'
	X
	set_opt config main_node node1
	set_opt infra tun_name tun-lim
	cp /etc/config/limcore /usr/share/limcore/limcore.default
	fw4 reload
	: > /fake/calls
}

[ -f /sing-box.kept ] || cp /usr/bin/sing-box /sing-box.kept

reload_case() { # <name>: a running service, the records cleared
	new_case "reload: $1"
	$S start
	settle
	FIRST=$(pid)
	forget
}
stays() { # the core kept running, nothing around it was touched
	ok "same core" eq "$(pid)" "$FIRST"
	ok "network untouched" eq "$(cat_calls '^(fw4|dnsmasq|cron|ip)')" ""
	no "no staging folder left" test -e $RUN/new
}
restarted() { # <reason>
	settle
	ok "logged why" logged "Full restart: $1"
	ok "core runs" core_up
	no "another core" eq "$(pid)" "$FIRST"
	ok "dnsmasq" test -s $DM/dnsmasq-limcore.conf
	ok "firewall" ours
	ok "infra.state" test -s $RUN/infra.state
	no "no staging folder left" test -e $RUN/new
}
snapshot() {
	cat $CT $DM/dnsmasq-limcore.conf $DM/dnsmasq-limcore.d/* $RUN/infra.state $RUN/core.json $RUN/fw4_*.nft
	/bin/busybox ip rule
	/bin/busybox ip -6 rule
	ip-full route show table 100
	ip-full -6 route show table 100
	nft list table inet fw4
	cat /fake/procd/def.*
	find /var/run/limcore /etc /tmp -type f | sort
}

# --- Tests ---------------------------------------------------------------------

t_start() {
new_case "start"
echo "kept cache" > /etc/limcore/cache.db
$S start
settle
ok "core runs" core_up
ok "core has the generated config" eq "$(cat /fake/core_events)" "run {config 1}"
ok "core.json" eq "$(cat $RUN/core.json)" "{config 1}"
ok "core.info" eq "$(cat $RUN/core.info)" '{ "core_type": "singbox", "version": "1.13.5-test" }'
ok "cache from flash" eq "$(cat $RUN/cache.db)" "kept cache"
ok "core command" grep -qx "command /usr/bin/sing-box run --config /var/run/limcore/core.json" /fake/procd/def.limcore
ok "core limits" grep -qx "limits core=unlimited nofile=1000000 1000000" /fake/procd/def.limcore
ok "core stderr" grep -q "^stderr 1" /fake/procd/def.limcore
ok "core respawn" grep -q "^respawn" /fake/procd/def.limcore
ok "instances" eq "$(cd /fake/procd; echo def.*)" "def.limcore def.log-cleaner"
ok "log-cleaner command" grep -qx "command /bin/sh /etc/limcore/scripts/clean_log.sh" /fake/procd/def.log-cleaner
ok "dnsmasq conf" eq "$(cat $DM/dnsmasq-limcore.conf)" "conf-dir=$DM/dnsmasq-limcore.d"
ok "dnsmasq redirect" eq "$(cat $DM/dnsmasq-limcore.d/redirect-dns.conf)" "no-poll
no-resolv
server=127.0.0.1#5333"
ok "dnsmasq restarted once, with the redirect" eq "$(cat_calls ^dnsmasq)" "dnsmasq restart redirected"
ok "ip rule" eq "$(rules -4 0x65 100)" 1
ok "route" eq "$(ip-full route show table 100 | sed 's/ *$//' | cut -d' ' -f1-4)" "local default dev lo"
ok "no IPv6 rule" eq "$(rules -6 0x65 100)" 0
ok "fw4 reloaded once" eq "$(count '^fw4 reload' /fake/calls)" 1
ok "firewall: chains and sets" eq "$(ours | wc -l)" 3
ok "firewall: forward" contains "$(nft list chain inet fw4 forward)" "jump limcore_proxy"
ok "firewall: input" contains "$(nft list chain inet fw4 input)" "@limcore_lan accept"
no "no leftover of the fw4 fake" test -s /fake/fw4_errors
ok "cron: update" grep -qE "^[0-9]+ \* \* \* \* /usr/bin/limcore-update --if-newer >>/tmp/limcore-update.log 2>&1 #limcore_appupdate$" $CT
ok "cron: telemetry" grep -qE "^[0-9]+ \* \* \* \* /usr/bin/limcore-telemetry #limcore_telemetry$" $CT
no "cron: no subscriptions" grep -q autosetup $CT
ok "cron: the user's own line" grep -qx "15 4 \* \* \* reboot" $CT
ok "cron: mode kept" eq "$(stat -c %a $CT)" 600
ok "cron: nothing left beside" eq "$(ls /etc/crontabs)" root
ok "cron: telemetry minute is 0-59" [ "$(sed -n 's/ .*#limcore_telemetry//p' $CT)" -lt 60 ]
ok "logged" logged "sing-box started\.$"
ok "infra.state" test -s $RUN/infra.state
ok "reload trigger" grep -qx "reload limcore" /fake/triggers
ok "wan trigger" grep -qx "interface interface\.\*\.up wan /etc/init.d/limcore wan_up" /fake/triggers
ok "check ran before dnsmasq" eq "$(grep -nE '^(core check|dnsmasq)' /fake/calls | head -n 1 | cut -d: -f2 | cut -c1-10)" "core check"
ok "update ran" eq "$(cat /fake/updates)" "update --if-newer session=own lock=free"
ok "update's log" eq "$(cat /tmp/limcore-update.log)" "update output"
ok "check and run under the same limit" eq "$(grep -oE 'core (check|run).*GOMEMLIMIT=[^ ]*' /fake/calls | sed 's/.*GOMEM/GOMEM/' | sort -u | wc -l)" 1
}

t_start_options() {
new_case "start: options"
set_opt config ipv6_support 1
set_opt config health_log 1
set_opt config pin_auto_return 1
set_opt config main_node urltest
set_opt infra dns_port 5454
set_opt infra tproxy_mark 222
set_opt infra table_mark 200
set_opt infra core_memlimit 96
set_opt subscription auto_update 1
set_opt subscription auto_update_interval 6
echo 6.6.73 > /fake/kernel
rm /usr/bin/limcore-telemetry
rm /tmp/etc/dnsmasq.conf.cfg01411c
for i in 1 2 3; do /bin/busybox ip rule add fwmark 222 table 200; done
$S start
settle
ok "instances" eq "$(cd /fake/procd; echo def.*)" "def.health-probe def.limcore def.log-cleaner def.pin-watch"
ok "health-probe" grep -qx "command /bin/sh /etc/limcore/scripts/health_probe.sh 60" /fake/procd/def.health-probe
ok "pin-watch" grep -qx "command /bin/sh /etc/limcore/scripts/pin_watch.sh 180 150" /fake/procd/def.pin-watch
ok "env" grep -qx "env GOMEMLIMIT=96MiB QUIC_GO_DISABLE_GSO=true" /fake/procd/def.limcore
ok "check under the limit" called "core check -c .*GOMEMLIMIT=96MiB"
ok "IPv4 rule, leftovers gone" eq "$(rules -4 0xde 200)" 1
ok "IPv6 rule" eq "$(rules -6 0xde 200)" 1
ok "IPv6 route" eq "$(ip-full -6 route show table 200 | cut -d' ' -f1-4)" "local default dev lo"
ok "default dnsmasq folder" eq "$(cat /tmp/dnsmasq.d/dnsmasq-limcore.conf)" "conf-dir=/tmp/dnsmasq.d/dnsmasq-limcore.d"
ok "dns_port" grep -qx "server=127.0.0.1#5454" /tmp/dnsmasq.d/dnsmasq-limcore.d/redirect-dns.conf
ok "cron: subscriptions" grep -qx "0 \*/6 \* \* \* /etc/limcore/scripts/update_crond.sh #limcore_autosetup" $CT
no "cron: no telemetry without its script" grep -q telemetry $CT
CASE="marks changed while running"
set_opt infra tproxy_mark 223
set_opt infra table_mark 201
$S reload
ok "old rule gone" eq "$(rules -4 0xde 200)$(rules -6 0xde 200)" 00
ok "old routes gone" eq "$(ip-full route show table 200; ip-full -6 route show table 200)" ""
ok "new rule" eq "$(rules -4 0xdf 201)$(rules -6 0xdf 201)" 11
CASE="dnsmasq folder changed while running"
printf 'conf-dir=%s,*.conf\n' $DM > /tmp/etc/dnsmasq.conf.cfg01411c
$S reload
ok "logged" logged "Full restart: dnsmasq's redirect is missing"
ok "filter cut off" grep -qx "conf-dir=$DM/dnsmasq-limcore.d" $DM/dnsmasq-limcore.conf
no "old folder cleaned" test -e /tmp/dnsmasq.d/dnsmasq-limcore.conf
$S stop
ok "all rules gone" eq "$(rules -4 0xdf 201)$(rules -6 0xdf 201)" 00
}

t_subscription_schedules() {
new_case "subscription schedules"
set_opt subscription auto_update 1
$S start
for pair in "1=0 *" "2=0 */2" "3=0 */3" "4=0 */4" "12=0 */12" "24=0 2" "5=0 2"; do
	set_opt subscription auto_update_interval "${pair%%=*}"
	$S reload
	ok "interval ${pair%%=*}" eq "$(grep autosetup $CT | cut -d' ' -f1,2)" "${pair#*=}"
done
set_opt subscription auto_update_time 23
$S reload
ok "daily at auto_update_time" grep -q "^0 23 \* \* \* " $CT
set_opt subscription auto_update 0
$S reload
no "off" grep -q autosetup $CT
}

t_memory_limit() {
new_case "memory limit"
printf 'MemTotal:         239808 kB\nMemFree: 1 kB\n' > /fake/meminfo
mount --bind /fake/meminfo /proc/meminfo
$S start
ok "2/5 of 234 MiB" grep -qx "env GOMEMLIMIT=93MiB" /fake/procd/def.limcore
echo "MemTotal: 120000 kB" > /fake/meminfo
$S restart
ok "at least 64 MiB" grep -qx "env GOMEMLIMIT=64MiB" /fake/procd/def.limcore
set_opt infra core_memlimit 0
$S restart
no "off" grep -q "^env" /fake/procd/def.limcore
settle
ok "none in the core's environment" eq "$(grep '^core run' /fake/calls | tail -n 1)" "core run --config /var/run/limcore/core.json GOMEMLIMIT= GSO="
set_opt infra core_memlimit auto
$S restart
ok "not a number" grep -qx "env GOMEMLIMIT=64MiB" /fake/procd/def.limcore
umount /proc/meminfo
}

t_pin_watch_needs_urltest() {
new_case "pin-watch needs urltest"
set_opt config pin_auto_return 1
$S start
no "no pin-watch" test -e /fake/procd/def.pin-watch
}

t_intervals_from_the_settings() {
new_case "intervals from the settings"
set_opt config health_log 1
set_opt config health_log_interval 30
set_opt config pin_auto_return 1
set_opt config main_node urltest
set_opt config main_urltest_interval 90
set_opt config pin_auto_return_margin 50
$S start
ok "health-probe" grep -qx "command /bin/sh .*/health_probe.sh 30" /fake/procd/def.health-probe
ok "pin-watch" grep -qx "command /bin/sh .*/pin_watch.sh 90 50" /fake/procd/def.pin-watch
}

t_stop() {
new_case "stop"
set_opt config ipv6_support 1
set_opt subscription auto_update 1
echo 2 > /fake/exit_delay
$S start
settle
core=$(pid)
/bin/busybox ip link add tun-lim type dummy
: > /fake/calls
for i in 1 2 3 4; do /bin/busybox ip rule add fwmark 101 table 100; done
/bin/busybox ip -6 rule add fwmark 101 table 100
$S stop
no "core gone before stop returns" kill -0 "$core"
untouched_network
no "tun removed" /bin/busybox ip link show tun-lim
ok "cache on flash" eq "$(cat /etc/limcore/cache.db)" "cache of $core"
ok "nothing temporary on flash" eq "$(ls /etc/limcore | tr '\n' ' ')" "cache.db scripts "
ok "log kept, last words included" eq "$(cat $RUN/core.log.1)" "core $core is up
last words of $core"
ok "cron: update stays" grep -q appupdate $CT
no "cron: subscriptions gone" grep -q autosetup $CT
no "cron: telemetry gone" grep -q telemetry $CT
ok "cron: the user's line" grep -q reboot $CT
ok "cron restarted once" eq "$(count '^cron restart' /fake/calls)" 1
ok "dnsmasq restarted without the redirect" eq "$(cat_calls ^dnsmasq)" "dnsmasq restart plain"
ok "fw4's chains stay" nft list chain inet fw4 forward
CASE="stop twice"
before="$(ls -li /etc/limcore/cache.db $RUN/core.log.1 $CT)"
: > /fake/calls
$S stop
untouched_network
ok "nothing rewritten" eq "$(ls -li /etc/limcore/cache.db $RUN/core.log.1 $CT)" "$before"
no "cron untouched" called cron
}

t_stop_cache_unchanged() {
new_case "stop: cache unchanged"
echo "kept cache" > /etc/limcore/cache.db
before="$(ls -li /etc/limcore/cache.db)"
: > /fake/same_cache
$S start
settle
$S stop
ok "flash not written" eq "$(ls -li /etc/limcore/cache.db)" "$before"
}

t_stop_fw4_cannot_reload() {
new_case "stop: fw4 cannot reload"
$S start
: > /fake/fw4_fails
$S stop
no "sets and base chains gone as far as nothing refers to them" sh -c 'nft list table inet fw4 | grep -q "chain limcore_prerouting"'
ok "files empty" [ ! -s $RUN/fw4_post.nft ]
}

t_old_release_s_chains_start() {
new_case "old release's chains: start"
nft -f - <<-X
	table inet fw4 { set limcore_lan { type ipv6_addr; }
	chain limcore_old { type filter hook output priority 5; policy drop;
	jump limcore_old2
	}
	chain limcore_old2 { ip6 daddr @limcore_lan accept
	}
	}
	table inet other { chain limcore_foreign { counter
	}
	}
X
$S start
ok "old chains replaced" eq "$(ours | awk '{ print $2 }' | sort | tr '\n' ' ')" "limcore_lan limcore_prerouting limcore_proxy "
ok "fw4 accepted the rules" [ ! -s /fake/fw4_errors ]
$S stop
no "nothing left" ours
ok "other tables untouched" nft list chain inet other limcore_foreign
nft delete table inet other
}

t_stop_of_a_service_that_never_ran() {
new_case "stop of a service that never ran"
$S stop
untouched_network
no "no cron lines added" grep -q limcore $CT
no "no cache written" test -e /etc/limcore/cache.db
}

t_logs_over_a_restart() {
new_case "logs over a restart"
$S start
settle
first=$(pid)
$S restart
settle
ok "core.log.1 is the previous run" eq "$(cat $RUN/core.log.1)" "core $first is up
last words of $first"
ok "core.log is fresh" eq "$(cat $RUN/core.log)" "core $(pid) is up"
CASE="log after a crash"
kill -9 "$(pid)"
settle
crashed=$(pid)
$S start
settle
ok "crashed log kept" eq "$(cat $RUN/core.log.1)" "core $crashed is up"
}

t_start_on_top_of_a_running_core() {
new_case "start on top of a running core"
$S start
settle
first=$(pid)
$S start
settle
ok "same config: same core" eq "$(pid)" "$first"
ok "one rule" eq "$(rules -4 0x65 100)" 1
ok "three objects" eq "$(ours | wc -l)" 3
ok "its log moved" eq "$(cat $RUN/core.log.1)" "core $first is up"
echo "{config 2}" > /fake/generated
$S start
settle
no "another config: another core" eq "$(pid)" "$first"
ok "with it" eq "$(tail -n 1 /fake/core_events)" "run {config 2}"
}

t_idempotent_restarts() {
new_case "idempotent restarts"
set_opt config ipv6_support 1
set_opt subscription auto_update 1
$S start
settle
snapshot > /fake/one
$S restart
settle
snapshot > /fake/two
$S restart
settle
snapshot > /fake/three
$S restart
settle
snapshot > /fake/four
ok "restart 2 = restart 3" diff /fake/two /fake/three
ok "restart 3 = restart 4" diff /fake/three /fake/four
# only the kept log and cache are new after the first one
sed -e '\#^/var/run/limcore/core.log.1$#d' -e '\#/cache.db$#d' /fake/two > /fake/two.short
sed -e '\#/cache.db$#d' /fake/one > /fake/one.short
ok "restart = start" diff /fake/one.short /fake/two.short
ok "one core" eq "$(ps -o ppid,args | grep -c '^ *1 .*sing-box run')" 1
}

t_no_crontabs() {
new_case "no /etc/crontabs"
rm -r /etc/crontabs
$S stop
no "stop does not need it" test -e /etc/crontabs
$S start
ok "cron lines: updates, telemetry, the rules' address lists" eq "$(grep -c limcore_ $CT)" 3
}

t_default_tun() {
new_case "default tun_name"
sed -i "/tun_name/d" /etc/config/limcore
$S start
/bin/busybox ip link add singtun0 type dummy
$S stop
no "removed" /bin/busybox ip link show singtun0
}

t_update_fallbacks() {
new_case "update: no start-stop-daemon"
: > /fake/no_ssd
$S start
settle
ok "setsid" eq "$(cat /fake/updates)" "update --if-newer session=own lock=free"
ok "its log" eq "$(cat /tmp/limcore-update.log)" "update output"
CASE="update: no setsid either"
: > /fake/no_setsid
: > /fake/updates
: > /fake/update_stays
$S restart
settle
ok "a plain background process" eq "$(cat /fake/updates)" "update --if-newer session=foreign lock=free"
$S reload
ok "it does not block the service" core_up
}

t_upgrade_service_disabled() {
new_case "upgrade, service disabled"
rm /etc/rc.d/S99limcore
export PKG_UPGRADE=1
$S start
unset PKG_UPGRADE
settle
no "no core" core_up
ok "nothing called" eq "$(cat /fake/calls)" ""
ok "no update" eq "$(cat /fake/updates)" ""
no "no cron lines" grep -q limcore $CT
no "no run folder" test -e $RUN
CASE="upgrade, service enabled"
ln -s ../init.d/limcore /etc/rc.d/S99limcore
export PKG_UPGRADE=1
$S start
unset PKG_UPGRADE
ok "core runs" core_up
CASE="disabled, started by hand"
$S stop
rm /etc/rc.d/S99limcore
$S start
ok "core runs" core_up
}

t_restart_during_an_update() {
new_case "restart during an update"
: > /fake/update_stays
$S start
settle
ok "update runs" eq "$(cat /fake/updates)" "update --if-newer session=own lock=free"
$S restart
settle
ok "no second one" eq "$(wc -l < /fake/updates)" 1
ok "restarted" core_up
$S stop
ok "it survives a stop" kill -0 "$(cat /tmp/limcore-update.pid)"
ok "its cron line stays" grep -q appupdate $CT
kill "$(cat /tmp/limcore-update.pid)"
settle
$S start
settle
ok "stale pid file: a new one" eq "$(wc -l < /fake/updates)" 2
}

t_the_installer_restarts_the_service() {
new_case "the installer restarts the service"
: > /fake/update_restarts
$S start
for i in 1 2 3 4 5 6 7 8; do grep -q restarted /fake/updates && break; sleep 1; done
ok "no loop, no deadlock" eq "$(cat /fake/updates)" "update --if-newer session=own lock=free
restarted"
ok "core runs" core_up
ok "restarted properly" eq "$(count 'sing-box started' $RUN/daemon.log)" 2
}

t_missing_core() {
new_case "missing core"
rm /usr/bin/sing-box
$S start
no "no core" core_up
ok "logged" logged "sing-box is not installed"
untouched_network
ok "network not even reloaded" eq "$(cat_calls '^(fw4|dnsmasq)')" ""
ok "updates are on" grep -q appupdate $CT
ok "triggers are registered" grep -q "^reload limcore" /fake/triggers
CASE="custom core"
mkdir -p /opt
cp /sing-box.kept /opt/core
set_opt config custom_core_path /opt/core
$S restart
settle
ok "core runs" core_up
ok "the custom one" grep -qx "command /opt/core run --config /var/run/limcore/core.json" /fake/procd/def.limcore
cp /sing-box.kept /usr/bin/sing-box
CASE="a core appeared"
$S reload
ok "full restart" logged "Full restart: the service's settings changed"
ok "the package's core is first" grep -q "^command /usr/bin/sing-box" /fake/procd/def.limcore
CASE="the core disappeared"
rm /usr/bin/sing-box /opt/core
$S restart
no "no core" core_up
untouched_network
no "no subscription or telemetry cron" grep -qE "autosetup|telemetry" $CT
}

t_rejected_config_start() {
new_case "rejected config: start"
echo "{BAD}" > /fake/generated
set_opt subscription auto_update 1
$S start
no "no core" core_up
ok "logged, without colours" logged "The core rejects the config: FATAL\[0000\] unknown field"
untouched_network
ok "subscription and telemetry cron are on" eq "$(grep -cE "#limcore_(autosetup|telemetry)$" $CT)" 2
$S stop
no "stopped: they are off" grep -qE "autosetup|telemetry" $CT
echo "{WARN}" > /fake/generated
$S start
ok "warnings with exit 0 allow startup" core_up
$S stop
for bad in KILLED; do
	CASE="rejected config: $bad"
	echo "{$bad}" > /fake/generated
	$S restart
	no "no core" core_up
	untouched_network
done
CASE="rejected config: start on top of a running core"
echo "{config 1}" > /fake/generated
$S restart
ok "core runs" core_up
echo "{BAD}" > /fake/generated
$S start
settle
no "core stopped" core_up
untouched_network
ok "dnsmasq released" eq "$(cat_calls ^dnsmasq | tail -n 1)" "dnsmasq restart plain"
}

t_no_node_nil() {
new_case "no node: nil"
set_opt config main_node nil
rm /fake/generated
$S start
ok "logged" logged "No node configured yet"
}

t_no_node() {
new_case "no node"
set_opt subscription auto_update 1
set_opt config main_node ''
rm /fake/generated
$S start
ok "logged" logged "No node configured yet — add one under Node Settings, then start LimCore\.$"
no "no core" core_up
untouched_network
ok "subscription and telemetry cron are on" eq "$(grep -cE "#limcore_(autosetup|telemetry)$" $CT)" 2
CASE="generator fails"
set_opt config main_node node1
echo "{stale}" > $RUN/core.json
$S start
ok "logged" logged "failed to generate client config$"
no "no core, not with a stale config either" core_up
untouched_network
}

t_custom_json() {
new_case "custom JSON"
set_opt config routing_mode custom_json
$S start
ok "missing: logged" logged "/etc/limcore/core.json is missing"
no "missing: no core" core_up
untouched_network
echo "{custom}" > /etc/limcore/core.json
$S start
settle
ok "core runs" core_up
ok "protected copy" eq "$(cat $RUN/core.json)" "{custom}
// protected"
ok "the user's file untouched" eq "$(cat /etc/limcore/core.json)" "{custom}"
no "generator not called" called "ucode .*generate_client"
forget
$S reload
ok "reload: unchanged" logged "Nothing changed, the core keeps running\.$"
echo "{custom 2}" > /etc/limcore/core.json
$S reload
ok "reload: in place" logged "Sent the new config to the core\.$"
rm /etc/limcore/core.json
$S reload
ok "reload: file gone" logged "Cannot apply the new config"
ok "previous core still running" core_up
ok "dns still redirected" test -s $DM/dnsmasq-limcore.conf
}

t_broken_settings_file() {
new_case "broken settings file"
: > /etc/config/limcore
$S start
ok "logged" logged "/etc/config/limcore "
ok "restored" cmp /etc/config/limcore /usr/share/limcore/limcore.default
ok "core runs" core_up
CASE="missing settings file"
rm /etc/config/limcore
$S restart
ok "restored" cmp /etc/config/limcore /usr/share/limcore/limcore.default
CASE="no default to restore"
mv /usr/share/limcore/limcore.default /fake/
echo "broken" > /etc/config/limcore
$S restart
ok "logged" logged "/etc/config/limcore is broken, and there is no default"
ok "goes on" core_up
mv /fake/limcore.default /usr/share/limcore/
CASE="other spellings of the section"
for line in 'config limcore "config"' "config 'limcore' 'config'"; do
	printf '%s\n' "$line" > /etc/config/limcore
	$S restart
	ok "kept: $line" eq "$(cat /etc/config/limcore)" "$line"
done
CASE="no limcore section"
printf "config limcorex 'config'\n" > /etc/config/limcore
$S restart
ok "restored" cmp /etc/config/limcore /usr/share/limcore/limcore.default
}

t_firewall_uc_or_fw4_fails() {
new_case "firewall.uc or fw4 fails"
: > /fake/firewall_fails
$S start
ok "logged" logged "Failed to generate the firewall rules"
no "core stopped after firewall failure" core_up
untouched_network
rm /fake/firewall_fails
: > /fake/fw4_fails
$S restart
ok "fw4 logged" logged "fw4 reload failed"
no "core stopped after fw4 failure" core_up
}

t_reload_nothing_changed() {
reload_case "nothing changed"
$S reload
settle
ok "logged" logged "Nothing changed, the core keeps running\.$"
no "no signal" called signal
ok "preflight ran" called "core check"
stays
}

t_reload_new_config() {
reload_case "new config"
echo "{config 2}" > /fake/generated
$S reload
settle
ok "logged" logged "Sent the new config to the core\.$"
ok "checked" called "core check -c $RUN/new/core.json GOMEMLIMIT=[0-9]+MiB"
ok "core.json replaced" eq "$(cat $RUN/core.json)" "{config 2}"
ok "signal once" eq "$(cat_calls ^signal)" "signal limcore limcore HUP"
ok "core saw the new config" eq "$(cat /fake/core_events)" "hup {config 2}"
stays
CASE="reload: the same again"
forget
$S reload
ok "nothing changed" logged "Nothing changed"
}

t_reload_rejected_config() {
reload_case "rejected config"
echo "{BAD}" > /fake/generated
$S reload
settle
ok "logged" logged "Cannot apply the new config, keeping the running one: FATAL\[0000\] unknown field"
ok "core.json stays" eq "$(cat $RUN/core.json)" "{config 1}"
no "no signal" called signal
stays
}

t_reload_accepts_a_warning_only() {
reload_case "accepted: a warning only"
echo "{WARN}" > /fake/generated
$S reload
ok "core.json updated" eq "$(cat $RUN/core.json)" "{WARN}"
stays
}

t_reload_nothing_generated() {
reload_case "nothing generated"
rm /fake/generated
$S reload
settle
ok "logged why" logged "Cannot apply the new config"
ok "previous core still running" core_up
ok "dns still redirected" test -s $DM/dnsmasq-limcore.conf
}

t_reload_core_not_running() {
reload_case "core not running"
kill -9 "$FIRST"
settle
$S reload
restarted "the core is not running"
}

t_reload_service_stopped() {
reload_case "service stopped"
$S stop
$S reload
restarted "the core is not running"
}

t_reload_no_infra_state() {
reload_case "no infra.state"
rm $RUN/infra.state
$S reload
restarted "no record of the running setup"
}

t_reload_each_setting() {
for option in config.routing_mode config.proxy_mode config.ipv6_support config.custom_core_path config.health_log \
	config.health_log_interval config.pin_auto_return config.pin_auto_return_margin config.main_urltest_interval \
	config.telemetry infra.table_mark infra.tproxy_mark infra.tun_name infra.dns_port subscription.auto_update \
	subscription.auto_update_time subscription.auto_update_interval; do
	reload_case "${option}"
	set_opt "${option%.*}" "${option#*.}" 7
	$S reload
	restarted "the service's settings changed"
done
}

t_reload_main_node_becomes_urltest() {
reload_case "main_node becomes urltest"
set_opt config main_node urltest
$S reload
restarted "the service's settings changed"
}

t_reload_main_node_becomes_another_node() {
reload_case "main_node becomes another node"
set_opt config main_node node2
$S reload
ok "logged" logged "Nothing changed"
stays
}

t_reload_an_option_that_is_not_infrastructure() {
reload_case "an option that is not infrastructure"
set_opt infra core_memlimit 80
$S reload
ok "logged" logged "Nothing changed"
stays
}

t_reload_firewall_files() {
for file in forward input post; do
	reload_case "firewall file $file"
	case $file in
	post) sed -i 's/192.0.2.2/192.0.2.3/' /fake/fw/post ;;
	*) echo "counter" >> /fake/fw/$file ;;
	esac
	$S reload
	restarted "the firewall rules changed"
done
}

t_reload_a_missing_and_an_empty_firewall_file() {
new_case "reload: a missing and an empty firewall file"
rm /fake/fw/input
$S start
settle
FIRST=$(pid)
forget
: > /fake/fw/input
$S reload
ok "running one missing, new one empty" logged "Nothing changed"
rm /fake/fw/input
: > $RUN/fw4_input.nft
forget
$S reload
ok "running one empty, new one missing" logged "Nothing changed"
stays
rm /fake/fw/forward
$S reload
ok "a file disappeared" logged "Full restart: the firewall rules changed"
}

t_reload_redirect_missing() {
for gone in dnsmasq-limcore.conf dnsmasq-limcore.d/redirect-dns.conf; do
	reload_case "$gone missing"
	rm $DM/$gone
	$S reload
	restarted "dnsmasq's redirect is missing"
done
}

t_reload_waits_for_the_service_s_lock() {
reload_case "waits for the service's lock"
echo "{config 2}" > /fake/generated
(flock 9; sleep 2; echo "lock released" >> $RUN/daemon.log) 9>/var/lock/procd_limcore.lock &
sleep 1
$S reload
ok "after the other one" eq "$(head -n 1 $RUN/daemon.log)" "lock released"
}

t_wan_up_not_running() {
new_case "wan_up: not running"
$S wan_up
settle
ok "started" core_up
ok "logged" logged "sing-box started"
}

t_wan_up_disabled() {
new_case "wan_up: not running and disabled"
rm /etc/rc.d/S99limcore
$S wan_up
settle
no "not started" core_up
untouched_network
}

t_reload_stopped_and_disabled() {
reload_case "stopped and disabled"
$S stop
rm /etc/rc.d/S99limcore
forget
$S reload
settle
no "not started" core_up
ok "logged" logged "Not running and disabled: nothing to reload."
untouched_network
}

t_ip_lists() {
new_case "Russia: the rules' address lists"
echo changed > /fake/ip_lists
$S start
settle
usleep 500000
ok "a daily refresh" grep -q "^[0-9]* 5 \* \* \* /etc/init.d/limcore ip_lists #limcore_iplists$" $CT
ok "refreshed at start" called "ucode /etc/limcore/scripts/ip_lists.uc"
ok "a new list rebuilds the firewall" logged "The rules' address lists changed, the firewall is rebuilt."
FIRST=$(pid)
forget
: > /fake/ip_lists
$S ip_lists
ok "asked again" called "ucode /etc/limcore/scripts/ip_lists.uc"
no "nothing new, the firewall stays" called "^fw4"
ok "same core" eq "$(pid)" "$FIRST"
echo changed > /fake/ip_lists
forget
$S ip_lists
ok "fw4 reloaded" called "^fw4 reload"
ok "same core" eq "$(pid)" "$FIRST"
$S stop
forget
$S ip_lists
no "stopped: lists kept, no firewall" called "^fw4"
no "no refresh after stop" grep -q "#limcore_iplists" $CT
CASE="global mode: no lists"
set_opt config routing_mode global
forget
$S ip_lists
no "nothing asked" called "ip_lists.uc"
$S start
settle
no "no daily refresh" grep -q "#limcore_iplists" $CT
forget
$S reload
usleep 500000
no "reload asks nothing" called "ip_lists.uc"
}

t_reload_fetches_missing_lists() {
reload_case "Russia: lists of a rule turned on"
echo changed > /fake/ip_lists
$S reload
usleep 800000
ok "nothing else changed" logged "Nothing changed"
ok "the missing lists asked" called "ucode /etc/limcore/scripts/ip_lists.uc --missing$"
ok "firewall rebuilt" logged "The rules' address lists changed, the firewall is rebuilt."
ok "same core" eq "$(pid)" "$FIRST"
}

t_wan_up_nothing_changed() {
reload_case "wan_up, nothing changed"
$S wan_up
settle
ok "signal" eq "$(cat_calls ^signal)" "signal limcore limcore HUP"
ok "core reread its config" eq "$(cat /fake/core_events)" "hup {config 1}"
stays
}

t_wan_up_new_config() {
reload_case "wan_up, new config"
echo "{config 2}" > /fake/generated
$S wan_up
settle
ok "signal once" eq "$(cat_calls ^signal)" "signal limcore limcore HUP"
ok "new config" eq "$(cat /fake/core_events)" "hup {config 2}"
stays
}

t_wan_up_rejected_config() {
reload_case "wan_up, rejected config"
echo "{BAD}" > /fake/generated
$S wan_up
settle
ok "signal" eq "$(cat_calls ^signal)" "signal limcore limcore HUP"
ok "the running config again" eq "$(cat /fake/core_events)" "hup {config 1}"
stays
}

t_wan_up_firewall_changed() {
reload_case "wan_up, firewall changed"
echo "counter" >> /fake/fw/input
$S wan_up
restarted "the firewall rules changed"
}

t_wan_up_nothing_generated() {
reload_case "wan_up, nothing generated"
rm /fake/generated
$S wan_up
ok "rejected" logged "Cannot apply the new config"
stays
}

t_firewall_includes() {
new_case "firewall includes"
cat > /fake/uci/firewall <<-X
	firewall.cfg01=defaults
	firewall.cfg02=include
	firewall.cfg02.path='/etc/firewall.user'
	firewall.old_post=include
	firewall.old_post.path='/var/run/limcore/fw4_post.nft'
	firewall.old_post.type='nftables'
	firewall.limcore_post=include
	firewall.limcore_post.chain='forward'
	firewall.limcore_post.position='chain-pre'
X
sh /firewall_includes.sh
ok "the includes" eq "$(sort /fake/uci/firewall)" "firewall.cfg01=defaults
firewall.cfg02.path='/etc/firewall.user'
firewall.cfg02=include
firewall.limcore_forward.chain='forward'
firewall.limcore_forward.path='/var/run/limcore/fw4_forward.nft'
firewall.limcore_forward.position='chain-pre'
firewall.limcore_forward.type='nftables'
firewall.limcore_forward=include
firewall.limcore_input.chain='input'
firewall.limcore_input.path='/var/run/limcore/fw4_input.nft'
firewall.limcore_input.position='chain-pre'
firewall.limcore_input.type='nftables'
firewall.limcore_input=include
firewall.limcore_post.path='/var/run/limcore/fw4_post.nft'
firewall.limcore_post.position='table-post'
firewall.limcore_post.type='nftables'
firewall.limcore_post=include"
ok "committed" called "uci commit firewall"
cp /fake/uci/firewall /fake/first
sh /firewall_includes.sh
ok "idempotent" cmp /fake/uci/firewall /fake/first
}

for test in $TESTS; do $test; done

watch harness
no "no unexpected calls to the fakes" test -s /fake/unexpected
[ ! -s /fake/unexpected ] || cat /fake/unexpected
no "fw4 never failed to load a ruleset" test -s /fake/fw4_errors
[ ! -s /fake/fw4_errors ] || cat /fake/fw4_errors

echo "$PASSED passed, $FAILED failed"
[ "$FAILED" = 0 ]
