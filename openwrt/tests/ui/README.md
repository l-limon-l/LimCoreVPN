# LimCore LuCI browser regression

This optional suite runs installed Chrome headlessly with a fresh browser context for each test. It loads the current LimCore views, theme CSS, `menu-limcore.js` and the real LuCI form, tab, RPC and validation libraries. The theme script is important because it handles the first click on a tab, replaces selects and moves field descriptions.

The harness intercepts HTTP requests using Playwright. A synthetic LuCI page provides the header, menu, footer and environment normally rendered by ucode. The router behind `luci.invalid` is an in-memory fixture with example servers, clients, service state and a limited RPC implementation. No router, credentials or running HTTP server are needed. This suite checks the browser UI and outgoing operations. It does not check the installed router package, network connectivity or an actual VPN restart.

## Run from the repository root

Use Node.js 20 or newer, Google Chrome, a local copy of `playwright-core` and static files from OpenWrt. Extract `luci-base`, `luci-app-firewall` (including `tools/firewall.js`) and `luci-theme-bootstrap` into the same directory. Keep the complete `www/luci-static` directory, including `resources` and `bootstrap`. Keep external files outside version control.

By default the runner looks in `.build-env/wrt-check/lab/www/luci-static/resources` and resolves `playwright-core` from the project or `.build-env/wrt-check/node_modules`. No project-wide installation is required.

```sh
node --test openwrt/tests/ui/regression.cjs openwrt/tests/ui/startup.cjs
```

For external paths or a separate throwaway Playwright installation, for example on PowerShell, use

```powershell
npm install --prefix .build-env/wrt-check --no-save playwright-core@1.66.1
$env:LIMCORE_LUCI_RESOURCES = 'D:\lab\www\luci-static\resources'
$env:LIMCORE_PLAYWRIGHT_CORE = '.build-env/wrt-check/node_modules/playwright-core'
node --test openwrt/tests/ui/regression.cjs openwrt/tests/ui/startup.cjs
```

To run the interaction checks on tabs only, use

```sh
node --test --test-name-pattern='subscription depends|collapsed routing|custom DNS' openwrt/tests/ui/regression.cjs
```

Set `LIMCORE_UI_SHOTS=1` to capture viewport PNGs in `.build-env/wrt-check/regression/`. These files contain only fixture data. The tests use measurements and interaction assertions, so new screenshots are never required as baselines.

## Coverage

- Entry through Bootstrap and the bundled theme, timeouts and permission errors, safe recovery, and absence of legacy submenus while the view script is still loading.
- A 1,974-node package, split reads during initial load and Save, changes between pages, truncated replies and editing the last manual node. The server-side byte and session checks are in `tests/rpc/test_config_page.uc`.
- Six subscriptions, 101 provider nodes and 27 manual nodes on both themes. Bootstrap uses a simulated Russian FriendlyWrt navigation menu with real LuCI scripts and styles. Checks include the active group, timeouts, supported proxy modes, pending changes, folder and URL fields, and wrapping rule names.
- Settings, logs and About use the compact maintenance RPC. The classic overview shows cached versions automatically and links to About for manual checks.
- Desktop through mobile sizes, including the 1024 px LuCI sidebar breakpoint, landscape, portrait and 320 px layouts. The runner checks the document, panel, forms and list areas for unexpected horizontal overflow, rejects duplicate headings and verifies that Save & Apply can be reached by scrolling.
- Real theme navigation, checkbox label clicks, first-click tab switches with and without reduced motion, nested DNS panels, saved display preferences and older settings links.
- Server search and expansion, keyboard input, the selected server name and latency, the blank setup screen, per-device VPN choices and diagnostic report actions.
- Document scrolling in the classic server list and proxy rules. The desktop layout retains separate scrolling panels.
- Ping and speed checks from folder and subscription headers, including one server, collapsed groups and filtered searches in both layouts.
- Server order within each folder and subscription, saved sorting preferences, fresh and cached measurements, missing results, and restoring the original order.
- Mock service action order, live server selection and LuCI writes after folding edited fields. The fixture does not implement full UCI transactions or applying configuration.
- Sticky heading coverage while scrolling a long URLTest pool with the navigation expanded. The test checks hit targets across the full top edge of the panel.
- Failed ping requests and stopped speed checks, including cleanup of pending results and the availability of controls after cancellation.
- Russian app labels use the repository's PO file. The fixture supplies a Russian refresh indicator in the router header. Other stock LuCI messages without an app translation keep their original wording. The English empty state runs in the light theme.
