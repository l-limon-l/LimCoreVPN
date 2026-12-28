import {
  ButtonItem,
  DropdownItem,
  DropdownOption,
  Field,
  PanelSection,
  PanelSectionRow,
  ToggleField,
  staticClasses,
} from "@decky/ui";
import { callable, definePlugin } from "@decky/api";
import { useEffect, useRef, useState } from "react";
import { State, tr } from "./api";
import { PerAppPanel } from "./PerAppPanel";
import { ServicePanel } from "./ServicePanel";
import { useAutomaticPluginUpdate } from "./AutomaticUpdates";
import { CrashPrompt, FeedbackPanel, PanelErrorBoundary } from "./FeedbackPanel";
import { SectionNavigation } from "./SectionNavigation";

interface Server {
  id: string;
  name: string;
  flag: string;
  ping: number | null;
}

interface Servers {
  selectedId: string;
  groups: { id: string; title: string; servers: Server[] }[];
}

const getState = callable<[], State>("get_state");
const getServers = callable<[], Servers>("get_servers");
const connect = callable<[serverId: string], State>("connect");
const disconnect = callable<[], State>("disconnect");
const select = callable<[serverId: string], State>("select");
const ping = callable<[], State>("ping");
const refresh = callable<[], State>("refresh");
const stopInterceptors = callable<[], State>("stop_interceptors");

/** "de" → 🇩🇪 (regional indicator letters). */
function flagEmoji(code: string): string {
  if (!/^[a-z]{2}$/i.test(code)) return "";
  return String.fromCodePoint(...[...code.toUpperCase()].map((c) => 0x1f1e6 + c.charCodeAt(0) - 65));
}

function speed(bytes: number | undefined): string {
  const b = bytes ?? 0;
  if (b >= 1024 * 1024) return `${(b / 1024 / 1024).toFixed(1)} MB/s`;
  if (b >= 1024) return `${Math.round(b / 1024)} KB/s`;
  return `${Math.round(b)} B/s`;
}

function uptime(since: number | undefined): string {
  if (!since) return "";
  const s = Math.max(0, Math.floor((Date.now() - since) / 1000));
  const hh = Math.floor(s / 3600);
  const mm = Math.floor((s % 3600) / 60);
  const ss = s % 60;
  const two = (n: number) => String(n).padStart(2, "0");
  return hh > 0 ? `${hh}:${two(mm)}:${two(ss)}` : `${two(mm)}:${two(ss)}`;
}

function pingText(state: State, ms: number | null): string {
  if (ms === null || ms === undefined) return "";
  if (ms === -2) return " · …";
  if (ms < 0) return " · " + tr(state, "нет ответа", "no reply");
  return ` · ${ms} ${tr(state, "мс", "ms")}`;
}

function Content() {
  useAutomaticPluginUpdate();
  const [state, setState] = useState<State>();
  const [servers, setServers] = useState<Servers>();
  const [busy, setBusy] = useState(false);
  const [tab, setTab] = useState("vpn");
  const [actionError, setActionError] = useState("");
  const alive = useRef(true);

  const load = async (withServers: boolean) => {
    try {
      const next = await getState();
      if (!alive.current) return;
      setState(next);
      if (withServers && next.running) {
        const list = await getServers();
        if (alive.current) setServers(list);
      }
    } catch (error) {
      if (alive.current) setState({ available: true, running: false, error: String(error) });
    }
  };

  useEffect(() => {
    alive.current = true;
    load(true);
    // While the menu is open: state every second, the list (pings) every few.
    let tick = 0;
    const timer = setInterval(() => load(++tick % 3 === 0), 1000);
    return () => {
      alive.current = false;
      clearInterval(timer);
    };
  }, []);

  const run = async (action: () => Promise<State>, reloadServers = false) => {
    setBusy(true);
    setActionError("");
    try {
      const next = await action();
      if (!alive.current) return;
      setState({ ...next, available: true, running: true });
      if (reloadServers) {
        const list = await getServers();
        if (alive.current) setServers(list);
      }
    } catch (error) {
      if (alive.current) setActionError(String(error));
    } finally {
      if (alive.current) setBusy(false);
    }
  };

  if (!state) {
    return (
      <PanelSection>
        <PanelSectionRow>
          <Field label="LimCore">…</Field>
        </PanelSectionRow>
      </PanelSection>
    );
  }

  if (!state.available) {
    return (
      <PanelSection>
        <PanelSectionRow>
          <Field label="LimCore" description="Install LimCore in Desktop Mode first (the AppImage from limcore.cc), then come back. / Сначала установите LimCore в режиме рабочего стола." />
        </PanelSectionRow>
      </PanelSection>
    );
  }

  const on = state.state === "connected" || state.state === "connecting";
  const displayState = { ...state, error: actionError || state.error };
  const statusText =
    state.state === "connected"
      ? tr(state, "Подключено", "Connected")
      : state.state === "connecting"
        ? tr(state, "Подключение…", "Connecting…")
        : state.state === "disconnecting"
          ? tr(state, "Отключение…", "Disconnecting…")
          : tr(state, "Отключено", "Disconnected");

  const options: DropdownOption[] = [];
  const multipleGroups = (servers?.groups.length ?? 0) > 1;
  for (const group of servers?.groups ?? []) {
    const entries = group.servers.map((s) => ({
      data: s.id,
      label: `${flagEmoji(s.flag)} ${s.name}${pingText(state, s.ping)}`.trim(),
    }));
    if (multipleGroups) options.push({ label: group.title, options: entries });
    else options.push(...entries);
  }

  const vpn = (
    <>
      <CrashPrompt state={displayState} busy={busy} run={run} />
      <PanelSection>
        <PanelSectionRow>
          <ToggleField
            label="VPN"
            description={state.server ? `${statusText} · ${state.server}` : statusText}
            checked={on}
            disabled={busy || state.state === "disconnecting" || state.running === false}
            onChange={(value) => run(() => (value ? connect("") : disconnect()))}
          />
        </PanelSectionRow>
        {state.state === "connected" && (
          <PanelSectionRow>
            <Field label={uptime(state.since)} focusable={false}>
              ↓ {speed(state.down)} ↑ {speed(state.up)}
            </Field>
          </PanelSectionRow>
        )}
        {state.interceptor && (
          <>
            <PanelSectionRow>
              <Field
                description={tr(
                  state,
                  `Работает ${state.interceptor}: он перехватывает трафик и мешает VPN, соединение может пропадать.`,
                  `${state.interceptor} is running: it intercepts traffic and interferes with the VPN, the connection may drop.`,
                )}
                focusable={false}
              />
            </PanelSectionRow>
            <PanelSectionRow>
              <ButtonItem layout="below" disabled={busy} onClick={() => run(stopInterceptors)}>
                {tr(state, `Завершить ${state.interceptor}`, `Stop ${state.interceptor}`)}
              </ButtonItem>
            </PanelSectionRow>
          </>
        )}
        {displayState.error && (
          <PanelSectionRow>
            <Field description={displayState.error} focusable={false} />
          </PanelSectionRow>
        )}
      </PanelSection>

      <PanelSection title={tr(state, "Сервер", "Server")}>
        {options.length > 0 ? (
          <PanelSectionRow>
            <DropdownItem
              rgOptions={options}
              selectedOption={servers?.selectedId ?? state.selectedId}
              strDefaultLabel={tr(state, "Выберите сервер", "Choose a server")}
              layout="below"
              childrenContainerWidth="max"
              disabled={busy}
              onChange={(option) => run(() => select(option.data as string))}
            />
          </PanelSectionRow>
        ) : (
          <PanelSectionRow>
            <Field
              description={tr(
                state,
                "Откройте LimCore в режиме рабочего стола и добавьте подписку или файл .conf для AmneziaWG или WireGuard.",
                "Open LimCore in Desktop Mode and add a subscription or import an AmneziaWG or WireGuard .conf file.",
              )}
              focusable={false}
            />
          </PanelSectionRow>
        )}
        <PanelSectionRow>
          <ButtonItem layout="below" disabled={busy || options.length === 0} onClick={() => run(ping, true)}>
            {tr(state, "Проверить задержку", "Test delay")}
          </ButtonItem>
        </PanelSectionRow>
        <PanelSectionRow>
          <ButtonItem layout="below" disabled={busy} onClick={() => run(refresh, true)}>
            {tr(state, "Обновить подписки", "Update subscriptions")}
          </ButtonItem>
        </PanelSectionRow>
      </PanelSection>
    </>
  );
  return <SectionNavigation activeSection={tab} onShowSection={setTab} label={tr(state, "Раздел", "Section")} sections={[
    { id: "vpn", label: "VPN", icon: <ShieldIcon />, content: vpn },
    { id: "apps", label: tr(state, "Приложения", "Apps"), icon: <AppsIcon />, content: <PerAppPanel state={displayState} busy={busy} run={run} /> },
    { id: "service", label: tr(state, "Служба VPN", "VPN service"), icon: <ServiceIcon />, content: <ServicePanel state={displayState} busy={busy} run={run} /> },
    { id: "support", label: tr(state, "Поддержка", "Support"), icon: <SupportIcon />, content: <FeedbackPanel state={displayState} busy={busy} run={run} /> },
  ]} />;
}

function AppsIcon() {
  return <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2}>
    <rect x="3" y="3" width="7" height="7" rx="1" /><rect x="14" y="3" width="7" height="7" rx="1" />
    <rect x="3" y="14" width="7" height="7" rx="1" /><rect x="14" y="14" width="7" height="7" rx="1" />
  </svg>;
}

function ServiceIcon() {
  return <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round">
    <path d="M12 3v12m-5-5 5 5 5-5M4 16v5h16v-5" />
  </svg>;
}

function SupportIcon() {
  return <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round">
    <path d="M7.9 20A9 9 0 1 0 4 16.1L2 22Z" /><path d="M12 8v4" /><path d="M12 16h.01" />
  </svg>;
}

function ShieldIcon() {
  return (
    <svg viewBox="0 0 24 24" width="1em" height="1em" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round">
      <path d="M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z" />
    </svg>
  );
}

export default definePlugin(() => ({
  name: "LimCore",
  titleView: <div className={staticClasses.Title}>LimCore</div>,
  content: <PanelErrorBoundary><Content /></PanelErrorBoundary>,
  icon: <ShieldIcon />,
}));
