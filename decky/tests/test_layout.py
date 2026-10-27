"""Native tab SHELL checks using a DOM adapter, not Steam runtime validation.

Build using build-layout-preview.mjs, then run:
  python decky/tests/test_layout.py /tmp/limcore-layout-preview
Requires Python Playwright and Chromium (or CHROMIUM_PATH).
The adapter cannot verify Steam's L1/R1 handling, gamepad focus or animations.
"""
import os
import sys
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from playwright.sync_api import sync_playwright


class QuietHandler(SimpleHTTPRequestHandler):
    def log_message(self, *_):
        pass


def assert_content(page):
    panel = page.get_by_role('tabpanel')
    assert panel.bounding_box()['height'] > 120
    assert panel.inner_text().strip()
    assert panel.evaluate('(e) => e.scrollWidth <= e.clientWidth + 1')
    host = page.locator('.limcore-native-tabs').bounding_box()
    for tab in page.get_by_role('tab').all():
        box = tab.bounding_box()
        assert host['x'] <= box['x']
        assert box['x'] + box['width'] <= host['x'] + host['width'] + 1
        assert tab.locator('svg').count() == 1
        assert tab.locator('.limcore-native-tab-label').bounding_box()['width'] == 1


server = ThreadingHTTPServer(('127.0.0.1', 0), partial(QuietHandler, directory=sys.argv[1]))
Thread(target=server.serve_forever, daemon=True).start()
try:
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(
            executable_path=os.environ.get('CHROMIUM_PATH', '/usr/bin/chromium'),
            headless=True, args=['--no-sandbox'])
        page = browser.new_page(viewport={'width': 1280, 'height': 800})
        errors = []
        page.on('pageerror', lambda error: errors.append(str(error)))
        page.goto(f'http://127.0.0.1:{server.server_port}/')
        page.locator('#qam').evaluate("e => e.style.transform = 'translateY(900px)'")
        page.get_by_role('tab', name='VPN', exact=True).wait_for(state='attached')
        page.locator('#qam').evaluate("e => e.style.transform = ''")
        assert_content(page)
        # The mask belongs to the fixed viewport, never an animated tab. Moving
        # a tab layer must not change either its own mask or the viewport's mask.
        masks = page.evaluate("""() => {
            const viewport = document.querySelector('.fixture-native-body');
            const panel = document.querySelector('[role=tabpanel]');
            const before = getComputedStyle(viewport).maskImage;
            panel.style.transform = 'translate(100px, 200px)';
            const during = getComputedStyle(viewport).maskImage;
            const panelMask = getComputedStyle(panel).maskImage;
            panel.style.transform = '';
            return {before, during, panelMask};
        }""")
        assert masks['before'] != 'none', masks
        assert masks['before'] == masks['during'], masks
        assert masks['panelMask'] == 'none', masks
        # Check the real failure mode: native shadow is on ::before, not the
        # header element. An equivalent Steam header outside LimCore stays intact.
        native_backdrop = page.evaluate('''() => {
            const root = document.createElement('div');
            root.className = 'fixture-native-tabs';
            const header = document.createElement('div');
            header.className = 'fixture-native-header fixture-native-scrolled';
            root.append(header); document.body.append(root);
            const content = getComputedStyle(header, '::before').content;
            root.remove(); return content;
        }''')
        assert native_backdrop not in ('none', 'normal'), native_backdrop
        for height in (800, 480):
            page.set_viewport_size({'width': 1280, 'height': height})
            for index in range(3):
                page.get_by_role('tab').nth(index).click()
                assert_content(page)
                header_element = page.locator('.fixture-native-header')
                header_element.evaluate("e => e.classList.add('fixture-native-scrolled')")
                assert header_element.evaluate("e => getComputedStyle(e, '::before').content") == 'none'
                assert header_element.evaluate("e => getComputedStyle(e, '::before').display") == 'none'
            panel = page.get_by_role('tabpanel')
            header = page.get_by_role('tablist').bounding_box()
            panel.evaluate('(e) => e.scrollTop = e.scrollHeight')
            last = page.get_by_role('button', name='Установить / обновить службу')
            box = last.bounding_box()
            assert box['y'] >= panel.bounding_box()['y'], box
            assert box['y'] + box['height'] <= height - 40, box
            assert page.get_by_role('tablist').bounding_box() == header
            last.focus()
            assert 'content-focused' in page.locator('.limcore-native-tabs').get_attribute('class')
            page.get_by_role('tab', name='VPN', exact=True).click()
            assert 'content-focused' not in page.locator('.limcore-native-tabs').get_attribute('class')
        page.locator('#qam').evaluate("e => e.style.display = 'none'")
        page.wait_for_timeout(1200)
        page.locator('#qam').evaluate("e => e.style.display = ''")
        assert_content(page)
        for scenario in ('legacy', 'error'):
            page.evaluate('(s) => window.layoutFixture.scenario = s', scenario)
            page.wait_for_timeout(1300)
            for index in (0, 1):
                page.get_by_role('tab').nth(index).click()
                assert_content(page)
        page.evaluate('window.layoutFixture.ru = false')
        page.wait_for_timeout(1300)
        page.get_by_role('tab', name='VPN service', exact=True).click()
        assert_content(page)
        page.emulate_media(reduced_motion='reduce')
        assert page.get_by_role('tabpanel').evaluate('(e) => getComputedStyle(e).animationName') == 'none'
        page.set_viewport_size({'width': 1280, 'height': 800})
        page.get_by_role('tab', name='VPN', exact=True).click()
        page.screenshot(path=sys.argv[1] + '/tabs.png')
        assert not errors, errors
        browser.close()
    print('PASS: scoped native backdrop removal, native tab shell, offscreen mount, reopen, icon bounds, footer clearance, fixed header, focus styles, long text, legacy client, English, reduced motion')
finally:
    server.shutdown()
