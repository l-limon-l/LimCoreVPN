import { ButtonItem, DropdownItem, Field, PanelSection, PanelSectionRow, TextField, ToggleField } from "@decky/ui";
import { callable, FileSelectionType, openFilePicker } from "@decky/api";
import { useState } from "react";
import { AppMode, Run, State, tr } from "./api";

interface Process { name: string; path: string; app: boolean }
const getProcesses = callable<[], { processes: Process[] }>("get_processes");
const setPerApp = callable<[mode: AppMode, apps: string[]], State>("set_per_app");

export function PerAppPanel({ state, busy, run }: { state: State; busy: boolean; run: Run }) {
  const saved = state.perApp;
  const [entry, setEntry] = useState("");
  const [processes, setProcesses] = useState<Process[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const apps = saved?.apps ?? [];
  // Every change is saved at once: the file picker closes the Quick Access menu, and a list kept
  // only in this panel was lost with it (the picked file never reached LimCore).
  const save = (next: string[]) => {
    if (!saved) return;
    return run(() => setPerApp(saved.mode, next));
  };
  const add = (value: string) => {
    const app = value.trim();
    setEntry("");
    if (!app || apps.includes(app)) return;
    // Not run(): after the file picker this panel is gone, and the request must still be sent.
    if (!saved) return;
    setPerApp(saved.mode, [...apps, app]).then((next) => { if (next.error) setError(next.error); }, (e) => setError(String(e)));
  };
  const pick = async (file: boolean) => {
    setLoading(true);
    setError("");
    try {
      if (file) add((await openFilePicker(FileSelectionType.FILE, "/home", true, false)).realpath);
      else setProcesses((await getProcesses()).processes);
    } catch (e) {
      // The loader rejects its picker promise when the user cancels it.
      if (!file) setError(String(e));
    } finally { setLoading(false); }
  };
  if (!saved) return <PanelSection><PanelSectionRow><Field description={tr(state,
    "Обновите LimCore для настройки приложений из плагина.", "Update LimCore to configure apps from the plugin.")} /></PanelSectionRow></PanelSection>;
  const disabled = busy || loading || state.running === false;
  return <PanelSection title={tr(state, "Маршрутизация приложений", "App routing")}>
    {state.error && <PanelSectionRow><Field description={state.error} /></PanelSectionRow>}
    <PanelSectionRow><ToggleField
      label={tr(state, "Свои правила", "Custom rules")}
      description={saved.mode === "OFF"
        ? tr(state, "Обычная маршрутизация сервера. Список приложений сохранён.", "Use the server's routing. Your app list is saved.")
        : tr(state, "Свои правила включены. Изменение переподключит VPN.", "Custom rules enabled. Changing them reconnects the VPN.")}
      checked={saved.mode !== "OFF"} disabled={disabled || !saved.supported}
      onChange={(on) => run(() => setPerApp(on ? saved.lastMode : "OFF", saved.apps))}
    /></PanelSectionRow>
    {!saved.supported && <PanelSectionRow><Field description={tr(state,
      "Для правил приложений выберите Xray или sing-box в настройках TUN клиента.",
      "Choose Xray or sing-box in the client's TUN settings to use app rules.")} /></PanelSectionRow>}
    <PanelSectionRow><DropdownItem
      label={tr(state, "Для выбранных приложений", "Selected apps")}
      layout="below" childrenContainerWidth="max"
      selectedOption={saved.lastMode} disabled={disabled || !saved.supported || saved.mode === "OFF"}
      rgOptions={[
        { data: "BYPASS", label: tr(state, "В обход VPN", "Bypass VPN") },
        { data: "ON", label: tr(state, "Только они через VPN", "Only these use VPN") },
      ]}
      onChange={(option) => run(() => setPerApp(option.data as AppMode, saved.apps))}
    /></PanelSectionRow>
    {saved.mode === "ON" && apps.some((app) => app.split("/").pop() === "steam") && <PanelSectionRow><Field focusable={false} description={tr(state,
      "Steam идёт через VPN, а запущенные из него игры — напрямую: друзья могут не подключиться к вашей игре. Для сетевой игры уберите steam из списка или добавьте и игру.",
      "Steam uses the VPN while the games it starts go direct: friends may fail to join your game. For online play remove steam from the list or add the game too.")} /></PanelSectionRow>}
    {apps.length === 0 && <PanelSectionRow><Field description={tr(state, "Список пока пуст", "No apps selected yet")} /></PanelSectionRow>}
    {apps.map((app) => <PanelSectionRow key={app}><ButtonItem
      layout="below" disabled={disabled} description={app}
      onClick={() => save(apps.filter((item) => item !== app))}
    >{tr(state, "Удалить: ", "Remove: ")}{app.split("/").pop()}</ButtonItem></PanelSectionRow>)}
    <PanelSectionRow><TextField label={tr(state, "Имя или путь программы", "Program name or path")}
      value={entry} disabled={disabled} onChange={(e) => setEntry(e.target.value)} /></PanelSectionRow>
    <PanelSectionRow><ButtonItem layout="below" disabled={disabled || !entry.trim()} onClick={() => add(entry)}>
      {tr(state, "Добавить", "Add")}</ButtonItem></PanelSectionRow>
    <PanelSectionRow><ButtonItem layout="below" disabled={disabled} onClick={() => pick(true)}>
      {tr(state, "Выбрать файл…", "Choose a file…")}</ButtonItem></PanelSectionRow>
    <PanelSectionRow><ButtonItem layout="below" disabled={disabled} onClick={() => pick(false)}>
      {tr(state, "Из запущенных приложений…", "From running apps…")}</ButtonItem></PanelSectionRow>
    {processes.length > 0 && <PanelSectionRow><DropdownItem
      label={tr(state, "Добавить приложение", "Add an app")}
      layout="below" childrenContainerWidth="max"
      strDefaultLabel={tr(state, "Выберите программу", "Choose a program")}
      selectedOption={undefined}
      disabled={disabled} rgOptions={processes.map((p) => ({ data: p.path, label: p.name + (p.app ? "" : " · " + p.path) }))}
      onChange={(option) => add(option.data as string)}
    /></PanelSectionRow>}
    <PanelSectionRow><Field focusable={false} description={tr(state,
      "Можно указать имя исполняемого файла или полный путь. Отключение своих правил не удаляет список.",
      "Use an executable name or its full path. Turning custom rules off keeps the list.")} /></PanelSectionRow>
    {error && <PanelSectionRow><Field description={error} /></PanelSectionRow>}
  </PanelSection>;
}
