# Node list browser checks

Import, share-link/QR and package-mode regressions (from the repository root):

```sh
node --test openwrt/tests/node-import.test.cjs openwrt/tests/node-share.test.cjs openwrt/tests/dns-policy.test.cjs
sh openwrt/tests/package-modes.sh
sh openwrt/tests/installer-update.sh
sh openwrt/tests/release-sources.sh
python3 openwrt/tests/device-rpc.py
ucode openwrt/tests/device-routes.uc
sh openwrt/tests/ucode.sh
```

The Node import and share tests run the production link parser (`links_parse.uc`) and need ucode
(`UCODE` names another interpreter).

`ucode.sh` runs `ucode/<module>/test_*.uc` beside the scripts; run it in WSL and on a router. `ucode/firewall/test_packets.sh`
(root, Linux; copy the scripts beside it) sends real packets through the generated firewall.

`device-rpc.py` executes extracted production functions in ucode with in-memory mocks.

The folder regression reproduces copying ten nodes to another folder, then two
favourites to a third: the source retains ten, the copy ten, and favourites two.
The package test executes both production installer repair blocks inside a fixture.

`limcore/qrcode.js` vendors Nayuki's QR Code generator under its retained MIT
license, compiled from the official TypeScript source:
https://github.com/nayuki/QR-Code-generator/blob/master/typescript-javascript/qrcodegen.ts
The LuCI wrapper requires `baseclass` and returns `baseclass.extend(qrcodegen)`;
LuCI validates the returned constructor and creates the module instance.
QR generation is entirely local. The share tests enforce that constructor contract.
To additionally use the actual router's LuCI Class implementation, download its public
`/luci-static/resources/luci.js` and set `LIMCORE_LUCI_SOURCE` to the saved file.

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
