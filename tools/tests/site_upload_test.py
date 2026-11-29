#!/usr/bin/env python3
"""End-to-end test of the site's release upload endpoint and tools/site-upload.py.

Runs the real index.php under `php -S` with a throwaway key pair; nothing reaches limcore.org.

  python3 tools/tests/site_upload_test.py
"""
import base64
import hashlib
import json
import os
import pathlib
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request

from cryptography.hazmat.primitives import serialization as ser
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

ROOT = pathlib.Path(__file__).resolve().parents[2]
FOLDER = 'xy4ag7gs4j3ifquwsiwfuwq3'
sys.path.insert(0, str(ROOT / 'tools'))


def free_port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def raw(key, kind):
    if kind == 'seed':
        return base64.b64encode(key.private_bytes(ser.Encoding.Raw, ser.PrivateFormat.Raw, ser.NoEncryption())).decode()
    return base64.b64encode(key.public_key().public_bytes(ser.Encoding.Raw, ser.PublicFormat.Raw)).decode()


def main():
    tmp = pathlib.Path(tempfile.mkdtemp(prefix='limcore-upload-'))
    pub_html = tmp / 'public_html'
    shutil.copytree(ROOT / 'site' / FOLDER, pub_html / FOLDER)
    good, bad = Ed25519PrivateKey.generate(), Ed25519PrivateKey.generate()
    (pub_html / FOLDER / 'config.php').write_text(
        "<?php return ['public_key' => '%s', 'max_chunk' => 3 * 1024 * 1024];\n" % raw(good, 'pub'))
    port = free_port()
    server = subprocess.Popen(['php', '-S', '127.0.0.1:%d' % port, '-t', str(pub_html)],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        time.sleep(0.8)
        os.environ['LIMCORE_SITE_UPLOAD_URL'] = 'http://127.0.0.1:%d/%s/' % (port, FOLDER)
        os.environ['LIMCORE_SITE_UPLOAD_KEY'] = raw(good, 'seed')
        import importlib
        up = importlib.import_module('site-upload')

        def check(ok, why):
            if not ok:
                raise SystemExit('FAIL: ' + why)

        # A 10 MB file in 3 MB chunks lands whole, byte for byte.
        blob = os.urandom(10 * 1024 * 1024 + 123)
        src = tmp / 'LimCore-x86_64.AppImage'
        src.write_bytes(blob)
        up.put(str(src), 'linux/LimCore-x86_64.AppImage')
        placed = pub_html / 'updates/linux/LimCore-x86_64.AppImage'
        check(placed.read_bytes() == blob, 'uploaded file differs')
        check(oct(placed.stat().st_mode & 0o777) == '0o644', 'uploaded file is not 0644')

        # A retried chunk that had already landed is answered with the current count.
        code, res = up.call('begin', {'path': 'retry.bin', 'size': 6, 'sha256': hashlib.sha256(b'abcdef').hexdigest()})
        uid = res['id']
        check(up.call('chunk', {'id': uid, 'offset': 0}, b'abc')[0] == 200, 'first chunk refused')
        code, res = up.call('chunk', {'id': uid, 'offset': 0}, b'abc')
        check(code == 409 and res['have'] == 3, 'duplicate chunk not reported with its offset')
        check(up.call('chunk', {'id': uid, 'offset': 3}, b'def')[0] == 200, 'second chunk refused')
        check(up.call('commit', {'id': uid})[0] == 200, 'commit refused')
        check((pub_html / 'updates/retry.bin').read_bytes() == b'abcdef', 'retried upload wrong')

        # A wrong hash discards the upload and nothing appears.
        code, res = up.call('begin', {'path': 'evil.bin', 'size': 3, 'sha256': '0' * 64})
        up.call('chunk', {'id': res['id'], 'offset': 0}, b'xyz')
        check(up.call('commit', {'id': res['id']})[0] == 422, 'sha256 mismatch accepted')
        check(not (pub_html / 'updates/evil.bin').exists(), 'mismatched file placed')

        # Paths: no traversal, no hidden files, nothing the server would execute.
        for path in ['../x.bin', 'a/../../x.bin', '.htaccess', 'shell.php', 'x.phtml', 'a.php.jpg',
                     'up/.user.ini', '/etc/passwd', 'A/x.bin']:
            check(up.call('begin', {'path': path, 'size': 1, 'sha256': '0' * 64})[0] == 400, 'path accepted: ' + path)
        check(up.call('begin', {'path': 'openwrt/install.sh', 'size': 1, 'sha256': '0' * 64})[0] == 200, 'install.sh refused')

        # Another key, a stale time or a replayed nonce are all refused.
        os.environ['LIMCORE_SITE_UPLOAD_KEY'] = raw(bad, 'seed')
        check(up.call('list')[0] == 403, 'foreign key accepted')
        os.environ['LIMCORE_SITE_UPLOAD_KEY'] = raw(good, 'seed')
        real_time = time.time
        time.time = lambda: real_time() - 3600
        check(up.call('list')[0] == 403, 'stale request accepted')
        time.time = real_time
        stamp, nonce = str(int(time.time())), 'replay-nonce-0123456789'
        msg = '\n'.join(['LCUP1', 'list', '', stamp, nonce, hashlib.sha256(b'').hexdigest()])
        headers = {'X-LC-Time': stamp, 'X-LC-Nonce': nonce,
                   'X-LC-Sig': base64.b64encode(good.sign(msg.encode())).decode()}
        url = os.environ['LIMCORE_SITE_UPLOAD_URL'] + '?a=list'
        first = urllib.request.urlopen(urllib.request.Request(url, data=b'', headers=headers, method='POST'))
        check(first.status == 200, 'signed request refused')
        try:
            urllib.request.urlopen(urllib.request.Request(url, data=b'', headers=headers, method='POST'))
            check(False, 'replayed request accepted')
        except urllib.error.HTTPError as err:
            check(err.code == 403, 'replay answered %d' % err.code)

        # GET looks like nothing; list and delete work.
        try:
            urllib.request.urlopen(os.environ['LIMCORE_SITE_UPLOAD_URL'])
            check(False, 'GET answered')
        except urllib.error.HTTPError as err:
            check(err.code == 404, 'GET answered %d' % err.code)
        code, res = up.call('list', {'prefix': 'linux'})
        check([f['path'] for f in res['files']] == ['linux/LimCore-x86_64.AppImage'], 'list wrong: %s' % res)
        check(up.call('delete', {'path': 'retry.bin'})[0] == 200, 'delete refused')
        check(not (pub_html / 'updates/retry.bin').exists(), 'deleted file still there')
        check(not any((pub_html).rglob('*.part')), 'staging inside public_html')

        # sync: update.json goes up last and files the new snapshot lacks are removed.
        snap = tmp / 'snapshot'
        (snap / 'apk').mkdir(parents=True)
        (snap / 'apk/LimCore-universal.apk').write_bytes(b'apk-2')
        (snap / 'update.json').write_text('{"versionName": "2"}')
        (pub_html / 'updates/android/apk').mkdir(parents=True)
        (pub_html / 'updates/android/apk/LimCore-arm64-v8a.apk').write_bytes(b'old split')
        (pub_html / 'updates/android-beta').mkdir()
        (pub_html / 'updates/android-beta/keep.bin').write_bytes(b'other folder')
        order = []
        real_put = up.put
        up.put = lambda local, remote: (order.append(remote), real_put(local, remote))
        up.sync(str(snap), 'android', ['update.json', 'apk/LimCore-universal.apk'])
        up.put = real_put
        check(order == ['android/apk/LimCore-universal.apk', 'android/update.json'], 'sync order: %s' % order)
        check((pub_html / 'updates/android/apk/LimCore-universal.apk').read_bytes() == b'apk-2', 'sync file wrong')
        check(not (pub_html / 'updates/android/apk/LimCore-arm64-v8a.apk').exists(), 'stale file kept')
        check((pub_html / 'updates/android-beta/keep.bin').exists(), 'sync removed another folder')
        check((pub_html / 'updates/linux/LimCore-x86_64.AppImage').exists(), 'sync touched another platform')

        # Site scope: static pages under public_html, nothing else.
        up.SCOPE = 'site'
        page = tmp / 'page.html'
        page.write_bytes(b'<!doctype html>changelog')
        up.put(str(page), 'changelog/index.html')
        check((pub_html / 'changelog/index.html').read_bytes() == b'<!doctype html>changelog', 'site page not placed')
        check(not (pub_html / 'updates/changelog/index.html').exists(), 'site page went into updates/')
        for path in ['updates/android/update.json', 'stats/index.html', 'stats/app/x.js', 'reviews/api.php',
                     'reviews/app/config.php', 'reviews/admin.html', '.htaccess', 'assets/.htaccess', 'index.php',
                     FOLDER + '/index.php', FOLDER + '/config.php', FOLDER + '/x.html', 'ping/index.php',
                     'assets/x.php', 'docs/a.php.html', 'assets/../stats/x.html', 'changelog/x.phtml',
                     'assets/x.sh', 'unknown/index.html', 'CHANGELOG.md', 'assets/a/b/c/d/e/f.css']:
            check(up.call('begin', {'path': path, 'size': 1, 'sha256': '0' * 64})[0] == 400, 'site path accepted: ' + path)
        for path in ['index.html', '404.html', 'reviews/index.html', 'assets/changelog.css', 'en/changelog/index.html',
                     'docs/headers/en/index.html', 'assets/limcore-film.mp4', 'vpn/index.html', 'vpn/en/index.html',
                     'tapmirror/en/index.html', 'assets/projects/tapmirror/icon.png']:
            check(up.call('begin', {'path': path, 'size': 1, 'sha256': '0' * 64})[0] == 200, 'site path refused: ' + path)
        # An upload is committed only in the scope it began in.
        code, res = up.call('begin', {'path': 'assets/x.css', 'size': 1, 'sha256': hashlib.sha256(b'x').hexdigest()})
        up.call('chunk', {'id': res['id'], 'offset': 0}, b'x')
        up.SCOPE = 'updates'
        check(up.call('commit', {'id': res['id']})[0] == 400, 'site upload committed in updates scope')
        up.SCOPE = 'site'
        check(up.call('commit', {'id': res['id']})[0] == 200, 'site upload not committed in its scope')
        # The site listing shows pages only, with hashes; updates/ and the endpoint stay out of it.
        (pub_html / 'stats').mkdir()
        (pub_html / 'stats/index.html').write_bytes(b'panel')
        code, res = up.call('list', {'hash': '1'})
        listed = {f['path']: f.get('sha256') for f in res['files']}
        check(set(listed) == {'changelog/index.html', 'assets/x.css'}, 'site list wrong: %s' % sorted(listed))
        check(listed['assets/x.css'] == hashlib.sha256(b'x').hexdigest(), 'site list hash wrong')
        # deploy-site: only allowed files, assets before pages, nothing when nothing changed.
        site = tmp / 'site'
        for rel, data in {'index.html': b'home', 'assets/x.css': b'x', 'assets/new.js': b'js', 'README.md': b'readme',
                          'stats/index.html': b'no', FOLDER + '/index.php': b'<?php', 'changelog/index.html': b'v2'}.items():
            (site / rel).parent.mkdir(parents=True, exist_ok=True)
            (site / rel).write_bytes(data)
        order = []
        up.put = lambda local, remote: (order.append(remote), real_put(local, remote))
        up.deploy_site(str(site))
        check(order == ['assets/new.js', 'changelog/index.html', 'index.html'], 'deploy order: %s' % order)
        check((pub_html / 'stats/index.html').read_bytes() == b'panel', 'deploy touched stats/')
        order.clear()
        up.deploy_site(str(site))
        check(order == [], 'unchanged files uploaded again: %s' % order)
        up.put = real_put
        up.SCOPE = 'updates'
        print('PASS: chunked upload, retries, hash check, path rules, signatures, replay, list, delete, sync and site pages')
    finally:
        server.terminate()
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == '__main__':
    main()
