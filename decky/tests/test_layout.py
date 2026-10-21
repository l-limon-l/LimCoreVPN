"""Layout smoke checks with a DOM adapter, not Steam runtime validation.

Build using build-layout-preview.mjs, then run:
  python decky/tests/test_layout.py /tmp/limcore-layout-preview
Requires Python Playwright and Chromium (or CHROMIUM_PATH).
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
    content = page.locator('.limcore-section-content')
    assert content.bounding_box()['height'] > 80
    assert content.inner_text().strip()
    assert page.locator('#qam').evaluate('(e) => e.scrollWidth <= e.clientWidth + 1')
    assert page.locator('.limcore-sections').evaluate('(e) => getComputedStyle(e).overflowY') == 'visible'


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
        # Mount while the QAM is outside the viewport, then finish its animation.
        # Content must not acquire a zero height from its transient position.
        page.locator('#qam').evaluate("e => e.style.transform = 'translateY(900px)'")
        page.get_by_role('combobox', name='Раздел').wait_for(state='attached')
        page.locator('#qam').evaluate("e => e.style.transform = ''")
        assert_content(page)
        for height in (800, 480):
            page.set_viewport_size({'width': 1280, 'height': height})
            for section in ('vpn', 'apps', 'updates'):
                selector = page.get_by_role('combobox', name='Раздел')
                selector.select_option(section)
                assert_content(page)
            last = page.get_by_role('button', name='Обновить плагин до 1.1.1')
            last.scroll_into_view_if_needed()
            box, qam = last.bounding_box(), page.locator('#qam').bounding_box()
            assert box['y'] >= qam['y']
            assert box['y'] + box['height'] <= qam['y'] + qam['height'] + 1
            page.get_by_role('combobox', name='Раздел').select_option('vpn')
            assert_content(page)
        # Reopening a hidden QAM must preserve a usable page after polling.
        page.locator('#qam').evaluate("e => e.style.display = 'none'")
        page.wait_for_timeout(1200)
        page.locator('#qam').evaluate("e => e.style.display = ''")
        assert_content(page)
        for scenario in ('legacy', 'error'):
            page.evaluate('(s) => window.layoutFixture.scenario = s', scenario)
            page.wait_for_timeout(1300)
            for section in ('vpn', 'apps'):
                page.get_by_role('combobox', name='Раздел').select_option(section)
                assert_content(page)
        page.evaluate('window.layoutFixture.ru = false')
        page.wait_for_timeout(1300)
        page.get_by_role('combobox', name='Section').select_option('updates')
        assert_content(page)
        assert not errors, errors
        browser.close()
    print('PASS: loading transition, offscreen mount, reopen, page selection, short viewport, bottom controls, long text, legacy client, English')
finally:
    server.shutdown()
