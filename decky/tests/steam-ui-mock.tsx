// A small DOM adapter for browser layout checks; Steam's gamepad components are
// injected by Steam itself and cannot be imported in standalone Chromium.
import { ReactNode, forwardRef, useEffect, useRef, useImperativeHandle } from "react";

export const staticClasses = { Title: "fixture-title" };
export const gamepadDialogClasses = { FieldDescription: "fixture-description", FieldLabel: "fixture-label" };
export const PanelSection = ({ title, children }: { title?: string; children?: ReactNode }) =>
  <section>{title && <h3>{title}</h3>}{children}</section>;
export const PanelSectionRow = ({ children }: { children?: ReactNode }) => <div className="fixture-row">{children}</div>;
export const Field = ({ label, description, children }: { label?: ReactNode; description?: ReactNode; children?: ReactNode }) =>
  <div className="fixture-field"><div className="fixture-label">{label}</div><div className="fixture-description">{description}</div>{children}</div>;
export const ButtonItem = ({ children, description, disabled, onClick }: { children?: ReactNode; description?: ReactNode; disabled?: boolean; onClick?: () => void }) =>
  <div><button disabled={disabled} onClick={onClick}>{children}</button>{description && <div className="fixture-description">{description}</div>}</div>;
export const ToggleField = ({ label, description, checked, disabled, onChange }: {
  label?: ReactNode; description?: ReactNode; checked: boolean; disabled?: boolean; onChange: (on: boolean) => void;
}) => <label><span className="fixture-toggle"><span className="fixture-label">{label}</span><input type="checkbox" checked={checked} disabled={disabled}
  onChange={(e) => onChange(e.target.checked)} /></span><div className="fixture-description">{description}</div></label>;
export const TextField = ({ label, value, disabled, onChange }: {
  label: string; value: string; disabled?: boolean; onChange: (e: React.ChangeEvent<HTMLInputElement>) => void;
}) => <label>{label}<input value={value} disabled={disabled} onChange={onChange} /></label>;
export const DropdownItem = ({ label, rgOptions, selectedOption, strDefaultLabel, disabled, onChange }: {
  label?: string; rgOptions: any[]; selectedOption: string; strDefaultLabel?: string; disabled?: boolean; onChange: (value: any) => void;
}) => {
  const options = rgOptions.flatMap((item) => item.options ?? [item]);
  return <label>{label}<select aria-label={label ?? "server"} value={selectedOption ?? ""} disabled={disabled}
    onChange={(e) => onChange(options.find((option) => option.data === e.target.value))}>
    <option value="">{strDefaultLabel}</option>{options.map((option) => <option key={option.data} value={option.data}>{option.label}</option>)}
  </select></label>;
};
export const showModal = () => undefined;
export const ConfirmModal = () => null;

// Bridge a DOM event into the same scoped callback used by Steam Focusable.
// This exercises our handler; it does not emulate Steam's focus engine.
export const GamepadButton = { BUMPER_LEFT: 5, BUMPER_RIGHT: 6 };
export const Focusable = forwardRef<HTMLDivElement, any>(({
  onButtonDown, onActivate, focusClassName, "flow-children": flow, children, ...props
}, ref) => {
  const element = useRef<HTMLDivElement>(null);
  // Steam refs are navigation handles, not a guaranteed DOM HTMLElement.
  useImperativeHandle(ref, () => ({} as HTMLDivElement));
  useEffect(() => {
    const node = element.current!;
    const listener = (event: Event) => onButtonDown?.(event);
    const activate = (event: Event) => onActivate?.(event);
    node.addEventListener("fixture-gamepad", listener);
    node.addEventListener("fixture-activate", activate);
    return () => {
      node.removeEventListener("fixture-gamepad", listener);
      node.removeEventListener("fixture-activate", activate);
    };
  }, [onButtonDown, onActivate]);
  return <div ref={element} {...props}>{children}</div>;
});
