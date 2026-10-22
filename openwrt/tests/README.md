# Node list browser checks

DNS policy checks (no browser required):

```sh
node --test openwrt/tests/dns-policy.test.cjs
ucode openwrt/tests/dns-policy.uc
ucode openwrt/tests/scrub.uc
sh openwrt/tests/modules.sh
```

`modules.sh` imports every module in ucode; run it on OpenWrt itself (25.12's ucode is stricter about `export function` than others).

The second command executes the production policy in the real ucode runtime.

Run from the repository root with Node.js, Playwright and Chromium available:

```sh
node --test openwrt/tests/node-list.test.cjs
```

If Playwright is not installed, keep its dependencies outside the checkout:

```sh
npm install --prefix /tmp/limcore-browser-tests playwright
NODE_PATH=/tmp/limcore-browser-tests/node_modules node --test openwrt/tests/node-list.test.cjs
```

The tests use `/usr/bin/chromium` when present, otherwise Playwright's installed Chromium. Set `CHROMIUM_PATH` to use another executable. Set `LIMCORE_TEST_SCREENSHOT` to save a screenshot of selected rows.

These checks execute the production LuCI modules in Chromium with a local fixture for UCI, map saving and RPC-backed checks. They cover the single SVG sprite and its internal references, flags independent of the theme font, safe text rendering, keyboard selection, select-all within the current folder, rerenders, bulk move/delete, reference cleanup, readonly access, pending checks and empty tables. They do not replace a final check on an OpenWrt router.
