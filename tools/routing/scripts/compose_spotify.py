#!/usr/bin/env python3
"""Собирает spotify/ip.json: spotify/extra_ip.lst плюс текущие адреса серверов Spotify.

Клиент Spotify ходит к accesspoint по своему протоколу (порты 4070/443/80) без TLS и SNI,
поэтому доменное правило это соединение не видит, нужен IP. Accesspoint'ы — отдельные
машины в Google Cloud, а адреса у них меняются, так что копия в репозитории быстро
устареет. Поэтому список хостов берётся у apresolve.spotify.com (к нему добавляются
известные региональные имена), имена резолвятся через DoH, и каждый адрес идёт как /32
(/128). Если не нашлось ни одного адреса, сборка падает, а не выкладывает огрызок.
"""

import ipaddress
import json
import pathlib
import sys
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
APRESOLVE = "https://apresolve.spotify.com/?type=accesspoint&type=dealer&type=spclient"
REGIONS = ("gew1", "gew4", "gae2", "guc3", "gue1")
DOH = ("https://dns.google/resolve", "https://cloudflare-dns.com/dns-query")


def fetch_json(url):
    req = urllib.request.Request(url, headers={"User-Agent": "LimCore-routing",
                                               "Accept": "application/dns-json"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read())


def resolve(name):
    found = set()
    for kind, code in (("A", 1), ("AAAA", 28)):
        for doh in DOH:
            try:
                answer = fetch_json(f"{doh}?name={urllib.parse.quote(name)}&type={kind}")
            except Exception:
                continue
            for rec in answer.get("Answer", []):
                if rec.get("type") == code:
                    found.add(ipaddress.ip_address(rec["data"]))
            break
    return found


def static():
    for line in (ROOT / "spotify" / "extra_ip.lst").read_text("utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if line:
            yield ipaddress.ip_network(line)


hosts = {f"ap-{r}.spotify.com" for r in REGIONS}
hosts |= {f"{r}-dealer.spotify.com" for r in REGIONS}
hosts |= {f"{r}-spclient.spotify.com" for r in REGIONS}
try:
    for entries in fetch_json(APRESOLVE).values():
        hosts |= {e.rsplit(":", 1)[0] for e in entries}
except Exception as e:
    print(f"apresolve не ответил ({e}), только известные имена")

nets = set(static())
resolved = set()
for host in sorted(hosts):
    resolved |= {ipaddress.ip_network(a) for a in resolve(host)}
resolved = {n for n in resolved if not any(n.subnet_of(s) for s in nets if s.version == n.version)}
if not resolved:
    raise SystemExit("не удалось получить ни одного адреса Spotify — сборка остановлена")
nets |= resolved

cidrs = [str(n) for n in sorted(nets, key=lambda n: (n.version, n))]
out = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "spotify" / "ip.json"
out.write_text(json.dumps({"version": 1, "rules": [{"ip_cidr": cidrs}]}, indent=2) + "\n", "utf-8")
print(f"spotify_ip: {len(cidrs)} сетей, из них адресов серверов {len(resolved)}")
