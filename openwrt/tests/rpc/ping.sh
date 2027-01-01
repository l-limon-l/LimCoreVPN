#!/bin/sh
# Run the actual rpcd command in a shell with a deterministic curl. No network.
set -eu
rpc="$(dirname "$0")/../../root/usr/share/rpcd/ucode/luci.limcore"
work=$(mktemp -d /tmp/limcore-ping.XXXXXX)
trap 'rm -rf "$work"' EXIT
{
  echo "import { readfile } from 'fs';"
  sed -n '/^const shellquote =/p; /^const WARM_URL /p; /^const FALLBACK_URL /p' "$rpc"
  echo 'const NP_RESULT = ARGV[1];'
  echo 'const ping_conf = () => ({ url: ARGV[0] || WARM_URL, type: "get" });'
  sed -n '/^function warm_cmd(/,/^}/p; /^function warm_delay(/,/^}/p; /^function xhttp_endpoint(/,/^}/p; /^function np_results(/,/^}/p; /^function merge_sample(/,/^}/p' "$rpc"
  cat <<'END'
let entries = {
  group: { type: 'urltest', outbounds: ['a'] },
  a: { type: 'vless', transport: { type:'xhttp' }, server: 'example.org', server_port: 443 }
};
if (xhttp_endpoint(entries, 'group') !== "'example.org' 443") die("wrong group member");
entries.a.detour = 'another';
if (xhttp_endpoint(entries, 'group') != null) die("detour");
let last = {}, tcp = {};
for (let r in np_results()) merge_sample(last, tcp, r);
if (last.a !== null || tcp.a != 47 || last.b != 51 || tcp.b != null || last.c !== null || tcp.c != null)
  die("mixed TCP and tunnel results");
print(warm_cmd(9093, '$1'));
END
} >"$work/test.uc"
cd "$work"
cat >results <<'END'
cfg-a-out tcp 200:0.047
cfg-b-out tcp 200:0.030
cfg-b-out warm 204:0.051
cfg-c-out tcp 200:0.099
cfg-c-out FAIL
END
cat >curl <<'END'
#!/bin/sh
echo "$*" >>calls
case "$*" in
  *cp.cloudflare.com*) printf ' 204:0.077'; exit 0;;
esac
case "$MODE" in
  ok) printf ' 204:0.055 204:0.043';;
  second) printf ' 204:0.055 200:6.000'; exit 28;;
  refused) printf ' 000:0.001'; exit 7;;
  error) printf ' 503:0.045 503:0.043';;
  timeout) printf ' 000:6.000'; exit 28;;
esac
END
chmod +x curl
export PATH="$work:$PATH"
check() {
  : >calls
  cmd=$(ucode -S test.uc "${4:-}" results)
  actual=$(MODE="$1" sh -c "$cmd" probe cfg-a-out)
  [ "$actual" = "$2" ] && [ "$(wc -l <calls)" -eq "$3" ] || { echo "failed $1 ($actual)"; exit 1; }
  if grep -vF 'socks5h://cfg-a-out:x@127.0.0.1:9093' calls; then exit 1; fi
}
check ok ' 204:0.055 204:0.043' 1
check second ' 204:0.055' 1
check refused ' 204:0.077' 2
check error ' 204:0.077' 2
check timeout ' 204:0.077' 2
grep -q -- '--max-time 4 https://cp.cloudflare.com/' calls
check timeout '' 1 https://example.org/test
echo 'Ping checks passed'
