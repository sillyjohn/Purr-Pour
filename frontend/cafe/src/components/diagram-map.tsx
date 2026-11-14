import { useEffect, useMemo, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  getGetDiagramRunQueryKey,
  getListDiagramRunsQueryKey,
  useAcknowledgeDiagramRun,
  useGetDiagramRun,
  useGetMenu,
  useGetShop,
  useListDiagramRuns,
  useStartDiagramRun,
  type DiagramRun,
  type DiagramStep,
} from "@workspace/api-client-react";
import { Monitor, ShieldCheck, Server, Database, Radio, Play, Square, RotateCw, SkipForward } from "lucide-react";
import { Sheet, SheetContent, SheetDescription, SheetHeader, SheetTitle } from "@/components/ui/sheet";
import { useLiveStatus } from "@/hooks/live-data";
import { apiError, uuid } from "@/lib/cafe";
import "./diagram-map.css";

type Layer = DiagramStep["layer"];
const LAYERS: { id: Layer; label: string; sub: string; Icon: typeof Monitor }[] = [
  { id: "page", label: "Page", sub: "this browser", Icon: Monitor },
  { id: "gateway", label: "Node gateway", sub: "auth + session", Icon: ShieldCheck },
  { id: "server", label: "Java server", sub: "orders + rules", Icon: Server },
  { id: "database", label: "PostgreSQL", sub: "rows + versions", Icon: Database },
  { id: "services", label: "Services / SSE", sub: "events back out", Icon: Radio },
];
const POLL_MS = 2500;
const POLL_MAX = 24; // finite fallback, roughly one minute
const ms = (n: number) => (n < 1000 ? `${Math.round(n)} ms` : `${(n / 1000).toFixed(2)} s`);
const time = (s: string) => new Date(s).toLocaleTimeString("en-US", { hour: "numeric", minute: "2-digit", second: "2-digit" });
const httpStatus = (e: unknown) => (e && typeof e === "object" && "status" in e ? Number((e as { status: unknown }).status) || 0 : 0);
const finished = (r?: DiagramRun) => !!r && (r.status === "complete" || r.status === "failed" || r.status === "cancelled");

function sortSteps(r?: DiagramRun) {
  return [...(r?.steps ?? [])].sort((a, b) => +new Date(a.startedAt) - +new Date(b.startedAt));
}

export function DiagramMap({ open, onClose }: { open: boolean; onClose: () => void }) {
  const qc = useQueryClient();
  const live = useLiveStatus();
  const shop = useGetShop();
  const menu = useGetMenu();
  const runs = useListDiagramRuns({ query: { enabled: open, queryKey: getListDiagramRunsQueryKey() } });
  const start = useStartDiagramRun();
  const ack = useAcknowledgeDiagramRun();
  const replaying = useRef(false);

  const items = useMemo(() => (menu.data?.items ?? []).filter((m) => m.available), [menu.data]);
  const [itemId, setItemId] = useState("");
  const [qty, setQty] = useState("1");
  const [requestId, setRequestId] = useState(uuid);
  const [invalidRequestId, setInvalidRequestId] = useState(uuid);
  const [startErr, setStartErr] = useState("");
  const [selectedId, setSelectedId] = useState("");
  useEffect(() => { if (!itemId && items[0]) setItemId(items[0].id); }, [items, itemId]);
  useEffect(() => { if (!selectedId && runs.data?.items[0]) setSelectedId(runs.data.items[0].id); }, [runs.data, selectedId]);

  /* finite polling fallback: only while the selected run is unfinished and the stream is not connected */
  const pollCount = useRef(0);
  const [pollingGaveUp, setPollingGaveUp] = useState(false);
  useEffect(() => { pollCount.current = 0; setPollingGaveUp(false); }, [selectedId, live]);
  const detail = useGetDiagramRun(selectedId, {
    query: {
      enabled: open && !!selectedId,
      queryKey: getGetDiagramRunQueryKey(selectedId),
      refetchInterval: (q) => {
        const r = q.state.data as DiagramRun | undefined;
        const waiting = !finished(r) || (r?.status === "complete" && r.orderStatus !== "complete");
        if (!waiting || live === "connected") return false;
        if (pollCount.current >= POLL_MAX) { queueMicrotask(() => setPollingGaveUp(true)); return false; }
        pollCount.current += 1;
        return POLL_MS;
      },
    },
  });
  const run = detail.data;
  const polling = open && !!run && live !== "connected" && !pollingGaveUp && (!finished(run) || run.orderStatus !== "complete");

  /* real SSE receipts, dispatched by LiveData on diagram.updated */
  const sseSeen = useRef(new Set<string>());
  const acked = useRef(new Set<string>());
  const [sseTick, setSseTick] = useState(0);
  const selectedRef = useRef(selectedId);
  selectedRef.current = selectedId;
  const ackRef = useRef(ack.mutate);
  ackRef.current = ack.mutate;
  useEffect(() => {
    const onEvent = (e: Event) => {
      const d = (e as CustomEvent<{ aggregateId?: string; aggregateVersion?: number; data?: { orderStatus?: string } }>).detail;
      if (!d?.aggregateId) return;
      if (d.data?.orderStatus === "complete") sseSeen.current.add(d.aggregateId);
      setSseTick((t) => t + 1);
      void qc.invalidateQueries({ queryKey: getGetDiagramRunQueryKey(d.aggregateId) });
      void qc.invalidateQueries({ queryKey: getListDiagramRunsQueryKey() });
      if (!replaying.current && d.data?.orderStatus === "complete" && d.aggregateId === selectedRef.current && !acked.current.has(d.aggregateId)) {
        const id = d.aggregateId;
        acked.current.add(id);
        ackRef.current({ id }, {
          onSuccess: (saved) => { qc.setQueryData(getGetDiagramRunQueryKey(id), saved); void qc.invalidateQueries({ queryKey: getListDiagramRunsQueryKey() }); },
          onError: () => { acked.current.delete(id); },
        });
      }
    };
    window.addEventListener("coffee-diagram-event", onEvent);
    return () => window.removeEventListener("coffee-diagram-event", onEvent);
  }, [qc]);

  const startRun = (quantity: number, invalid: boolean) => {
    if (!itemId || !menu.data) return;
    setStartErr("");
    stopReplay();
    const rid = invalid ? invalidRequestId : requestId;
    start.mutate(
      { data: { menuItemId: itemId, quantity, catalogRevision: menu.data.revision, requestId: rid } },
      {
        onSuccess: (r) => {
          qc.setQueryData(getGetDiagramRunQueryKey(r.id), r);
          void qc.invalidateQueries({ queryKey: getListDiagramRunsQueryKey() });
          setSelectedId(r.id);
          if (invalid) setInvalidRequestId(uuid()); else setRequestId(uuid());
        },
        onError: (e) => {
          // a definite server answer frees the id; a network failure keeps it so a retry stays idempotent
          if (httpStatus(e)) { if (invalid) setInvalidRequestId(uuid()); else setRequestId(uuid()); }
          setStartErr(`${apiError(e)}${httpStatus(e) ? "" : " Retry reuses the same request id."}`);
          void qc.invalidateQueries({ queryKey: getListDiagramRunsQueryKey() });
        },
      },
    );
  };

  /* read-only replay of recorded timings */
  const reduced = useMemo(() => typeof window !== "undefined" && (window.matchMedia("(prefers-reduced-motion: reduce)").matches || document.documentElement.classList.contains("reduce-motion")), [open]);
  const [replay, setReplay] = useState<{ runId: string; idx: number } | null>(null);
  replaying.current = !!replay;
  const timer = useRef<number | undefined>(undefined);
  function stopReplay() { window.clearTimeout(timer.current); setReplay(null); }
  const steps = useMemo(() => sortSteps(run), [run]);
  useEffect(() => {
    if (!replay || reduced) return;
    if (replay.idx >= steps.length - 1) return;
    const cur = steps[replay.idx], next = steps[replay.idx + 1];
    const gap = Math.max(0, +new Date(next.startedAt) - +new Date(cur.startedAt));
    const wait = Math.min(6000, Math.max(1400, gap * 0.6 + 1200)); // slowed for reading, not a real duration
    timer.current = window.setTimeout(() => setReplay((r) => (r ? { ...r, idx: r.idx + 1 } : r)), wait);
    return () => window.clearTimeout(timer.current);
  }, [replay, steps, reduced]);
  useEffect(() => { if (replay && replay.runId !== selectedId) stopReplay(); }, [selectedId]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { if (!open) stopReplay(); }, [open]); // eslint-disable-line react-hooks/exhaustive-deps

  const visibleCount = replay ? replay.idx + 1 : steps.length;
  const current = replay ? steps[replay.idx] : steps.find((s) => s.state === "running") ?? (finished(run) ? undefined : steps[steps.length - 1]);
  const layerState = (l: Layer): string => {
    if (current?.layer === l) return "active";
    const mine = steps.slice(0, visibleCount).filter((s) => s.layer === l);
    if (!mine.length) return "idle";
    if (mine.some((s) => s.state === "failed")) return "failed";
    if (mine.every((s) => s.state === "skipped")) return "skipped";
    return "done";
  };
  const queueWait = run && steps[0] ? Math.max(0, +new Date(steps[0].startedAt) - +new Date(run.createdAt)) : 0;
  const prevRun = useMemo(() => {
    const list = runs.data?.items ?? [];
    const i = list.findIndex((r) => r.id === selectedId);
    return i >= 0 ? list[i + 1] : undefined;
  }, [runs.data, selectedId]);
  const itemName = (id: string) => menu.data?.items.find((m) => m.id === id)?.name ?? id;
  void sseTick;
  const receipt = !run ? "" : run.receiptAcknowledged
    ? "Final SSE receipt recorded by the server for this run."
    : run.orderStatus === "complete"
      ? sseSeen.current.has(run.id)
        ? ack.isPending ? "Final event received over SSE. Recording receipt..." : ack.isError ? `Final event received, receipt not recorded: ${apiError(ack.error)}` : "Final event received over SSE."
        : "Ready for pickup, shown from a restored snapshot. No final SSE event was received in this view."
      : "";
  const qtyNum = Number(qty);
  const qtyOk = qty !== "" && Number.isInteger(qtyNum) && qtyNum >= 0;

  return (
    <Sheet open={open} onOpenChange={(o) => !o && onClose()}>
      <SheetContent side="right" data-testid="drawer-diagram"
        className="chalkboard dm-sheet max-h-[100dvh] overflow-y-auto overscroll-contain border-y-0 border-r-0 p-0 pb-[env(safe-area-inset-bottom)] [&>button]:text-[hsl(var(--chalk-ink))] [&>button]:min-h-11 [&>button]:min-w-11">
        <div className="dm-wrap">
          <SheetHeader className="text-left">
            <p className="dm-kicker font-pixel">Back of house</p>
            <SheetTitle className="font-pixel text-3xl text-[hsl(var(--lamp))]">Diagram Map</SheetTitle>
            <SheetDescription className="font-chalk text-lg text-[hsl(var(--chalk-ink)/.7)]">
              One real practice order, traced hop by hop. No charge, no loyalty stamps. Demo orders move placed, in progress, ready for pickup on the server's own clock.
            </SheetDescription>
          </SheetHeader>

          <div className="mt-3 flex flex-wrap gap-3 text-sm font-pixel" data-testid="status-diagram-live">
            <span>Stream: <span className={live === "connected" ? "dm-ok" : "text-[hsl(var(--lamp))]"}>{live}</span></span>
            {polling && <span className="text-[hsl(var(--lamp))]">Polling snapshots every {POLL_MS / 1000}s (fallback, not SSE)</span>}
            {pollingGaveUp && <span className="dm-bad">Polling stopped after {POLL_MAX} tries. Use refresh.</span>}
          </div>

          {/* ---------- the map ---------- */}
          <div className="dm-map" role="list" aria-label="Request path">
            {LAYERS.map(({ id, label, sub, Icon }) => (
              <div key={id} role="listitem" className="dm-node font-pixel" data-state={layerState(id)} data-testid={`node-${id}`}>
                <div className="dm-chip"><Icon size={26} /></div>
                <div><div className="dm-node-label">{label}</div><div className="dm-node-sub font-sans">{sub}</div></div>
              </div>
            ))}
          </div>
          {current && <p className="mt-3 text-lg" aria-live="polite" data-testid="text-current-step"><span className="font-pixel text-[hsl(var(--lamp))]">{replay ? "Replay" : "Now"}:</span> {current.label}</p>}

          {/* ---------- start ---------- */}
          <section className="dm-section" aria-labelledby="dm-start">
            <h3 id="dm-start" className="dm-h font-pixel">Send an order down the line</h3>
            {menu.isLoading ? <div className="dm-skel" /> : menu.isError ? (
              <p role="alert">{apiError(menu.error)} <button className="dm-btn font-pixel ml-2" onClick={() => menu.refetch()}>Retry</button></p>
            ) : (
              <div className="dm-row">
                <label className="dm-field">Item
                  <select className="dm-select" value={itemId} onChange={(e) => { setItemId(e.target.value); setRequestId(uuid()); }} data-testid="select-diagram-item">
                    {items.map((m) => <option key={m.id} value={m.id}>{m.name}</option>)}
                  </select>
                </label>
                <label className="dm-field">Quantity (normal 1-10)
                  <input className="dm-select w-24" type="number" min={0} max={10} value={qty} onChange={(e) => { setQty(e.target.value); setRequestId(uuid()); }} data-testid="input-diagram-qty" />
                </label>
                <button className="dm-btn dm-btn-hot font-pixel" disabled={!qtyOk || !itemId || start.isPending} onClick={() => startRun(qtyNum, false)} data-testid="button-diagram-start">
                  <Play size={14} className="mr-1 inline" />{start.isPending ? "Sending..." : "Start practice run"}
                </button>
                <button className="dm-btn dm-btn-warn font-pixel" disabled={!itemId || start.isPending} onClick={() => startRun(0, true)} data-testid="button-diagram-invalid">
                  Test invalid quantity (0)
                </button>
              </div>
            )}
            <p className="dm-dim mt-2 text-base">The invalid test sends quantity 0 on purpose. The server rejects it and records a failed trace. No order is created. Your quantity above is kept.</p>
            {startErr && <p role="alert" className="dm-bad mt-2 text-lg" data-testid="text-diagram-error">{startErr}</p>}
          </section>

          {/* ---------- selected run ---------- */}
          <section className="dm-section" aria-labelledby="dm-run">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <h3 id="dm-run" className="dm-h font-pixel">Trace</h3>
              <div className="flex flex-wrap gap-2">
                {replay ? (
                  <>
                    {reduced && <button className="dm-btn font-pixel" disabled={replay.idx >= steps.length - 1} onClick={() => setReplay({ ...replay, idx: replay.idx + 1 })} data-testid="button-replay-next"><SkipForward size={14} className="mr-1 inline" />Next hop</button>}
                    <button className="dm-btn font-pixel" onClick={stopReplay} data-testid="button-replay-stop"><Square size={14} className="mr-1 inline" />Stop replay</button>
                  </>
                ) : (
                  <button className="dm-btn font-pixel" disabled={!finished(run) || !steps.length} onClick={() => run && setReplay({ runId: run.id, idx: 0 })} data-testid="button-replay">
                    <Play size={14} className="mr-1 inline" />Replay slowly
                  </button>
                )}
                <button className="dm-btn font-pixel" disabled={!selectedId || detail.isFetching} onClick={() => detail.refetch()} aria-label="Refresh snapshot" data-testid="button-diagram-refresh"><RotateCw size={14} /></button>
              </div>
            </div>
            {replay && <p className="dm-banner" role="status">Read-only replay of recorded timings, slowed for reading. Replay never places an order or changes its status.</p>}
            {!selectedId ? (
              <p className="dm-dim py-6 text-center text-lg">No runs yet. Start one above and watch it travel.</p>
            ) : detail.isLoading ? (
              <div className="space-y-2">{[0, 1, 2, 3].map((i) => <div key={i} className="dm-skel" />)}</div>
            ) : detail.isError ? (
              <p role="alert">{apiError(detail.error)} <button className="dm-btn font-pixel ml-2" onClick={() => detail.refetch()}>Retry</button></p>
            ) : run ? (
              <>
                <div className="mb-2 flex flex-wrap gap-x-4 gap-y-1 text-lg" data-testid="text-diagram-run">
                  <span>{run.input.quantity}x {itemName(run.input.menuItemId)}</span>
                  <span className={run.status === "failed" ? "dm-bad" : run.status === "complete" ? "dm-ok" : "text-[hsl(var(--lamp))]"}>{run.status}</span>
                  {run.orderNumber ? <span>Order #{run.orderNumber} · {run.orderStatus === "complete" ? "ready for pickup" : run.orderStatus}</span> : <span className="dm-dim">no order created</span>}
                  <span className="dm-dim">v{run.version}</span>
                </div>
                {prevRun && (prevRun.input.quantity !== run.input.quantity || prevRun.input.menuItemId !== run.input.menuItemId) && (
                  <p className="dm-dim text-base">Previous run: {prevRun.input.quantity}x {itemName(prevRun.input.menuItemId)} ({prevRun.status}).</p>
                )}
                {queueWait > 0 && <p className="text-base text-[hsl(var(--lamp)/.85)]">Queued {ms(queueWait)} before the first hop started.</p>}
                <ol className="dm-steps mt-2">
                  {steps.map((s, i) => {
                    const prevEnd = i > 0 ? +new Date(steps[i - 1].startedAt) + steps[i - 1].durationMs : 0;
                    const gap = i > 0 ? +new Date(s.startedAt) - prevEnd : 0;
                    return (
                      <li key={s.id} className="dm-step" data-hidden={i >= visibleCount} data-current={replay ? i === replay.idx : false} data-testid={`row-step-${s.id}`}>
                        {gap > 250 && <span className="dm-wait">waited {ms(gap)} between hops</span>}
                        <span className="dm-tag font-pixel">{LAYERS.find((l) => l.id === s.layer)?.label}</span>
                        <span>
                          {s.label}
                          <span className="dm-dim block text-sm">{s.state === "skipped" ? `Skipped, not contacted. ${s.result}` : s.result} · {time(s.startedAt)}</span>
                        </span>
                        <span className={`font-number text-lg ${s.state === "failed" ? "dm-bad" : s.state === "skipped" ? "dm-dim" : s.state === "running" ? "text-[hsl(var(--lamp))]" : "dm-ok"}`}>
                          {s.state === "running" ? "running" : s.state === "skipped" ? "skipped" : ms(s.durationMs)}
                        </span>
                      </li>
                    );
                  })}
                </ol>
                {receipt && <p className="dm-banner" role="status" data-testid="text-diagram-receipt">{receipt}</p>}
              </>
            ) : null}
          </section>

          {/* ---------- outside services ---------- */}
          <section className="dm-section" aria-labelledby="dm-svc">
            <h3 id="dm-svc" className="dm-h font-pixel">Outside services</h3>
            <div className="dm-svc">
              <div data-testid="status-stripe"><p className="font-pixel">Stripe</p><p className="dm-dim">Disabled for practice runs. Never contacted, never charged.</p></div>
              <div data-testid="status-rabbit"><p className="font-pixel">RabbitMQ</p><p className={shop.data?.rabbitEnabled ? "dm-ok" : "dm-dim"}>{shop.isLoading ? "Checking..." : shop.data?.rabbitEnabled ? "Connected per shop config." : "Not connected."}</p></div>
              <div data-testid="status-sse"><p className="font-pixel">SSE stream</p><p className={live === "connected" ? "dm-ok" : "dm-dim"}>{live === "connected" ? "Connected. Updates push to this page." : `${live}. Snapshots refetch on reconnect.`}</p></div>
            </div>
          </section>

          {/* ---------- history ---------- */}
          <section className="dm-section" aria-labelledby="dm-hist">
            <h3 id="dm-hist" className="dm-h font-pixel">Your last runs</h3>
            {runs.isLoading ? <div className="space-y-2">{[0, 1, 2].map((i) => <div key={i} className="dm-skel" />)}</div>
              : runs.isError ? <p role="alert">{apiError(runs.error)} <button className="dm-btn font-pixel ml-2" onClick={() => runs.refetch()}>Retry</button></p>
              : !runs.data?.items.length ? <p className="dm-dim">Nothing on the rail yet.</p>
              : (
                <div className="dm-hist">
                  {runs.data.items.map((r) => (
                    <button key={r.id} aria-pressed={r.id === selectedId} onClick={() => setSelectedId(r.id)} data-testid={`button-run-${r.id}`}>
                      <span>{r.input.quantity}x {itemName(r.input.menuItemId)}{r.orderNumber ? ` · #${r.orderNumber}` : ""}</span>
                      <span className={`font-pixel text-sm ${r.status === "failed" ? "dm-bad" : r.status === "complete" ? "dm-ok" : ""}`}>{r.status} · {time(r.createdAt)}</span>
                    </button>
                  ))}
                </div>
              )}
          </section>
        </div>
      </SheetContent>
    </Sheet>
  );
}
