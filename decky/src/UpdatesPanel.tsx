import { ButtonItem, ConfirmModal, Field, PanelSection, PanelSectionRow, showModal } from "@decky/ui";
import { callable } from "@decky/api";
import { useEffect, useState } from "react";
import { Run, State, tr } from "./api";

interface PluginUpdate { state: string; current: string; version?: string; url?: string; sha256?: string; error?: string }
const checkUpdate = callable<[], State>("check_update");
const installUpdate = callable<[], State>("install_update");
const updateService = callable<[], State>("update_service");
const getPluginUpdate = callable<[], PluginUpdate>("get_plugin_update");
const checkPluginUpdate = callable<[], PluginUpdate>("check_plugin_update");

export function UpdatesPanel({ state, busy, run }: { state: State; busy: boolean; run: Run }) {
  const [plugin, setPlugin] = useState<PluginUpdate>();
  const [checking, setChecking] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => { let alive = true; getPluginUpdate().then((next) => { if (alive) setPlugin(next); }).catch((e) => { if (alive) setError(String(e)); }); return () => { alive = false; }; }, []);
  const confirm = (description: string, action: () => void) => showModal(<ConfirmModal
    strTitle={tr(state, "Установить обновление?", "Install update?")} strDescription={description}
    strOKButtonText={tr(state, "Обновить", "Update")} strCancelButtonText={tr(state, "Отмена", "Cancel")}
    onOK={action}
  />);
  const checkPlugin = async () => {
    setChecking(true); setError("");
    try { setPlugin(await checkPluginUpdate()); } catch (e) { setError(String(e)); }
    finally { setChecking(false); }
  };
  const installPlugin = async () => {
    const loader = (globalThis as typeof globalThis & {
      DeckyBackend?: { call: (route: string, ...args: unknown[]) => Promise<unknown> };
    }).DeckyBackend;
    if (!loader || !plugin?.url || !plugin.sha256 || !plugin.version) {
      setError(tr(state, "Установка недоступна в этой версии Decky Loader", "Installation is unavailable in this version of Decky Loader"));
      return;
    }
    try {
      // Use Decky's own installer and confirmation dialog, including hash verification.
      await loader.call("utilities/install_plugin", plugin.url, "LimCore", plugin.version, plugin.sha256, 2);
    } catch (e) { setError(String(e)); }
  };
  const updater = state.updater;
  const downloading = updater?.state === "downloading";
  const disabled = busy || checking || downloading || state.service?.busy;
  const status = (value: string | undefined) => {
    switch (value) {
      case "checking": return tr(state, "Проверка…", "Checking…");
      case "upToDate": return tr(state, "Установлена актуальная версия", "Up to date");
      case "available": return tr(state, "Доступно обновление", "Update available");
      case "downloading": return tr(state, "Загрузка", "Downloading") + ` ${Math.round((updater?.progress ?? 0) * 100)}%`;
      case "failed": return tr(state, "Не удалось обновить", "Update failed");
      case "unavailable": return tr(state, "В опубликованном выпуске пока нет данных об обновлении плагина", "The published release has no plugin update information yet");
      default: return "";
    }
  };
  return <>
    {state.error && <PanelSection><PanelSectionRow><Field description={state.error} /></PanelSectionRow></PanelSection>}
    <PanelSection title="LimCore">
      <PanelSectionRow><Field label={state.version ?? "LimCore"} description={status(updater?.state)} /></PanelSectionRow>
      {!updater ? <PanelSectionRow><Field description={tr(state, "Для управления обновлением из плагина обновите LimCore в режиме рабочего стола.", "Update LimCore in Desktop Mode to manage its updates from the plugin.")} /></PanelSectionRow> : <>
        {updater.error && <PanelSectionRow><Field description={updater.error} /></PanelSectionRow>}
        <PanelSectionRow><ButtonItem layout="below" disabled={disabled || updater.state === "checking" || state.running === false} onClick={() => run(checkUpdate)}>
          {tr(state, "Проверить обновление клиента", "Check client update")}</ButtonItem></PanelSectionRow>
        {updater.state === "available" && <>
          <PanelSectionRow><Field label={updater.version} description={state.ru ? updater.notes.ru ?? updater.notes.en : updater.notes.en} /></PanelSectionRow>
          <PanelSectionRow><ButtonItem layout="below" disabled={disabled || !updater.canInstall} onClick={() => confirm(tr(state,
            "LimCore перезапустится. Активное VPN-подключение будет восстановлено после перезапуска.",
            "LimCore will restart. An active VPN connection will resume afterwards."), () => { void run(installUpdate); })}>
            {tr(state, "Обновить LimCore", "Update LimCore")}</ButtonItem></PanelSectionRow>
          {!updater.canInstall && <PanelSectionRow><Field description={tr(state, "Для системного пакета нужен пароль в режиме рабочего стола.", "System packages require a password in Desktop Mode.")} /></PanelSectionRow>}
        </>}
      </>}
    </PanelSection>
    <PanelSection title={tr(state, "Служба VPN", "VPN service")}>
      <PanelSectionRow><Field description={state.service?.busy ? tr(state, "Обновление службы…", "Updating service…")
        : state.service?.state === 3 ? tr(state, "Нужно обновить службу", "Service update required")
        : state.service?.state === 2 ? tr(state, "Служба соответствует клиенту", "Service matches the client")
        : tr(state, "Служба недоступна или остановлена", "Service unavailable or stopped")} /></PanelSectionRow>
      {state.service?.error && <PanelSectionRow><Field description={state.service.error} /></PanelSectionRow>}
      {state.service && state.service.state !== 2 && <>
        <PanelSectionRow><ButtonItem layout="below" disabled={disabled || !state.service.canInstall} onClick={() => confirm(tr(state,
          "Потребуется пароль SteamOS. VPN временно отключится.", "Your SteamOS password is required. The VPN will disconnect briefly."), () => { void run(updateService); })}>
          {tr(state, "Установить / обновить службу", "Install / update service")}</ButtonItem></PanelSectionRow>
        {!state.service.canInstall && <PanelSectionRow><Field description={tr(state,
          "В игровом режиме нет запроса пароля. Обновите службу в LimCore в режиме рабочего стола; после обновления клиента это может потребоваться один раз.",
          "Game Mode cannot ask for a password. Update the service in LimCore in Desktop Mode; this may be needed once after a client update.")} /></PanelSectionRow>}
      </>}
    </PanelSection>
    <PanelSection title={tr(state, "Decky-плагин", "Decky plugin")}>
      <PanelSectionRow><Field label={plugin?.current ?? "LimCore"} description={plugin?.state === "failed" ? tr(state, "Не удалось проверить обновление", "Update check failed") : status(plugin?.state)} /></PanelSectionRow>
      {(error || plugin?.error) && <PanelSectionRow><Field description={error || plugin?.error} /></PanelSectionRow>}
      <PanelSectionRow><ButtonItem layout="below" disabled={disabled} onClick={checkPlugin}>
        {tr(state, "Проверить обновление плагина", "Check plugin update")}</ButtonItem></PanelSectionRow>
      {plugin?.state === "available" && <PanelSectionRow><ButtonItem layout="below" disabled={disabled} description={tr(state,
        "Decky попросит подтверждение и перезагрузит плагин. Если VPN отключится, включите его снова.",
        "Decky will ask for confirmation and reload the plugin. If the VPN disconnects, turn it on again.")} onClick={installPlugin}>
        {tr(state, "Обновить плагин до ", "Update plugin to ")}{plugin.version}</ButtonItem></PanelSectionRow>}
    </PanelSection>
  </>;
}
