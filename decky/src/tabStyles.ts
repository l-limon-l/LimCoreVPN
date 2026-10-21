// Adapted from Decky LSFG-VK src/styles.ts (BSD-3-Clause).
// Copyright (c) 2025, Kurt Himebauch (JSON Derulo).
import { gamepadTabbedPageClasses } from "@decky/ui";

export const tabStyles = `
  .limcore-native-tabs > div > div:first-child {
    background: #0D141C;
    box-shadow: none;
    backdrop-filter: none;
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
  .limcore-native-tabs [role="tab"] {
    flex: 0 1 auto;
    min-width: 0;
    box-sizing: border-box;
    padding-left: 6px !important;
    padding-right: 6px !important;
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
    min-width: 30px;
    min-height: 28px;
    padding: 5px 6px;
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
