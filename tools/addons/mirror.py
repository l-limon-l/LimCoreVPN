#!/usr/bin/env python3
"""Copies the latest upstream release of the OpenWrt add-ons LimCore installs on demand onto
limcore.org/updates/addons/<name>/ (formerly the GitHub repo l-limon-l/limcore-packages).

Files are copied byte for byte, so upstream signatures stay valid, under the version-free names the
router asks for (<name>_<arch>.apk|ipk). updates/addons/versions.json says which upstream version
each folder holds; the router's "installed / available" check reads it. Run by hand when an add-on
should be updated; needs LIMCORE_SITE_UPLOAD_KEY (see site/README.md).

    python tools/addons/mirror.py [zapret2|byedpi]
"""
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.request

# name: (upstream packaging repo, version-free name)
SOURCES = {
    'zapret2': ('1andrevich/zapret2-openwrt', lambda f: f),
    'byedpi': ('1andrevich/ByeDPI-OpenWrt', lambda f: re.sub(r'^byedpi_[^_]+_', 'byedpi_', f)),
}
UPLOAD = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'site-upload.py')


def fetch(url):
    req = urllib.request.Request(url, headers={'User-Agent': 'LimCore-addons-mirror'})
    with urllib.request.urlopen(req, timeout=120) as resp:
        return resp.read()


def upload(*args):
    subprocess.run([sys.executable, UPLOAD, *args], check=True)


def main(names):
    if not os.environ.get('LIMCORE_SITE_UPLOAD_KEY'):
        sys.exit('LIMCORE_SITE_UPLOAD_KEY is not set')
    try:
        versions = json.loads(fetch('https://limcore.org/updates/addons/versions.json'))
    except Exception:
        versions = {}
    with tempfile.TemporaryDirectory() as work:
        for name in names or SOURCES:
            repo, rename = SOURCES[name]
            release = json.loads(fetch(f'https://api.github.com/repos/{repo}/releases/latest'))
            folder = os.path.join(work, name)
            os.makedirs(folder)
            for asset in release['assets']:
                with open(os.path.join(folder, rename(asset['name'])), 'wb') as f:
                    f.write(fetch(asset['browser_download_url']))
            files = sorted(os.listdir(folder))
            if not files:
                sys.exit(f"{name}: upstream release {release['tag_name']} has no files")
            upload('sync', folder, f'addons/{name}', *files)
            versions[name] = release['tag_name']
            print(f"{name}: {release['tag_name']} ({len(files)} files)")
        path = os.path.join(work, 'versions.json')
        with open(path, 'w', encoding='utf-8', newline='\n') as f:
            json.dump(versions, f, indent=2, sort_keys=True)
            f.write('\n')
        upload('put', path, 'addons/versions.json')


if __name__ == '__main__':
    main(sys.argv[1:])
