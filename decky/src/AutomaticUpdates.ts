import { callable } from "@decky/api";
import { useEffect } from "react";

interface PluginUpdate { state: string; version?: string; url?: string; sha256?: string }
const getPluginUpdate = callable<[], PluginUpdate>("get_plugin_update");
const checkPluginUpdate = callable<[], PluginUpdate>("check_plugin_update");

/** Decky owns installation and its required confirmation; there are no update controls. */
export function useAutomaticPluginUpdate() {
  useEffect(() => {
    let alive = true;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const advance = async (release: PluginUpdate): Promise<void> => {
      if (!alive) return;
      if (release.state === "idle") return advance(await checkPluginUpdate());
      if (release.state === "checking") {
        timer = setTimeout(() => { void poll(); }, 1000);
        return;
      }
      if (release.state !== "available" || !release.url || !release.sha256 || !release.version) return;
      const loader = (globalThis as typeof globalThis & {
        DeckyBackend?: { call: (route: string, ...args: unknown[]) => Promise<unknown> };
      }).DeckyBackend;
      if (!loader) throw new Error("Decky Loader's plugin installer is unavailable");
      await loader.call("utilities/install_plugin", release.url, "LimCore", release.version, release.sha256, 2);
    };
    const poll = async () => {
      try { await advance(await getPluginUpdate()); }
      catch (error) { console.error("LimCore plugin update", error); }
    };
    void poll();
    return () => { alive = false; if (timer !== undefined) clearTimeout(timer); };
  }, []);
}
