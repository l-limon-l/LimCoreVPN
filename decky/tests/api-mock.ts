import { State } from "../src/api";

declare global {
  interface Window { layoutFixture: { scenario: string; ru: boolean } }
}
window.layoutFixture = { scenario: "normal", ru: true };
const apps = ["/home/deck/Games/" + "very-long-directory-name-".repeat(6) + "/game.exe"];
const settings = { mode: "BYPASS" as "OFF" | "BYPASS", lastMode: "BYPASS" as const, apps, supported: true };
const getState = (): State => ({
  available: true, running: true, state: "connected", ru: window.layoutFixture.ru,
  server: "🇳🇱 Нидерланды · " + "ДлинноеНазваниеСервера".repeat(4), selectedId: "server-1",
  since: Date.now() - 120000, down: 1234567, up: 34567, version: "2.6.5",
  perApp: window.layoutFixture.scenario === "legacy" ? undefined : settings,
  error: window.layoutFixture.scenario === "error" ? "Connection failed: https://" + "very-long-hostname".repeat(9) + ".example/" : "",
  updater: { state: "available", version: "2.6.6", progress: 0, error: "", canInstall: true,
    notes: { ru: "Проверка длинного описания обновления. ".repeat(14), en: "Long release notes. ".repeat(20) } },
  service: { state: 3, busy: false, error: "", canInstall: false },
});
let firstState = true;
export const callable = (method: string) => async (...args: any[]) => {
  if (method === "get_state" && firstState) {
    firstState = false;
    await new Promise((resolve) => setTimeout(resolve, 600));
  }
  if (method === "get_servers") return { selectedId: "server-1", groups: [{ id: "group", title: "Servers", servers: [{ id: "server-1", name: "Нидерланды", flag: "nl", ping: 44 }] }] };
  if (method === "get_plugin_update") return { state: "available", current: "1.1.0", version: "1.1.1", sha256: "a".repeat(64), url: "https://example.com/plugin.zip" };
  if (method === "set_per_app") { settings.mode = args[0]; settings.apps = args[1]; }
  return getState();
};
export const definePlugin = (factory: () => any) => factory;
export const FileSelectionType = { FILE: 0 };
export const openFilePicker = async () => { throw new Error("not used by layout checks"); };
