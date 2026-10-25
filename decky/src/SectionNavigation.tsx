// QAM tab shell adapted from Decky LSFG-VK (BSD-3-Clause),
// Copyright (c) 2025, Kurt Himebauch (JSON Derulo).
// Upstream: e744826869cdf8711373a9a655e423fd8e79e654
import { Tabs, gamepadDialogClasses, gamepadTabbedPageClasses } from "@decky/ui";
import { FocusEvent, ReactNode, useLayoutEffect, useRef, useState } from "react";
import { tabStyles } from "./tabStyles";

interface Section {
  id: string;
  label: string;
  icon: ReactNode;
  content: ReactNode;
}

export function SectionNavigation({ sections, activeSection, onShowSection, label }: {
  sections: Section[];
  activeSection: string;
  onShowSection: (id: string) => void;
  label: string;
}) {
  const [contentFocused, setContentFocused] = useState(false);
  const availableIds = new Set(sections.map(({ id }) => id));
  const selected = availableIds.has(activeSection) ? activeSection : sections[0].id;
  const root = useRef<HTMLDivElement>(null);
  // Clip the stationary content viewport once, outside Steam's animated tab layers.
  // Measuring/masking a moving TabContentsScroll used transition transforms and
  // could mask the incoming page using the outgoing page's position.
  useLayoutEffect(() => {
    const host = root.current;
    if (!host) return;
    const header = host.querySelector<HTMLElement>(`.${gamepadTabbedPageClasses?.TabHeaderRowWrapper}`);
    const viewport = host.querySelector<HTMLElement>(`.${gamepadTabbedPageClasses?.TabContents}`);
    if (!header || !viewport) return;
    const measure = () => {
      const headerBox = header.getBoundingClientRect();
      const overlap = Math.min(headerBox.height, headerBox.bottom - viewport.getBoundingClientRect().top);
      host.style.setProperty("--limcore-header-bottom", `${Math.max(0, Math.round(overlap))}px`);
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(host);
    observer.observe(header);
    observer.observe(viewport);
    return () => observer.disconnect();
  }, []);
  const handleFocusCapture = (event: FocusEvent<HTMLDivElement>) => {
    setContentFocused(!(event.target as HTMLElement).closest('[role="tab"]'));
  };
  return <div
    ref={root}
    className={`limcore-native-tabs${contentFocused ? " limcore-native-tabs--content-focused" : ""}`}
    style={{ height: "95%", width: "300px", position: "fixed", marginTop: "-12px", overflow: "hidden" }}
    onFocusCapture={handleFocusCapture}
    aria-label={label}
  >
    <style>{tabStyles}{`
      .limcore-native-tab-content { min-width: 0; overflow-wrap: anywhere; }
      .limcore-native-tabs .${gamepadDialogClasses.FieldDescription},
      .limcore-native-tabs .${gamepadDialogClasses.FieldLabel} {
        min-width: 0;
        white-space: normal;
        overflow-wrap: anywhere;
        text-overflow: clip;
      }
    `}</style>
    <Tabs activeTab={selected} onShowTab={(next: string) => {
      if (availableIds.has(next)) onShowSection(next);
    }} tabs={sections.map((section) => ({
      id: section.id,
      title: <span className="limcore-native-tab-icon" title={section.label}>
        <span aria-hidden="true">{section.icon}</span>
        <span className="limcore-native-tab-label">{section.label}</span>
      </span>,
      content: <div className="limcore-native-tab-content">{section.content}</div>,
    }))} />
  </div>;
}
