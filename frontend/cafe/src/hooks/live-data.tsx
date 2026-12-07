import {createContext, useContext, useEffect, useState, type ReactNode} from "react";
import {useAppAuth} from "@/lib/auth";
import {useQueryClient} from "@tanstack/react-query";
import {basePath} from "@/lib/cafe";

const LiveContext = createContext("connecting");
/** One stream per mounted app, including admin/customer navigation. No replay claims. */
export function LiveData({children}: {children: ReactNode}) {
  const {userId, isLoaded} = useAppAuth();
  const qc = useQueryClient();
  const [status, setStatus] = useState("connecting");
  useEffect(() => {
    if (!isLoaded) return;
    let source: EventSource | undefined, timer: ReturnType<typeof setTimeout> | undefined;
    let stopped = false, attempt = 0, syncing = false, buffered = false;
    const versions = new Map<string, number>();
    const seen = new Set<string>();
    const resync = async () => {
      syncing = true; setStatus("resyncing");
      try {
        do {
          buffered = false;
          await qc.invalidateQueries({}, {throwOnError: true});
        } while (buffered && !stopped);
        if (!stopped) setStatus("connected");
      } catch {if (!stopped) setStatus("reconnecting");}
      finally {syncing = false;}
    };
    const open = () => {
      if (stopped) return;
      setStatus(navigator.onLine ? "reconnecting" : "offline");
      source = new EventSource(`${basePath}/api/events`, {withCredentials: true});
      source.addEventListener("connected", () => {attempt = 0; void resync();});
      for (const name of ["order.updated", "queue.updated", "menu.updated", "shop.updated", "diagram.updated"]) {
        source.addEventListener(name, (ev) => {
          try {
            const event = JSON.parse((ev as MessageEvent).data);
            if (typeof event.aggregateId !== "string" || typeof event.aggregateVersion !== "number") return;
            const key = `${name}:${event.aggregateId}`;
            if (seen.has(event.eventId) || event.aggregateVersion <= (versions.get(key) ?? 0)) return;
            seen.add(event.eventId); if (seen.size > 1000) seen.delete(seen.values().next().value!);
            versions.set(key, event.aggregateVersion);
            if (name === "diagram.updated") window.dispatchEvent(new CustomEvent("coffee-diagram-event", {detail: event}));
            if (syncing) buffered = true;
            else void qc.invalidateQueries();
          } catch {setStatus("resyncing"); void resync();}
        });
      }
      source.onerror = () => {
        source?.close();
        if (stopped) return;
        setStatus(navigator.onLine ? "reconnecting" : "offline");
        timer = setTimeout(open, Math.min(30_000, 500 * 2 ** Math.min(attempt++, 6)) + Math.random() * 500);
      };
    };
    open();
    return () => {stopped = true; source?.close(); clearTimeout(timer);};
  }, [isLoaded, userId, qc]);
  return <LiveContext.Provider value={status}>{children}</LiveContext.Provider>;
}
export const useLiveStatus = () => useContext(LiveContext);
