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
        page.get_by_role('tab', name='VPN', exact=True).wait_for(state='attached')
        page.locator('#qam').evaluate("e => e.style.transform = ''")
        assert_content(page)
        for height in (800, 480):
            page.set_viewport_size({'width': 1280, 'height': height})
            for section in ('vpn', 'apps', 'updates'):
                page.get_by_role('tab').nth(('vpn', 'apps', 'updates').index(section)).click()
                assert_content(page)
            last = page.get_by_role('button', name='Обновить плагин до 1.1.1')
            last.scroll_into_view_if_needed()
            box, qam = last.bounding_box(), page.locator('#qam').bounding_box()
            assert box['y'] >= qam['y']
            assert box['y'] + box['height'] <= qam['y'] + qam['height'] + 1
            # Switch from a focused bottom control, without clicking the header.
            last.focus()
            last.evaluate("e => e.dispatchEvent(new CustomEvent('fixture-gamepad', {bubbles:true, cancelable:true, detail:{button:6, source:0}}))")
            page.wait_for_function("document.querySelector('[role=tab][aria-selected=true]').getAttribute('aria-label') === 'VPN'")
            assert page.locator('[role=tab]:focus').get_attribute('aria-label') == 'VPN'
            header = page.get_by_role('tablist').bounding_box()
            assert header['y'] >= page.locator('#qam').bounding_box()['y']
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
                page.get_by_role('tab').nth(('vpn', 'apps', 'updates').index(section)).click()
                assert_content(page)
        page.evaluate('window.layoutFixture.ru = false')
        page.wait_for_timeout(1300)
        page.get_by_role('tab', name='Updates', exact=True).click()
        assert_content(page)
        # Real component handler, synthetic Steam event. Test both bumpers,
        # wraparound, repeat suppression, unrelated buttons and event scope.
        def bumper(button, repeat=False, target='.limcore-section-content'):
            return page.locator(target).evaluate("""(e, detail) => {
                const event = new CustomEvent('fixture-gamepad', {bubbles:true, cancelable:true, detail});
                e.dispatchEvent(event);
                return event.defaultPrevented;
            }""", {'button': button, 'is_repeat': repeat, 'source': 0})

        def selected(name):
            page.wait_for_function("name => document.querySelector('[role=tab][aria-selected=true]').getAttribute('aria-label') === name", arg=name)

        assert bumper(6)
        selected('VPN')
        assert bumper(5)
        selected('Updates')
        assert bumper(5)
        selected('Apps')
        assert bumper(6, repeat=True)
        selected('Apps')
        assert not bumper(1)
        selected('Apps')
        assert not bumper(6, target='body')
        selected('Apps')
        assert page.locator('[role=tab]:focus').get_attribute('aria-label') == 'Apps'
        page.get_by_role('tab', name='Apps', exact=True).press('ArrowRight')
        selected('Updates')
        page.get_by_role('tab', name='VPN', exact=True).dispatch_event('fixture-activate')
        selected('VPN')
        assert_content(page)
        for tab in page.get_by_role('tab').all():
            assert tab.inner_text() == '', 'Tabs must be icon-only'
            assert tab.locator('svg').count() == 1
        page.screenshot(path=sys.argv[1] + '/tabs.png')
        assert not errors, errors
        browser.close()
    print('PASS: loading transition, offscreen mount, reopen, icon tabs, L1/R1, wraparound, focus, event scope, short viewport, bottom controls, long text, legacy client, English')
finally:
    server.shutdown()
