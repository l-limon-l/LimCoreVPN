#!/bin/sh
# Exercise init hooks with no procd, UCI or host network changes.
set -e
. "$(dirname "$0")/../root/etc/init.d/limcore"
RUN=$(mktemp -d)
trap 'rm -rf "$RUN"' EXIT
NEW=$RUN/new
STATE=$RUN/state
echo old > "$RUN/core.json"
log() { echo "$*"; }
config_load() { :; }
mem_limit() { :; }
core_running() { :; }
find_core() { :; }
make_config() { echo new > "$1"; }
infra_state() { echo state; }
dnsmasq_redirected() { :; }
procd_lock() { :; }
stop() { exit 21; }
start() { exit 28; }
ucode() { return "$generation"; }
hup_core() { return 1; }
by_rules() { return 1; }
CORE=$RUN/check
printf '%s\n' '#!/bin/sh' 'echo warning >&2' > "$CORE"
chmod +x "$CORE"
check_config "$RUN/core.json"
echo 'exit 1' >> "$CORE"
generation=0
if reload_service; then exit 22; fi
if restart; then exit 29; fi
test "$(cat "$RUN/core.json")" = old
printf '%s\n' '#!/bin/sh' 'exit 0' > "$CORE"
generation=1
if reload_service; then exit 23; fi
generation=0
infra_state > "$STATE"
if reload_service; then exit 24; fi
test "$(cat "$RUN/core.json")" = old
firewall_lock() { :; }
nft_removal() { :; }
fw4() { return 1; }
if firewall_up; then exit 25; fi
START_RESULT=ready
tries_seen=0
dns_ready() { tries_seen=$((tries_seen + 1)); [ "$tries_seen" -ge 2 ]; }
sleep() { :; }
stop() { echo stopped > "$RUN/stopped"; }
routes_up() { :; }
dnsmasq_up() { exit 26; }
if service_started; then exit 27; fi
test -s "$RUN/stopped"
test "$tries_seen" = 2
echo "PASS: config validation, reload rollback, firewall failure and DNS ordering"
