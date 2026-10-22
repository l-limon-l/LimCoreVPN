// Adapted from Decky LSFG-VK src/styles.ts (BSD-3-Clause).
// Copyright (c) 2025, Kurt Himebauch (JSON Derulo).
import { gamepadTabbedPageClasses } from "@decky/ui";

export const tabStyles = `
  /* The header shows the QAM's own background: LSFG-VK's flat #0D141C drew a dark band across
     the Quick Access menu's gradient. Content scrolling under it is masked off instead
     (SectionNavigation measures where the header ends). */
  .limcore-native-tabs > div > div:first-child,
  .limcore-native-tabs .${gamepadTabbedPageClasses?.TabHeaderRowWrapper} {
    background: transparent !important;
    box-shadow: none !important;
    backdrop-filter: none !important;
  }
  .limcore-native-tabs .${gamepadTabbedPageClasses?.TabContentsScroll} {
    -webkit-mask-image: linear-gradient(to bottom, transparent var(--limcore-header-bottom, 0px),
      #000 calc(var(--limcore-header-bottom, 0px) + 8px));
    mask-image: linear-gradient(to bottom, transparent var(--limcore-header-bottom, 0px),
      #000 calc(var(--limcore-header-bottom, 0px) + 8px));
  }
  /* Steam adds a blurred black ::before when the header is pinned/scrolled.
     Removing the element's own shadow does not remove this separate layer. */
  .limcore-native-tabs .${gamepadTabbedPageClasses?.TabHeaderRowWrapper}::before,
  .limcore-native-tabs > div > div:first-child::before {
    content: none !important;
    display: none !important;
  }
  .limcore-native-tabs [role="tabpanel"] {
    padding-left: 8px !important;
    padding-right: 8px !important;
  }
  .limcore-native-tabs .limcore-native-tab-content {
    /* Extra footer room for both the launcher and in-game controller hints. */
    padding-bottom: 128px;
  }
  .limcore-native-tabs [role="tablist"] {
    display: flex;
    flex-wrap: nowrap;
    justify-content: center;
  }
  .limcore-native-tabs .${gamepadTabbedPageClasses?.TabsRowScroll} {
    overflow: hidden !important;
    scroll-behavior: auto !important;
  }
  /* Steam cross-fades and slides the old and new tab: in the narrow menu both showed at once
     (doubled titles and numbers) or neither did (an empty panel). The new tab just appears. */
  .limcore-native-tabs .${gamepadTabbedPageClasses?.ContentTransition},
  .limcore-native-tabs .${gamepadTabbedPageClasses?.ContentTransition} > *,
  .limcore-native-tabs .${gamepadTabbedPageClasses?.Enter},
  .limcore-native-tabs .${gamepadTabbedPageClasses?.EnterActive} {
    animation: none !important;
    transition: none !important;
    opacity: 1 !important;
    transform: none !important;
  }
  .limcore-native-tabs .${gamepadTabbedPageClasses?.Exit},
  .limcore-native-tabs .${gamepadTabbedPageClasses?.ExitActive} {
    display: none !important;
  }
  .limcore-native-tabs [role="tab"] {
    flex: 0 1 auto;
    min-width: 0;
    box-sizing: border-box;
    /* Four tabs and the L1/R1 glyphs must fit 300px: an overflowing row scrolled sideways on
       every switch, pushing L1 and the first icon out of view. */
    padding-left: 2px !important;
    padding-right: 2px !important;
    margin-left: 0 !important;
    margin-right: 0 !important;
    display: flex !important;
    align-items: center;
    justify-content: center;
  }
  .limcore-native-tabs [role="tab"] svg {
    display: block;
    margin: 0;
    width: 18px;
    height: 18px;
  }
  /* Give the native title capsule room around the SVG, not just its text baseline. */
  .limcore-native-tab-icon {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    box-sizing: border-box;
    min-width: 28px;
    min-height: 28px;
    padding: 5px 5px;
    line-height: 0;
    vertical-align: middle;
  }
  .limcore-native-tab-label {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }
  .limcore-native-tabs--content-focused [role="tablist"][aria-orientation="horizontal"],
  .limcore-native-tabs--content-focused [role="tablist"][aria-orientation="horizontal"] > div,
  .limcore-native-tabs--content-focused [role="tablist"][aria-orientation="horizontal"] > div > div,
  .limcore-native-tabs--content-focused [role="tablist"][aria-orientation="horizontal"] [role="tab"] {
    animation: none !important;
    transition: none !important;
  }
  .limcore-native-tabs--content-focused [role="tablist"][aria-orientation="horizontal"] > div > div {
    scroll-behavior: auto !important;
    scroll-snap-type: none !important;
  }
  @media (prefers-reduced-motion: reduce) {
    .limcore-native-tabs *, .limcore-native-tabs *::before, .limcore-native-tabs *::after {
      animation: none !important;
      transition: none !important;
      scroll-behavior: auto !important;
    }
  }
`;
