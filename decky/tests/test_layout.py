"""Browser checks against a Steam UI DOM adapter, not an actual Steam Deck.

Build the preview with build-layout-preview.mjs, then:
  python decky/tests/test_layout.py /tmp/limcore-layout-preview
Requires Python Playwright and Chromium (CHROMIUM_PATH can override its path).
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


def assert_geometry(page):
    host = page.locator('.limcore-qam-tabs').bounding_box()
    panel = page.get_by_role('tabpanel')
    box = panel.bounding_box()
    assert box['height'] > 120, box
    assert box['y'] + box['height'] <= page.viewport_size['height'] - 39, box
    for tab in page.get_by_role('tab').all():
        tab_box = tab.bounding_box()
        assert tab_box['x'] >= host['x'], tab_box
        assert tab_box['x'] + tab_box['width'] <= host['x'] + host['width'] + 1, tab_box
    assert panel.evaluate('(e) => e.scrollWidth <= e.clientWidth + 1')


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
        page.get_by_role('tab', name='Обновления').wait_for()
        for height in (800, 480):
            page.set_viewport_size({'width': 1280, 'height': height})
            for name in ('VPN', 'Приложения', 'Обновления'):
                page.get_by_role('tab', name=name, exact=True).click()
                page.wait_for_timeout(100)
                assert_geometry(page)
            panel = page.get_by_role('tabpanel')
            header_before = page.get_by_role('tablist').bounding_box()
            last_button = page.get_by_role('button', name='Обновить плагин до 1.1.1')
            last_button.scroll_into_view_if_needed()
            box, panel_box = last_button.bounding_box(), panel.bounding_box()
            assert box['y'] >= panel_box['y']
            assert box['y'] + box['height'] <= panel_box['y'] + panel_box['height'] + 1
            assert page.get_by_role('tablist').bounding_box() == header_before
            page.get_by_role('tab', name='VPN', exact=True).click()
            assert panel.evaluate('(e) => e.scrollTop') == 0
        for scenario in ('legacy', 'error'):
            page.evaluate('(scenario) => window.layoutFixture.scenario = scenario', scenario)
            page.wait_for_timeout(1300)
            for name in ('VPN', 'Приложения'):
                page.get_by_role('tab', name=name, exact=True).click()
                assert_geometry(page)
        page.evaluate('window.layoutFixture.ru = false')
        page.wait_for_timeout(1300)
        page.get_by_role('tab', name='Updates', exact=True).click()
        assert_geometry(page)
        assert not errors, errors
        browser.close()
    print('PASS: tab bounds, short viewport, scrolling, fixed header, scroll reset, long text, legacy client, English')
finally:
    server.shutdown()
