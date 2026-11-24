#!/bin/sh
# End to end in a private mount namespace (root): unshare -m sh stub/e2e.sh
set -e
mount --make-rprivate /
here=$PWD
for d in /tmp /etc/init.d /run; do mount -t tmpfs none $d; done
mkdir -p /tmp/e2e /tmp/sysinfo
printf 'ASUSRT-AX53U\n' > /tmp/sysinfo/model
tr -d '\r' < "$here/stub/wget" > /tmp/e2e/wget; tr -d '\r' < "$here/stub/service" > /etc/init.d/limcore
chmod +x /tmp/e2e/wget /etc/init.d/limcore
mount --bind /tmp/e2e/wget /usr/bin/wget
[ -e /usr/bin/curl ] && printf '#!/bin/sh\nexit 7\n' > /tmp/e2e/curl && chmod +x /tmp/e2e/curl && mount --bind /tmp/e2e/curl /usr/bin/curl
cat > /tmp/e2e/uci.json <<'J'
[ { ".name": "config", ".type": "limcore", "routing_mode": "global", "main_node": "gone" },
  { ".name": "subscription", ".type": "limcore", "hwid": "it's $(id)", "subscription_url":
    [ "https://a.example.com/S3cr3t#f", "https://endless.example.com/S3cr3t" ] } ]
J
export STUB_UCI=/tmp/e2e/uci.json
run() {
	echo "== $1"; shift
	: > /tmp/e2e/service.log; : > /tmp/e2e/wget.log; rm -f /run/limcore/daemon.log
	set +e; timeout 60 ucode -L "$here/stub" "$here/update_subscriptions.uc" "$@"; echo "exit $?"; set -e
	echo "service: $(tr '\n' ' ' < /tmp/e2e/service.log)"; cat /run/limcore/daemon.log
	echo "files left: $(ls /tmp | grep -c limcore-sub)"
}
run first
head -1 /tmp/e2e/wget.log
cat /tmp/e2e/uci.json
run unchanged
run unknown ffff
rm /tmp/e2e/uci.json; printf '[{".name":"config",".type":"limcore"},{".name":"subscription",".type":"limcore","subscription_url":["https://a.example.com/x"]}]' > /tmp/e2e/uci.json
export STUB_BEHIND=1 STUB_FEATURES=none
run "behind a dead proxy"
