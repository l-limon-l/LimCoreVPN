#!/usr/bin/env python3
"""Copies the third-party rule-sets the OpenWrt app uses into dist/ for limcore.cc/updates/routing/:
itdoginfo's allow-domains (dist/itdoginfo/<name>.srs) and 1andrevich's Re:filter
(dist/refilter/<name>.srs) from their latest releases. Run by build.sh with the sing-box binary.

Re:filter goes byte for byte. itdoginfo's .srs carry only IPv4, although the repository keeps
IPv6 lists too (Subnets/IPv6/<name>.lst): with IPv6 on in the router, Telegram, Meta, Twitter and
the rest went around the proxy over IPv6. Those sets are decompiled, the IPv6 networks are added to
every rule that holds ip_cidr (Discord's are limited to its UDP voice ports, so they stay limited),
and compiled again. A set whose IPv6 list doesn't come is copied as it is."""
import ipaddress
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

DIST = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(os.path.abspath(__file__)), 'dist')
DEV = len(sys.argv) > 3 and sys.argv[3] == 'dev'
SOURCES = {'itdoginfo': 'itdoginfo/allow-domains', 'refilter': '1andrevich/Re-filter-lists'}
IPV6 = 'https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Subnets/IPv6/{}.lst'
SING_BOX = sys.argv[1] if len(sys.argv) > 1 else None


def fetch(url):
    req = urllib.request.Request(url, headers={'User-Agent': 'LimCore-routing-mirror'})
    for attempt in range(3):   # GitHub resets connections from Russia now and then
        try:
            with urllib.request.urlopen(req, timeout=120) as resp:
                return resp.read()
        except urllib.error.HTTPError as error:
            if attempt == 2 or error.code not in (429, 500, 502, 503, 504):
                raise
            time.sleep(5)
        except OSError:
            if attempt == 2:
                raise
            time.sleep(5)


def ipv6_list(name):
    try:
        text = fetch(IPV6.format(name)).decode('utf-8')
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return []
        raise
    nets = []
    for line in text.splitlines():
        line = line.split('#', 1)[0].strip()
        if line:
            net = ipaddress.ip_network(line, strict=False)
            if net.version == 6:
                nets.append(str(net))
    return nets


def add_ipv6(path, name):
    try:
        v6 = ipv6_list(name)
    except Exception as e:
        if DEV:
            raise
        print(f'  {name}: IPv6 list unavailable ({e}), copied as it is')
        return
    if not v6:
        return
    with tempfile.TemporaryDirectory() as tmp:
        src = os.path.join(tmp, 'set.json')
        subprocess.run([SING_BOX, 'rule-set', 'decompile', '--output', src, path], check=True)
        with open(src, encoding='utf-8') as f:
            data = json.load(f)
        touched = 0
        for rule in data['rules']:
            if 'ip_cidr' in rule:
                have = rule['ip_cidr']
                have = [have] if isinstance(have, str) else have   # decompile writes one item bare
                rule['ip_cidr'] = have + [c for c in v6 if c not in have]
                touched += 1
        if not touched:
            return
        with open(src, 'w', encoding='utf-8') as f:
            json.dump(data, f)
        subprocess.run([SING_BOX, 'rule-set', 'compile', '--output', path, src], check=True)
    print(f'  {name}: +{len(v6)} IPv6 networks')


for folder, repo in SOURCES.items():
    release = json.loads(fetch(f'https://api.github.com/repos/{repo}/releases/latest'))
    # The dev channel uses only the individual Google service lists.
    assets = [a for a in release['assets'] if a['name'].endswith('.srs')
              and not (DEV and folder == 'itdoginfo' and a['name'] == 'google_ai.srs')]
    if not assets:
        sys.exit(f'{repo}: no .srs in {release["tag_name"]}')
    os.makedirs(os.path.join(DIST, folder), exist_ok=True)
    for a in assets:
        if not a['name'].isascii() or not a['name'][:-4].replace('-', '').replace('_', '').isalnum():
            sys.exit(f'{repo}: unexpected rule-set name')
        data = fetch(a['browser_download_url'])
        if len(data) != a['size'] or not data.startswith(b'SRS'):
            sys.exit(f'{repo}: {a["name"]} came back damaged')
        path = os.path.join(DIST, folder, a['name'])
        with open(path, 'wb') as f:
            f.write(data)
        if folder == 'itdoginfo' and SING_BOX:
            add_ipv6(path, a['name'][:-len('.srs')])
    print(f'{folder}: {release["tag_name"]}, {len(assets)} rule-sets')
