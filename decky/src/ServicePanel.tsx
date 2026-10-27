import { ButtonItem, ConfirmModal, Field, PanelSection, PanelSectionRow, showModal } from "@decky/ui";
import { callable } from "@decky/api";
import { Run, State, tr } from "./api";

const updateService = callable<[], State>("update_service");

/** Service repair may require a system password; app releases update automatically. */
export function ServicePanel({ state, busy, run }: { state: State; busy: boolean; run: Run }) {
  const disabled = busy || state.updater?.state === "downloading" || state.service?.busy;
  return <PanelSection title={tr(state, "Служба VPN", "VPN service")}>
    <PanelSectionRow><Field description={state.service?.busy ? tr(state, "Обновление службы…", "Updating service…")
      : state.service?.state === 3 ? tr(state, "Нужно обновить службу", "Service update required")
      : state.service?.state === 2 ? tr(state, "Служба соответствует клиенту", "Service matches the client")
      : tr(state, "Служба недоступна или остановлена", "Service unavailable or stopped")} /></PanelSectionRow>
    {state.service?.error && <PanelSectionRow><Field description={state.service.error} /></PanelSectionRow>}
    {state.service && state.service.state !== 2 && <>
      <PanelSectionRow><ButtonItem layout="below" disabled={disabled || !state.service.canInstall} onClick={() => showModal(<ConfirmModal
        strTitle={tr(state, "Установить службу VPN?", "Install VPN service?")}
        strDescription={tr(state, "Потребуется пароль SteamOS. VPN временно отключится.", "Your SteamOS password is required. The VPN will disconnect briefly.")}
        strOKButtonText={tr(state, "Продолжить", "Continue")} strCancelButtonText={tr(state, "Отмена", "Cancel")}
        onOK={() => { void run(updateService); }}
      />)}>
        {tr(state, "Установить / обновить службу", "Install / update service")}</ButtonItem></PanelSectionRow>
      {!state.service.canInstall && <PanelSectionRow><Field description={tr(state,
        "В игровом режиме нет запроса пароля. Установите службу в LimCore в режиме рабочего стола.",
        "Game Mode cannot ask for a password. Install the service in LimCore in Desktop Mode.")} /></PanelSectionRow>}
    </>}
  </PanelSection>;
}
