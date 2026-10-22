import { ButtonItem, DropdownItem, Field, PanelSection, PanelSectionRow, TextField, ToggleField } from "@decky/ui";
import { callable } from "@decky/api";
import { Component, ErrorInfo, ReactNode, useState } from "react";
import { ErrorReports, Run, State, tr } from "./api";

const setTelemetry = callable<[usage: boolean | null, errors: string], State>("set_telemetry");
const sendLogs = callable<[note: string], State>("send_logs");
const crashReport = callable<[action: "send" | "always" | "decline"], State>("crash_report");
const reportError = callable<[message: string, stack: string], unknown>("report_error");

/** The last run of LimCore crashed and error reports are "Ask": the plugin asks, as the window does. */
export function CrashPrompt({ state, busy, run }: { state: State; busy: boolean; run: Run }) {
  if (!state.telemetry?.crashPending) return null;
  return <PanelSection title={tr(state, "Сбой LimCore", "LimCore crashed")}>
    <PanelSectionRow><Field focusable={false} description={tr(state,
      "В прошлый раз LimCore завершился с ошибкой. Отправить отчёт разработчику? Личные данные из него вычищаются.",
      "LimCore stopped with an error last time. Send a report to the developer? Personal data is removed from it.")} /></PanelSectionRow>
    <PanelSectionRow><ButtonItem layout="below" disabled={busy} onClick={() => run(() => crashReport("send"))}>
      {tr(state, "Отправить", "Send")}</ButtonItem></PanelSectionRow>
    <PanelSectionRow><ButtonItem layout="below" disabled={busy} onClick={() => run(() => crashReport("always"))}>
      {tr(state, "Отправлять всегда", "Always send")}</ButtonItem></PanelSectionRow>
    <PanelSectionRow><ButtonItem layout="below" disabled={busy} onClick={() => run(() => crashReport("decline"))}>
      {tr(state, "Не отправлять", "Don't send")}</ButtonItem></PanelSectionRow>
  </PanelSection>;
}

/** Support: logs to the developer (answered with a code), anonymous statistics and error reports. */
export function FeedbackPanel({ state, busy, run }: { state: State; busy: boolean; run: Run }) {
  const [note, setNote] = useState("");
  const telemetry = state.telemetry;
  if (!telemetry) return <PanelSection><PanelSectionRow><Field focusable={false} description={tr(state,
    "Обновите LimCore, чтобы отправлять логи и настраивать статистику из плагина.",
    "Update LimCore to send logs and set statistics from the plugin.")} /></PanelSectionRow></PanelSection>;
  if (!telemetry.enabled) return <PanelSection><PanelSectionRow><Field focusable={false} description={tr(state,
    "В этой сборке LimCore отправка логов и статистика выключены.", "This LimCore build has logs and statistics turned off.")} /></PanelSectionRow></PanelSection>;
  const logs = telemetry.logs;
  const disabled = busy || state.running === false;
  const reports: { data: ErrorReports; label: string }[] = [
    { data: "ASK", label: tr(state, "Спрашивать", "Ask") },
    { data: "ALWAYS", label: tr(state, "Отправлять сами", "Send automatically") },
    { data: "NEVER", label: tr(state, "Не отправлять", "Don't send") },
  ];
  return <>
    <PanelSection title={tr(state, "Логи разработчику", "Logs to the developer")}>
      <PanelSectionRow><TextField label={tr(state, "Что случилось (необязательно)", "What happened (optional)")}
        value={note} disabled={disabled || logs.state === "sending"} onChange={(e) => setNote(e.target.value)} /></PanelSectionRow>
      <PanelSectionRow><ButtonItem layout="below" disabled={disabled || logs.state === "sending"}
        onClick={() => run(async () => { const next = await sendLogs(note); setNote(""); return next; })}>
        {logs.state === "sending" ? tr(state, "Отправка…", "Sending…") : tr(state, "Отправить логи", "Send logs")}</ButtonItem></PanelSectionRow>
      {logs.state === "sent" && <PanelSectionRow><Field label={logs.code} description={tr(state,
        "Логи отправлены. Назовите этот код в поддержке.", "Logs sent. Give this code to support.")} /></PanelSectionRow>}
      {logs.state === "failed" && <PanelSectionRow><Field focusable={false} description={tr(state, "Не отправлено: ", "Not sent: ") + (logs.error ?? "")} /></PanelSectionRow>}
      <PanelSectionRow><Field focusable={false} description={tr(state,
        "Уходят логи LimCore и плагина; адреса серверов, ключи и другие личные данные из них вычищаются.",
        "LimCore's and the plugin's logs are sent; server addresses, keys and other personal data are removed.")} /></PanelSectionRow>
    </PanelSection>
    <PanelSection title={tr(state, "Статистика", "Statistics")}>
      <PanelSectionRow><ToggleField label={tr(state, "Анонимная статистика", "Anonymous statistics")}
        description={tr(state, "Раз в день: случайный ID установки, версии, страна (по часовому поясу) и число неудачных подключений.",
          "Once a day: a random install ID, versions, the country (from the time zone) and the number of failed connections.")}
        checked={telemetry.usage} disabled={disabled} onChange={(on) => run(() => setTelemetry(on, ""))} /></PanelSectionRow>
      <PanelSectionRow><DropdownItem label={tr(state, "Отчёты об ошибках", "Error reports")} layout="below" childrenContainerWidth="max"
        selectedOption={telemetry.errors} disabled={disabled} rgOptions={reports}
        onChange={(option) => run(() => setTelemetry(null, option.data as string))} /></PanelSectionRow>
    </PanelSection>
  </>;
}

/**
 * An error in the panel shows a notice instead of an empty menu and is reported (only when error
 * reports are automatic, LimCore checks that).
 */
export class PanelErrorBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    reportError(String(error?.message ?? error), `${error?.stack ?? ""}\n${info.componentStack ?? ""}`).catch(() => {});
  }

  render() {
    if (!this.state.failed) return this.props.children;
    return <PanelSection><PanelSectionRow><Field focusable={false} description="LimCore: something went wrong in the panel. / Ошибка в панели LimCore." /></PanelSectionRow>
      <PanelSectionRow><ButtonItem layout="below" onClick={() => this.setState({ failed: false })}>OK</ButtonItem></PanelSectionRow></PanelSection>;
  }
}
