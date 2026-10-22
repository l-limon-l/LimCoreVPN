export type AppMode = "OFF" | "BYPASS" | "ON";

export interface State {
  available: boolean;
  running?: boolean;
  state?: "disconnected" | "connecting" | "connected" | "disconnecting";
  server?: string;
  selectedId?: string;
  error?: string;
  needsService?: boolean;
  since?: number;
  down?: number;
  up?: number;
  ru?: boolean;
  hasServers?: boolean;
  headless?: boolean;
  version?: string;
  interceptor?: string;
  perApp?: { mode: AppMode; lastMode: "BYPASS" | "ON"; apps: string[]; supported: boolean };
  updater?: {
    state: string;
    version: string;
    progress: number;
    error: string;
    notes: { ru?: string; en?: string };
    canInstall: boolean;
  };
  service?: { state: number; busy: boolean; error: string; canInstall: boolean };
  telemetry?: {
    enabled: boolean;
    usage: boolean;
    errors: ErrorReports;
    crashPending: boolean;
    logs: { state: "idle" | "sending" | "sent" | "failed"; code?: string; error?: string };
  };
}

export type ErrorReports = "ASK" | "ALWAYS" | "NEVER";

export type Run = (action: () => Promise<State>, reloadServers?: boolean) => Promise<void>;
export const tr = (state: State | undefined, ru: string, en: string) => (state?.ru ? ru : en);
