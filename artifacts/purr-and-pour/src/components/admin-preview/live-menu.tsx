import {useMemo, useState} from "react";
import {useQueryClient} from "@tanstack/react-query";
import {useGetAdminMenu, useCreateMenuItem, useUpdateMenuItem, useArchiveMenuItem, type MenuItem, type MenuItemInput} from "@workspace/api-client-react";
import {money, uuid} from "@/lib/cafe";
import {installMenu} from "@/lib/live-cache";
import {Feedback, Modal} from "./live-common";

function Editor({item, currentVersion, close}: {item: MenuItem | null; currentVersion?: number; close: () => void}) {
  const [name, setName] = useState(item?.name ?? ""), [description, setDescription] = useState(item?.description ?? "");
  const [price, setPrice] = useState(item ? (item.priceCents / 100).toFixed(2) : "");
  const [category, setCategory] = useState<MenuItem["category"]>(item?.category ?? "coffee"), [available, setAvailable] = useState(item?.available ?? true);
  const create = useCreateMenuItem(), update = useUpdateMenuItem(), qc = useQueryClient();
  const [error, setError] = useState("");
  const cents = /^\d+(\.\d{1,2})?$/.test(price.trim()) ? Math.round(Number(price) * 100) : NaN;
  const requestId = useMemo(uuid, [name, description, price, category, available]);
  const valid = name.trim().length > 0 && Number.isInteger(cents) && cents >= 50 && cents <= 10000;
  const stale = !!item && currentVersion !== item.version;
  return <Modal title={item ? "Edit the chalkboard" : "Add a board favorite"} close={close}>
    {stale && <p className="admin-alert">This item changed elsewhere. Your draft is preserved. Close and reopen to load the current version before saving.</p>}
    <form onSubmit={(e) => {
      e.preventDefault(); if (!valid) {setError("Use a name and a price from $0.50 to $100.00 in whole cents."); return;}
      const data: MenuItemInput = {name: name.trim(), description, category, priceCents: cents, available, requestId};
      const options = {onSuccess: (saved: MenuItem) => {installMenu(qc, saved); void qc.invalidateQueries(); close();}};
      if (item) update.mutate({id: item.id, data: {...data, expectedVersion: item.version}}, options);
      else create.mutate({data}, options);
    }} className="space-y-3">
      <label className="admin-label">Name<input className="admin-field" required maxLength={80} value={name} onChange={(e) => setName(e.target.value)} data-testid="input-menu-name" /></label>
      <label className="admin-label">Description<textarea className="admin-field" maxLength={250} value={description} onChange={(e) => setDescription(e.target.value)} data-testid="input-menu-description" /></label>
      <div className="admin-modal-grid"><label className="admin-label">Price · dollars<input className="admin-field" inputMode="decimal" value={price} onChange={(e) => setPrice(e.target.value)} data-testid="input-menu-price" /></label>
        <label className="admin-label">Section<select className="admin-field" value={category} onChange={(e) => setCategory(e.target.value as MenuItem["category"])} data-testid="select-menu-category">{["coffee", "tea", "treats"].map((c) => <option key={c}>{c}</option>)}</select></label></div>
      <label><input type="checkbox" checked={available} onChange={(e) => setAvailable(e.target.checked)} /> Available</label>
      <Feedback error={create.error || update.error || error} />
      <button className="admin-btn admin-btn-hot" disabled={stale || create.isPending || update.isPending} data-testid="button-menu-editor-save">Save item</button>
    </form>
  </Modal>;
}
export function MenuPanel() {
  const q = useGetAdminMenu(), archive = useArchiveMenuItem(), update = useUpdateMenuItem(), qc = useQueryClient();
  const [editing, setEditing] = useState<MenuItem | "new" | null>(null), [target, setTarget] = useState<MenuItem | null>(null);
  const [showArchived, setShowArchived] = useState(false);
  const refresh = () => {void qc.invalidateQueries();};
  const saved = (item: MenuItem) => {installMenu(qc, item); refresh();};
  return <><div className="admin-view-head"><div><h1 className="admin-view-title">Chalkboard specials</h1><p className="admin-view-subtitle">Live catalog · revision {q.data?.revision ?? "—"}. Past tickets keep their original prices and categories.</p></div><button className="admin-btn admin-btn-hot" onClick={() => setEditing("new")} data-testid="button-add-menu-item">Add a menu item</button></div>
    <div className="admin-content"><div className="admin-toolbar"><button className="admin-btn" aria-pressed={showArchived} onClick={() => setShowArchived(!showArchived)}>Show archive</button><span>Sections: coffee, tea and treats</span></div>
      <Feedback loading={q.isLoading} error={q.error || archive.error || update.error} retry={() => {void q.refetch();}} />
      <div className="admin-grid-two">{(["coffee", "tea", "treats"] as const).map((category) => <section className="admin-board" key={category}>
        <h2 className="admin-board-title" style={{padding: 12}}>{category}</h2>
        {q.data?.items.filter((i) => i.category === category && (showArchived || !i.archived)).map((item) => <div className="admin-menu-row" key={item.id} data-testid={`row-menu-${item.id}`}>
          <div><div className="admin-menu-name">{item.name} <span className="font-number">{money(item.priceCents)}</span></div><div className="admin-menu-description">{item.description}</div><span className="admin-tag">{item.archived ? "Archived · history kept" : item.available ? "Available" : "86'd"}</span></div>
          {!item.archived && <div className="admin-menu-controls">
            <button className="admin-btn admin-btn-quiet admin-btn-small" disabled={update.isPending} onClick={() => update.mutate({id: item.id, data: {name: item.name, description: item.description, category: item.category, priceCents: item.priceCents, available: !item.available, expectedVersion: item.version, requestId: uuid()}}, {onSuccess: saved, onError: refresh})}>{item.available ? "86 it" : "Bring back"}</button>
            <button className="admin-btn admin-btn-quiet admin-btn-small" onClick={() => setEditing(item)} data-testid={`button-edit-menu-${item.id}`}>Edit</button>
            <button className="admin-btn admin-btn-danger admin-btn-small" onClick={() => setTarget(item)} data-testid={`button-archive-menu-${item.id}`}>Archive</button>
          </div>}
        </div>)}
      </section>)}</div>
    </div>
    {editing && <Editor item={editing === "new" ? null : editing} currentVersion={editing === "new" ? undefined : q.data?.items.find((i) => i.id === editing.id)?.version} close={() => setEditing(null)} />}
    {target && <Modal title={`Archive ${target.name}?`} close={() => setTarget(null)}><p>Hide from ordering without deleting historical sales or ticket snapshots.</p><Feedback error={archive.error} /><button className="admin-btn admin-btn-danger" disabled={archive.isPending} onClick={() => archive.mutate({id: target.id, data: {expectedVersion: target.version, requestId: uuid()}}, {onSuccess: (item) => {saved(item); setTarget(null);}})} data-testid="button-archive-confirm">Archive item</button></Modal>}
  </>;
}
