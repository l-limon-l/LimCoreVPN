#!/usr/bin/env python3
"""Copies the third-party rule-sets the OpenWrt app uses into dist/ for limcore.org/updates/routing/:
itdoginfo's allow-domains (dist/itdoginfo/<name>.srs) and 1andrevich's Re:filter
(dist/refilter/<name>.srs), byte for byte from their latest releases. Run by build.sh."""
import json
import os
import sys
import urllib.request

DIST = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'dist')
SOURCES = {'itdoginfo': 'itdoginfo/allow-domains', 'refilter': '1andrevich/Re-filter-lists'}


def fetch(url):
    req = urllib.request.Request(url, headers={'User-Agent': 'LimCore-routing-mirror'})
    with urllib.request.urlopen(req, timeout=120) as resp:
        return resp.read()


for folder, repo in SOURCES.items():
    release = json.loads(fetch(f'https://api.github.com/repos/{repo}/releases/latest'))
    assets = [a for a in release['assets'] if a['name'].endswith('.srs')]
    if not assets:
        sys.exit(f'{repo}: no .srs in {release["tag_name"]}')
    os.makedirs(os.path.join(DIST, folder), exist_ok=True)
    for a in assets:
        data = fetch(a['browser_download_url'])
        if len(data) != a['size'] or not data.startswith(b'SRS'):
            sys.exit(f'{repo}: {a["name"]} came back damaged')
        with open(os.path.join(DIST, folder, a['name']), 'wb') as f:
            f.write(data)
    print(f'{folder}: {release["tag_name"]}, {len(assets)} rule-sets')
