#!/bin/sh
# Exercise the production serial worker without opening sockets or running a core.
set -eu
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
worker="$here/../root/etc/limcore/scripts/speedtest.sh"
# Put the test doubles immediately before the worker loop, after all functions.
sed '/^rm -rf "\$TMPD"/,$d' "$worker" > "$tmp/run"
cat >> "$tmp/run" <<'SH'
TMPD="$RESULT.d"
uci() { echo "$SECTION"; }
start_core() { return 0; }
cleanup_core() { :; }
ucode() {
	for id in 1 2 3 4 5; do
		echo "node$id.invalid http://node$id.invalid/speedtest Test $id"
	done
}
curl() {
	echo "$SECTION $*" >> "$LOG"
	case "$*" in
		*servers\?*)
			[ "$SECTION" != offline ] || return 28
			echo 200 ;;
		*latency.txt*|*/hello*) return 28 ;;
		*speed_download*)
			[ "$SECTION" = ok ] && echo '1000000 2000000' || echo '0 0' ;;
		*speed_upload*) echo '600000 1000000' ;;
		*) return 1 ;;
	esac
}
SH
sed -n '/^rm -rf "\$TMPD"/,$p' "$worker" >> "$tmp/run"
echo 'ok slow' > "$tmp/queue"
"${TEST_SHELL:-sh}" "$tmp/run" unused 5340 'offline slow' "$tmp/result" "$tmp/cfg" "$tmp/calls" "$tmp/queue" "$tmp/running"
test "$(wc -l < "$tmp/result")" -eq 3
grep -q '"section":"offline".*"state":"error"' "$tmp/result"
grep -q '"section":"slow".*"state":"error"' "$tmp/result"
grep -q '"section":"ok".*"state":"done".*"download":4000000,"upload":2400000' "$tmp/result"
test "$(grep -Ec 'latency.txt|/hello' "$tmp/calls")" -eq 4
test "$(grep -c 'speed_upload' "$tmp/calls")" -eq 4
if grep -q '^slow .*speed_upload' "$tmp/calls"; then exit 1; fi
echo 'Speed test queue, failed discovery, latency fallback and transfer recovery passed'
