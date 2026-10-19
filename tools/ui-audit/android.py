#!/usr/bin/env python3
"""Walk the real Android UI on a disposable rooted emulator; keep screenshots and an action report."""
import hashlib
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

APK, OUT = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
OUT.mkdir(parents=True, exist_ok=True)
REPORT = []
PACKAGE = 'com.limcore.vpn'
COUNT = 0

def adb(*args, timeout=90, check=True, data=None, binary=False):
    p = subprocess.run(['adb', *map(str, args)], input=data, capture_output=True, text=not binary, timeout=timeout)
    if check and p.returncode:
        raise RuntimeError(f'adb {args}: {p.stdout} {p.stderr}')
    return p.stdout

def note(text):
    REPORT.append(text)
    (OUT / 'report.txt').write_text('\n'.join(REPORT) + '\n')
    print(text, flush=True)

def tree():
    for _ in range(3):
        adb('shell', 'uiautomator', 'dump', '/sdcard/limcore-audit.xml', check=False)
        text = adb('exec-out', 'cat', '/sdcard/limcore-audit.xml', check=False)
        try:
            return ET.fromstring(text[text.index('<?xml'):])
        except (ValueError, ET.ParseError):
            time.sleep(1)
    raise RuntimeError('Cannot read the accessibility tree')

def bounds(n):
    return list(map(int, re.findall(r'\d+', n.get('bounds', ''))))

def tap(n):
    x1, y1, x2, y2 = bounds(n)
    assert x2 > x1 and y2 > y1, ET.tostring(n)
    adb('shell', 'input', 'tap', (x1 + x2) // 2, (y1 + y2) // 2)
    time.sleep(.45)

def swipe(up=True):
    adb('shell', 'input', 'swipe', 540, 1550 if up else 450, 540, 450 if up else 1550, 180)
    time.sleep(.35)

def back():
    adb('shell', 'input', 'keyevent', 'KEYCODE_BACK')
    time.sleep(.5)

def screenshot(name, xml=None):
    global COUNT
    COUNT += 1
    stem = f'{COUNT:03d}-{name}'
    (OUT / f'{stem}.png').write_bytes(adb('exec-out', 'screencap', '-p', binary=True))
    (OUT / f'{stem}.xml').write_bytes(ET.tostring(xml if xml is not None else tree(), encoding='utf-8'))

def find(labels, root=None, actionable=False):
    if isinstance(labels, str):
        labels = [labels]
    root = root if root is not None else tree()
    parents = {child: parent for parent in root.iter() for child in parent}
    for n in root.iter('node'):
        if n.get('text') in labels or n.get('content-desc') in labels:
            b = bounds(n)
            if len(b) == 4 and b[2] > b[0] and b[3] > b[1]:
                if actionable:
                    current = n
                    while current is not None and current.get('clickable') != 'true':
                        current = parents.get(current)
                    if current is None or current.get('enabled') != 'true':
                        continue
                return n
    return None

def click_label(labels, scroll=0):
    for _ in range(scroll + 1):
        node = find(labels, actionable=True)
        if node is not None:
            tap(node)
            return
        swipe()
    raise AssertionError(f'Missing UI item: {labels}')

def is_switch(node):
    # Compose release builds expose custom switch roles as checkable android.view.View.
    # Radio rows use the whole card width; a switch has a square 48 dp touch target.
    rect = bounds(node)
    return (node.get('checkable') == 'true' and node.get('enabled') == 'true'
            and len(rect) == 4 and 100 <= rect[3] - rect[1] <= 1.2 * (rect[2] - rect[0])
            and rect[2] - rect[0] < 300 and rect[3] < 1800)

def switch_key(node, root):
    parents = {child: parent for parent in root.iter() for child in parent}
    current = parents.get(node)
    while current is not None:
        labels = [n.get('text') for n in current.iter('node') if n.get('text')]
        if labels:
            return labels[0]
        current = parents.get(current)
    raise AssertionError('Cannot identify the switch row')

def locate_switch(key):
    root = tree()
    return next((n for n in root.iter('node') if is_switch(n) and switch_key(n, root) == key), None)

def page(name, test_controls=True):
    seen = set()
    for page_index in range(16):
        root = tree()
        signature = ET.tostring(root)
        if signature in seen:
            break
        seen.add(signature)
        screenshot(f'{name}-{page_index}', root)
        if test_controls:
            keys = [switch_key(n, root) for n in root.iter('node') if is_switch(n)]
            for key in keys:
                current = locate_switch(key)
                if current is None:
                    continue
                original = current.get('checked')
                tap(current)
                after = locate_switch(key)
                assert after is not None and after.get('checked') != original, f'{name}: switch did not toggle: {key}'
                screenshot(f'{name}-switch-on')
                tap(after)
                restored = locate_switch(key)
                assert restored is not None and restored.get('checked') == original, f'{name}: switch did not restore: {key}'
                note(f'PASS {name}: switch toggles and restores: {key}')
        previous = ET.tostring(tree())
        swipe()
        if ET.tostring(tree()) == previous:
            break
    else:
        raise AssertionError(f'{name}: scroll did not reach the bottom')
    note(f'PASS {name}: opens, renders and scrolls')

def seed():
    # adbd closes its transport while restarting as root; some versions return exit 1.
    adb('root', check=False)
    adb('wait-for-device')
    for attempt in range(5):
        if adb('shell', 'id', '-u', check=False).strip() == '0':
            break
        adb('root', check=False)
        time.sleep(2)
        adb('wait-for-device')
    else:
        raise AssertionError('The disposable emulator must allow root for seeding test data')
    adb('shell', 'am', 'force-stop', PACKAGE)
    data = {'subscriptions': [{'id':'ui-sub','name':'UI test subscription','url':'http://127.0.0.1:9/ui','autoUpdate':False}], 'profiles':[], 'selectedProfileId':'ui-0'}
    for i in range(3):
        p = {'id':f'ui-{i}', 'name':['DE — UI test','NL — Second server','Manual test server'][i], 'outbound':{'protocol':'VLESS','address':'127.0.0.1','port':9,'credential':'11111111-1111-4111-8111-111111111111'}}
        if i < 2:
            p['subscriptionId'] = 'ui-sub'
        data['profiles'].append(p)
    fixture = OUT / 'profiles.json'
    fixture.write_text(json.dumps(data))
    adb('push', fixture, '/data/local/tmp/limcore-audit-profiles.json')
    prefs = OUT / 'settings.xml'
    prefs.write_text('<?xml version="1.0" encoding="utf-8"?><map><string name="language">ENGLISH</string><string name="theme">DARK</string><boolean name="sub_auto_update" value="false"/><boolean name="sub_update_on_start" value="false"/><boolean name="connect_on_open" value="false"/><boolean name="ping_on_open" value="false"/></map>')
    adb('push', prefs, '/data/local/tmp/limcore-audit-settings.xml')
    uid = adb('shell', 'stat', '-c', '%u', f'/data/user/0/{PACKAGE}').strip()
    assert uid.isdigit(), uid
    adb('shell', 'mkdir', '-p', f'/data/user/0/{PACKAGE}/files', f'/data/user/0/{PACKAGE}/shared_prefs')
    adb('shell', 'cp', '/data/local/tmp/limcore-audit-profiles.json', f'/data/user/0/{PACKAGE}/files/profiles.json')
    adb('shell', 'cp', '/data/local/tmp/limcore-audit-settings.xml', f'/data/user/0/{PACKAGE}/shared_prefs/settings.xml')
    adb('shell', 'chown', '-R', f'{uid}:{uid}', f'/data/user/0/{PACKAGE}/files', f'/data/user/0/{PACKAGE}/shared_prefs')
    adb('shell', 'restorecon', '-RF', f'/data/user/0/{PACKAGE}')
    adb('shell', 'am', 'start', '-n', f'{PACKAGE}/.MainActivity')
    time.sleep(5)
    # ATD's launcher can show its own ANR after first boot; dismiss that system dialog.
    # Do not dismiss LimCore errors: they must fail the audit.
    for _ in range(3):
        root = tree()
        launcher = find(["Quickstep isn't responding", "Launcher isn't responding"], root)
        if launcher is None:
            break
        close = find('Close app', root)
        assert close is not None, 'Cannot dismiss the emulator launcher ANR'
        tap(close)
        adb('shell', 'am', 'start', '-n', f'{PACKAGE}/.MainActivity')
        time.sleep(3)

try:
    adb('install', '-r', '-g', APK, timeout=180)
    adb('shell', 'wm', 'size', '1080x1920')
    adb('shell', 'wm', 'density', '420')
    for key in ['window_animation_scale', 'transition_animation_scale', 'animator_duration_scale']:
        adb('shell', 'settings', 'put', 'global', key, '0')
    seed()
    screenshot('home')
    click_label('Settings')
    page('settings')
    routes = ['Language','Colors','Interface settings','Meme settings','Routing','Per-app proxy','Inbounds','VPN settings','Subscriptions','Ping','Statistics','Logs','Reset','FAQ','URL schemes','About']
    for route in routes:
        # Return the root settings list to its beginning before looking for another route.
        for _ in range(8):
            swipe(False)
        click_label(route, scroll=12)
        name = re.sub(r'[^a-z0-9]+','-',route.lower())
        page(name)
        back()
    back()
    click_label('Add')
    screenshot('add-menu')
    back()
    # Large system text: verify the primary settings and meme page at the same phone width.
    adb('shell', 'settings', 'put', 'system', 'font_scale', '1.3')
    adb('shell', 'am', 'force-stop', PACKAGE)
    adb('shell', 'am', 'start', '-n', f'{PACKAGE}/.MainActivity')
    time.sleep(2)
    click_label('Settings')
    page('settings-large-text')
    for _ in range(8):
        swipe(False)
    click_label('Meme settings', scroll=12)
    page('meme-large-text')
    crashes = adb('logcat', '-b', 'crash', '-d')
    (OUT / 'crashes.txt').write_text(crashes)
    assert 'Process: com.limcore.vpn' not in crashes, 'App crashed during UI audit'
    note(f'PASS: {len(routes)} settings routes, switch interactions, scrolling, menus and large text; {COUNT} screenshots; APK sha256 {hashlib.sha256(APK.read_bytes()).hexdigest()}')
except Exception as exc:
    note(f'FAIL: {exc}')
    try:
        screenshot('failure')
        (OUT / 'crashes.txt').write_text(adb('logcat','-b','crash','-d',check=False))
    except Exception:
        pass
    raise
