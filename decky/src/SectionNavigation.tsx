import { DropdownItem, gamepadDialogClasses, PanelSection, PanelSectionRow } from "@decky/ui";
import { ReactNode } from "react";

interface Section {
  id: string;
  label: string;
  content: ReactNode;
}

// Use the QAM's normal document flow and scrolling. Steam's internal Tabs
// component requires a full-page layout and is not stable inside Decky's QAM.
// In particular, do not derive content height from the animated QAM position.
export function SectionNavigation({ sections, activeSection, onShowSection, label }: {
  sections: Section[];
  activeSection: string;
  onShowSection: (id: string) => void;
  label: string;
}) {
  const selected = sections.find((section) => section.id === activeSection) ?? sections[0];
  return <div className="limcore-sections">
    <style>{`
      .limcore-sections { min-width: 0; width: 100%; }
      .limcore-section-content { min-width: 0; padding-bottom: 24px; overflow-wrap: anywhere; }
      .limcore-sections .${gamepadDialogClasses.FieldDescription},
      .limcore-sections .${gamepadDialogClasses.FieldLabel} {
        min-width: 0;
        white-space: normal;
        overflow-wrap: anywhere;
        text-overflow: clip;
      }
    `}</style>
    <PanelSection>
      <PanelSectionRow>
        <DropdownItem
          label={label}
          layout="below"
          childrenContainerWidth="max"
          selectedOption={selected.id}
          rgOptions={sections.map((section) => ({ data: section.id, label: section.label }))}
          onChange={(option) => onShowSection(option.data as string)}
        />
      </PanelSectionRow>
    </PanelSection>
    <div className="limcore-section-content" key={selected.id}>{selected.content}</div>
  </div>;
}
