# Third-party notices

The native Steam tab shell in `src/SectionNavigation.tsx` and tab styles in
`src/tabStyles.ts` are adapted from **Decky LSFG-VK** by Kurt Himebauch
(JSON Derulo), licensed under BSD-3-Clause:

https://github.com/xXJSONDeruloXx/decky-lsfg-vk/tree/e744826869cdf8711373a9a655e423fd8e79e654

Adapted files: `src/components/Content.tsx` (QAM tab wrapper, icon titles and
content-focus handling) and `src/styles.ts`.

LimCore adaptations include its three sections, accessible icon labels,
additional footer spacing, long-text wrapping and reduced-motion support.
Steam provides the tab controls, controller navigation and transitions via
`@decky/ui`; LSFG-VK's VPN-unrelated features and assets are not included.

The upstream license and bundled notices are reproduced in
`licenses/decky-lsfg-vk.LICENSE` and included in the plugin ZIP.
