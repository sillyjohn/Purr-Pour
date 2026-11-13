import {useMemo, useState} from "react";
import {useQueryClient} from "@tanstack/react-query";
import {useGetStaffOrders, useGetStaffOrder, useGetQueue, useOverrideOrderStatus, useMoveQueue, type Order} from "@workspace/api-client-react";
import {money, uuid} from "@/lib/cafe";
import {installOrder} from "@/lib/live-cache";
import {Badge, Feedback, LABELS, Modal, STATUSES} from "./live-common";

function OrderDetail({id, close}: {id: string; close: () => void}) {
  const detail = useGetStaffOrder(id);
  return <Modal title={`Ticket #${detail.data?.number ?? "…"}`} close={close}><Feedback error={detail.error} loading={detail.isLoading} />
    {detail.data && <><Badge order={detail.data} /><p>Placed: {new Date(detail.data.createdAt).toLocaleString()}</p>
      <p>First preparation: {detail.data.firstStartedAt ? new Date(detail.data.firstStartedAt).toLocaleString() : "Unknown / not started"}</p>
      <p>Latest ready: {detail.data.latestReadyAt ? new Date(detail.data.latestReadyAt).toLocaleString() : "Unknown / not ready"}</p>
      <p>Latest preparation: {detail.data.latestStartedAt ? new Date(detail.data.latestStartedAt).toLocaleString() : "Unknown / not started"}</p>
      <p>First ready: {detail.data.firstReadyAt ? new Date(detail.data.firstReadyAt).toLocaleString() : "Unknown / not ready"}</p>
      <p>Updated: {new Date(detail.data.updatedAt).toLocaleString()} · version {detail.data.version}</p>
      <ol>{detail.data.history.map((h) => <li key={h.version}><strong>{h.status}</strong> · {new Date(h.at).toLocaleString()}<br />{h.role} · {h.actor}<br />{h.reason} · version {h.version}<br />Request: {h.requestId}</li>)}</ol>
    </>}
  </Modal>;
}
function StatusEditor({order, close}: {order: Order; close: () => void}) {
  const [status, setStatus] = useState(order.status);
  const [reason, setReason] = useState("");
  const update = useOverrideOrderStatus();
  const qc = useQueryClient();
  const requestId = useMemo(uuid, [status, reason]);
  return <Modal title={`Update #${order.number}`} close={close}>
    <p>Complete means ready for pickup. No payment, refund or loyalty stamp is triggered.</p>
    <label className="admin-label">Status<select className="admin-field" value={status} onChange={(e) => setStatus(e.target.value as Order["status"])}>{STATUSES.map((s) => <option key={s} value={s}>{LABELS[s]}</option>)}</select></label>
    <label className="admin-label">Audit reason<textarea className="admin-field" maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} /></label>
    <Feedback error={update.error} retry={() => {void qc.invalidateQueries();}} />
    <button className="admin-btn admin-btn-hot" disabled={!reason.trim() || update.isPending} onClick={() => update.mutate({id: order.id, data: {status, reason, expectedVersion: order.version, requestId}}, {onSuccess: (saved) => {installOrder(qc, saved, true); void qc.invalidateQueries(); close();}})}>Save status</button>
    <p className="admin-subtle">If another operator changed this ticket, close and reopen after refreshing. Unsaved text stays here on failure.</p>
  </Modal>;
}
function Ticket({order, children}: {order: Order; children?: React.ReactNode}) {
  return <article className="admin-order-card" data-testid={`order-${order.id}`}>
    <div><div className="admin-order-name"><span className="font-number">#{order.number}</span> · {order.customerName}</div>
      <div className="admin-order-meta">{new Date(order.createdAt).toLocaleString()} · {money(order.totalCents)} · v{order.version}</div>
      <ul className="admin-order-lines">{order.lines.map((l, i) => <li key={i}>{l.quantity}× {l.name} · {l.temperature}, {l.milk}</li>)}</ul>
      {order.notes && <p className="admin-order-meta">{order.notes}</p>}<Badge order={order} />
    </div><div className="admin-order-tools">{children}</div>
  </article>;
}
export function OrdersPanel() {
  const [status, setStatus] = useState("all"), [search, setSearch] = useState("");
  const [cursor, setCursor] = useState<string | undefined>(), [past, setPast] = useState<(string | undefined)[]>([]);
  const [start, setStart] = useState(""), [end, setEnd] = useState("");
  const [edit, setEdit] = useState<Order | null>(null), [detail, setDetail] = useState<string | null>(null);
  const q = useGetStaffOrders({status, search, cursor, start: start ? `${start}T00:00:00Z` : undefined, end: end ? `${end}T00:00:00Z` : undefined});
  const reset = () => {setCursor(undefined); setPast([]);};
  return <><div className="admin-view-head"><div><h1 className="admin-view-title">The order book</h1><p className="admin-view-subtitle">Live tickets and searchable history. All four statuses are available to admins.</p></div></div>
    <div className="admin-content"><div className="admin-toolbar">
      <input className="admin-field" style={{maxWidth: 230}} aria-label="Search orders" placeholder="Name or ticket number" value={search} onChange={(e) => {setSearch(e.target.value); reset();}} maxLength={80} />
      <select className="admin-field" style={{width: 160}} aria-label="Order status filter" value={status} onChange={(e) => {setStatus(e.target.value); reset();}}>{["all", "active", "history", ...STATUSES].map((s) => <option key={s} value={s}>{s}</option>)}</select>
      <label>From UTC<input className="admin-field" type="date" value={start} onChange={(e) => {setStart(e.target.value); reset();}} /></label>
      <label>Before UTC<input className="admin-field" type="date" value={end} onChange={(e) => {setEnd(e.target.value); reset();}} /></label>
    </div><Feedback error={q.error} loading={q.isLoading} retry={() => {void q.refetch();}} />
      <div className="admin-board">{q.data?.items.map((o) => <Ticket key={o.id} order={o}><button className="admin-btn admin-btn-dark" onClick={() => setEdit(o)}>Set status</button><button className="admin-btn admin-btn-dark" onClick={() => setDetail(o.id)}>Details &amp; audit</button></Ticket>)}
        {q.data?.items.length === 0 && <p className="admin-empty">No matching tickets.</p>}</div>
      <div className="admin-toolbar"><button className="admin-btn" disabled={!past.length} onClick={() => {setCursor(past[past.length - 1]); setPast(past.slice(0, -1));}}>Previous</button><button className="admin-btn" disabled={!q.data?.nextCursor} onClick={() => {setPast([...past, cursor]); setCursor(q.data?.nextCursor ?? undefined);}}>Next page</button><span>50 tickets per page · UTC date filters</span></div>
    </div>{edit && <StatusEditor order={edit} close={() => setEdit(null)} />}{detail && <OrderDetail id={detail} close={() => setDetail(null)} />}</>;
}
export function QueuePanel() {
  const q = useGetQueue(), reorder = useMoveQueue(), qc = useQueryClient();
  const [edit, setEdit] = useState<Order | null>(null);
  const move = (index: number, direction: number) => {
    if (!q.data) return;
    const beforeOrderId = direction < 0 ? q.data.orders[index - 1].id : q.data.orders[index + 2]?.id ?? null;
    reorder.mutate({data: {orderId: q.data.orders[index].id, beforeOrderId, expectedQueueVersion: q.data.queueVersion, requestId: uuid()}}, {onSuccess: (saved) => {qc.setQueryData(q.queryKey, saved); void qc.invalidateQueries();}, onError: () => {void q.refetch();}});
  };
  return <><div className="admin-view-head"><div><h1 className="admin-view-title">On the rail</h1><p className="admin-view-subtitle">FIFO by default. Manual priority only—not pickup time slots.</p></div><span className="admin-pill">Revision {q.data?.queueVersion ?? "—"}</span></div>
    <div className="admin-content"><Feedback error={q.error || reorder.error} loading={q.isLoading} retry={() => {void q.refetch();}} />
      <div className="admin-board">{q.data?.orders.map((o, i) => <Ticket key={o.id} order={o}>
        <span className="admin-priority">#{i + 1} in line</span>
        <button className="admin-btn admin-btn-dark" aria-label={`Move order ${o.number} up`} disabled={i === 0 || reorder.isPending} onClick={() => move(i, -1)}>Up</button>
        <button className="admin-btn admin-btn-dark" aria-label={`Move order ${o.number} down`} disabled={i === (q.data?.orders.length ?? 0) - 1 || reorder.isPending} onClick={() => move(i, 1)}>Down</button>
        <button className="admin-btn admin-btn-dark" onClick={() => setEdit(o)}>Set status</button>
      </Ticket>)}{q.data?.orders.length === 0 && <p className="admin-empty">The rail is clear.</p>}</div>
      <p className="admin-subtle">Complete and cancelled tickets remain in history. Reopened tickets join the end.</p>
    </div>{edit && <StatusEditor order={edit} close={() => setEdit(null)} />}</>;
}
