// Test dependencies stay outside the plugin and its lockfile:
// npm install --prefix /tmp/limcore-layout-deps --no-package-lock react@19.1.1 react-dom@19.1.1 esbuild@0.25.12
// node decky/tests/build-layout-preview.mjs /tmp/limcore-layout-deps /tmp/limcore-layout-preview
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { dirname, resolve } from "node:path";
import { mkdirSync, writeFileSync } from "node:fs";

const here = dirname(fileURLToPath(import.meta.url));
const require = createRequire(resolve(process.argv[2], "package.json"));
const out = resolve(process.argv[3]);
mkdirSync(out, { recursive: true });
await require("esbuild").build({
  entryPoints: [resolve(here, "layout-preview.tsx")], outfile: resolve(out, "preview.js"),
  bundle: true, jsx: "automatic", format: "iife", platform: "browser",
  plugins: [{ name: "steam-fixture", setup(build) {
    build.onResolve({ filter: /^@decky\/ui$/ }, () => ({ path: resolve(here, "steam-ui-mock.tsx") }));
    build.onResolve({ filter: /^@decky\/api$/ }, () => ({ path: resolve(here, "api-mock.ts") }));
    build.onResolve({ filter: /^react(?:-dom)?(?:\/.*)?$/ }, (args) => ({ path: require.resolve(args.path) }));
  } }],
});
writeFileSync(resolve(out, "index.html"), `<!doctype html><meta charset="utf-8"><style>
  * { box-sizing: border-box; } body { margin: 0; background: #101822; color: #d6d9df; font: 14px Arial, sans-serif; }
  #qam { position: absolute; right: 0; top: 96px; bottom: 40px; width: 300px; overflow-y: auto; overflow-x: hidden; }
  #plugin { height: 100%; padding-top: 16px; }
  .fixture-native-tabs { display: flex; flex-direction: column; height: 100%; }
  .fixture-native-header { display: flex; align-items: center; flex: 0 0 auto; padding: 6px; gap: 4px; }
  /* Native Steam's scrolled header paints a separate backdrop pseudo-element. */
  .fixture-native-tabs .fixture-native-header.fixture-native-scrolled::before {
    content: ""; position: absolute; inset: 0; z-index: -1;
    box-shadow: 0px 4px 8px rgba(0,0,0,0.5);
    backdrop-filter: blur(100px); background: rgba(0,0,0,0.5);
  }
  .fixture-native-header [role=tablist] { flex: 1; }
  .fixture-native-header button { width: auto; }
  .fixture-native-header [aria-selected=true] { background: #476c99; }
  .fixture-native-body { flex: 1; min-height: 0; overflow: hidden; }
  .fixture-native-body > [role=tabpanel] { height: 100%; overflow-y: auto; overflow-x: hidden; }
  section { padding: 8px 16px; } h3 { font-size: 13px; color: #9eafc6; margin: 8px 0; }
  .fixture-row { margin-bottom: 14px; } .fixture-label { font-size: 14px; }
  .fixture-description { font-size: 12px; color: #b7c7da; line-height: 1.4; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .fixture-toggle { display: flex; align-items: center; justify-content: space-between; }
  button, select, input:not([type=checkbox]) { width: 100%; padding: 10px; border: 0; border-radius: 3px; background: #263b54; color: inherit; font: inherit; }
  button { cursor: pointer; } button:disabled { opacity: .55; }
  kbd { background: #cad1d9; color: #1c2736; padding: 4px; border-radius: 3px; }
</style><div id="qam"><div id="plugin"></div></div><script src="preview.js"></script>`);
console.log(out);
