import { gamepadDialogClasses, Tabs } from "@decky/ui";
import { ReactNode, useLayoutEffect, useRef, useState } from "react";

interface Tab {
  id: string;
  label: string;
  icon: ReactNode;
  content: ReactNode;
}

// Steam's Tabs expects a bounded height. Decky's content wrapper only has an
// auto-sized percentage height, which collapses the tab panels to a few pixels.
export function QamTabs({ tabs, activeTab, onShowTab }: {
  tabs: Tab[];
  activeTab: string;
  onShowTab: (id: string) => void;
}) {
  const host = useRef<HTMLDivElement>(null);
  const [height, setHeight] = useState(480);

  useLayoutEffect(() => {
    let frame = 0;
    const measure = () => {
      frame = 0;
      if (!host.current) return;
      const viewport = window.visualViewport;
      const bottom = viewport ? viewport.offsetTop + viewport.height : window.innerHeight;
      const top = Math.max(host.current.getBoundingClientRect().top, viewport?.offsetTop ?? 0);
      // Leave room for Steam's bottom controller hints, including while a game runs.
      setHeight(Math.max(0, Math.floor(bottom - top - 40)));
    };
    const schedule = () => { if (!frame) frame = requestAnimationFrame(measure); };
    measure();
    const observer = new ResizeObserver(schedule);
    if (host.current?.parentElement) observer.observe(host.current.parentElement);
    window.addEventListener("resize", schedule);
    window.visualViewport?.addEventListener("resize", schedule);
    window.visualViewport?.addEventListener("scroll", schedule);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", schedule);
      window.visualViewport?.removeEventListener("resize", schedule);
      window.visualViewport?.removeEventListener("scroll", schedule);
      if (frame) cancelAnimationFrame(frame);
    };
  }, []);

  useLayoutEffect(() => {
    // A long page must not leave the next tab scrolled underneath the header.
    host.current?.querySelectorAll<HTMLElement>('[role="tabpanel"]').forEach((panel) => {
      panel.scrollTop = 0;
    });
  }, [activeTab]);

  return <div ref={host} className="limcore-qam-tabs" style={{ height }}>
    <style>{`
      .limcore-qam-tabs {
        position: relative;
        width: 100%;
        max-width: 100%;
        min-width: 0;
        overflow: hidden;
        isolation: isolate;
      }
      .limcore-qam-tabs > div {
        display: flex;
        flex-direction: column;
        width: 100%;
        height: 100%;
        min-height: 0;
        min-width: 0;
      }
      .limcore-qam-tabs > div > div:first-child {
        position: relative;
        flex: 0 0 auto;
        z-index: 1;
      }
      .limcore-qam-tabs > div > div:last-child:not(:first-child) {
        position: relative;
        flex: 1 1 0;
        min-height: 0;
        min-width: 0;
      }
      .limcore-qam-tabs [role="tablist"] {
        display: flex;
        flex-wrap: nowrap;
        justify-content: center;
        min-width: 0;
        gap: 4px;
      }
      .limcore-qam-tabs [role="tab"] {
        flex: 0 1 52px;
        min-width: 0;
        box-sizing: border-box;
        padding: 8px !important;
      }
      .limcore-qam-tab-icon {
        display: flex;
        align-items: center;
        justify-content: center;
        font-size: 20px;
      }
      .limcore-qam-tab-icon svg { display: block; width: 20px; height: 20px; }
      .limcore-qam-tab-label {
        position: absolute;
        width: 1px;
        height: 1px;
        padding: 0;
        overflow: hidden;
        clip-path: inset(50%);
        white-space: nowrap;
      }
      .limcore-qam-tabs [role="tabpanel"] {
        flex: 1 1 0;
        min-height: 0;
        min-width: 0;
        max-height: 100%;
        overflow-y: auto;
        overflow-x: hidden;
        box-sizing: border-box;
        scroll-padding-top: 12px;
        scroll-padding-bottom: 24px;
      }
      .limcore-qam-tab-content {
        min-width: 0;
        padding-top: 8px;
        padding-bottom: 32px;
        overflow-wrap: anywhere;
      }
      .limcore-qam-tab-content .${gamepadDialogClasses.FieldDescription},
      .limcore-qam-tab-content .${gamepadDialogClasses.FieldLabel} {
        min-width: 0;
        white-space: normal;
        overflow-wrap: anywhere;
        text-overflow: clip;
      }
    `}</style>
    <Tabs activeTab={activeTab} onShowTab={onShowTab} tabs={tabs.map((tab) => ({
      id: tab.id,
      title: <span className="limcore-qam-tab-icon" title={tab.label}>
        {tab.icon}<span className="limcore-qam-tab-label">{tab.label}</span>
      </span>,
      content: <div className="limcore-qam-tab-content">{tab.content}</div>,
    }))} />
  </div>;
}
