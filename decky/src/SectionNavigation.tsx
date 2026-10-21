// QAM tab shell adapted from Decky LSFG-VK (BSD-3-Clause),
// Copyright (c) 2025, Kurt Himebauch (JSON Derulo).
// Upstream: e744826869cdf8711373a9a655e423fd8e79e654
// See ../licenses/decky-lsfg-vk.LICENSE and ../THIRD_PARTY_NOTICES.md.
import { Tabs, gamepadDialogClasses } from "@decky/ui";
import { FocusEvent, ReactNode, useState } from "react";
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
  const handleFocusCapture = (event: FocusEvent<HTMLDivElement>) => {
    setContentFocused(!(event.target as HTMLElement).closest('[role="tab"]'));
  };
  return <div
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
