import { Focusable, GamepadButton, GamepadEvent, gamepadDialogClasses, PanelSection, PanelSectionRow } from "@decky/ui";
import { ReactNode, useRef, useState } from "react";

interface Section {
  id: string;
  label: string;
  icon: ReactNode;
  content: ReactNode;
}

let nextNavigationId = 0;

// Keep the working QAM document flow. Only the navigation row is ours: no
// Steam full-page Tabs, viewport measurements, nested scrolling or clipping.
export function SectionNavigation({ sections, activeSection, onShowSection, label }: {
  sections: Section[];
  activeSection: string;
  onShowSection: (id: string) => void;
  label: string;
}) {
  const [prefix] = useState(() => `limcore-tabs-${nextNavigationId++}`);
  const buttons = useRef(new Map<string, HTMLButtonElement>());
  const selectedIndex = Math.max(0, sections.findIndex((section) => section.id === activeSection));
  const selected = sections[selectedIndex];
  const show = (index: number) => {
    const next = sections[(index + sections.length) % sections.length];
    // Move focus out of the old content before it unmounts. This also brings
    // the header back into view after switching from the bottom of a long page.
    onShowSection(next.id);
    const button = buttons.current.get(next.id);
    button?.focus({ preventScroll: true });
    button?.scrollIntoView({ block: "nearest" });
  };
  const onButtonDown = (event: GamepadEvent) => {
    const button = event.detail.button;
    if (button !== GamepadButton.BUMPER_LEFT && button !== GamepadButton.BUMPER_RIGHT) return;
    event.preventDefault();
    event.stopPropagation();
    if (!event.detail.is_repeat) show(selectedIndex + (button === GamepadButton.BUMPER_LEFT ? -1 : 1));
  };
  return <Focusable className="limcore-sections" onButtonDown={onButtonDown}>
    <style>{`
      .limcore-sections { min-width: 0; width: 100%; }
      .limcore-section-content { min-width: 0; padding-bottom: 24px; overflow-wrap: anywhere; animation: limcore-panel-appear 120ms ease-out; }
      @keyframes limcore-panel-appear { from { opacity: 0.4; } to { opacity: 1; } }
      .limcore-tab-header { display: flex; align-items: center; gap: 8px; }
      .limcore-tab-header kbd { padding: 2px 5px; border: 0; border-radius: 3px; background: #c6cbd1; color: #18222d; font-family: inherit; font-size: 11px; line-height: 16px; }
      .limcore-tab-row { display: flex; flex: 1; justify-content: center; gap: 4px; min-width: 0; }
      .limcore-tab-focus { flex: 0 1 42px; min-width: 0; border-radius: 7px; }
      .limcore-tab { border: 0; width: 100%; display: flex; align-items: center; justify-content: center; min-width: 0; box-sizing: border-box; padding: 9px 6px; border-radius: 7px; background: transparent; color: #b8bec5; transition: background-color 120ms ease, color 120ms ease, box-shadow 120ms ease; font-size: 11px; line-height: 16px; text-align: center; overflow-wrap: anywhere; cursor: pointer; }
      .limcore-tab svg { display: block; width: 20px; height: 20px; }
      .limcore-tab[aria-selected="true"] { background: rgba(255,255,255,0.14); color: #fff; box-shadow: inset 0 -2px #66c0f4; }
      .limcore-tab:hover { background: rgba(255,255,255,0.1); color: #fff; }
      @media (prefers-reduced-motion: reduce) { .limcore-tab { transition: none; } .limcore-section-content { animation: none; } }
      .limcore-tab:focus-visible, .limcore-tab-focused { outline: 2px solid #fff; outline-offset: 1px; }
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
        <div className="limcore-tab-header"><kbd aria-hidden="true">L1</kbd>
        <Focusable className="limcore-tab-row" role="tablist" aria-label={label} flow-children="horizontal">
          {sections.map((section, index) => <Focusable
            key={section.id}
            className="limcore-tab-focus"
            focusClassName="limcore-tab-focused"
            onActivate={() => show(index)}
          ><button
            type="button"
            ref={(element) => { if (element) buttons.current.set(section.id, element); else buttons.current.delete(section.id); }}
            id={`${prefix}-tab-${section.id}`}
            role="tab"
            aria-label={section.label}
            title={section.label}
            aria-selected={selected.id === section.id}
            aria-controls={`${prefix}-panel-${section.id}`}
            tabIndex={selected.id === section.id ? 0 : -1}
            className="limcore-tab"
            onClick={() => show(index)}
            onKeyDown={(event) => {
              let target: number;
              if (event.key === "ArrowLeft") target = index - 1;
              else if (event.key === "ArrowRight") target = index + 1;
              else if (event.key === "Home") target = 0;
              else if (event.key === "End") target = sections.length - 1;
              else if (event.key === "Enter" || event.key === " ") target = index;
              else return;
              event.preventDefault();
              event.stopPropagation();
              show(target);
            }}
          ><span aria-hidden="true">{section.icon}</span></button></Focusable>)}
        </Focusable>
        <kbd aria-hidden="true">R1</kbd></div>
      </PanelSectionRow>
    </PanelSection>
    <div className="limcore-section-content" role="tabpanel" id={`${prefix}-panel-${selected.id}`}
      aria-labelledby={`${prefix}-tab-${selected.id}`} key={selected.id}>{selected.content}</div>
  </Focusable>;
}
