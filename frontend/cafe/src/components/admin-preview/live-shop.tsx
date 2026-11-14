import {useState} from "react";
import {useQueryClient} from "@tanstack/react-query";
import {getGetShopQueryKey, useGetShop, useUpdateShop, type Shop} from "@workspace/api-client-react";
import {apiError} from "@/lib/cafe";

function SubtitleEditor({shop}: {shop: Shop}) {
  const qc = useQueryClient();
  const save = useUpdateShop();
  const [draft, setDraft] = useState<{subtitle: string; version: number} | null>(null);
  const [message, setMessage] = useState("");
  const subtitle = draft?.subtitle ?? shop.subtitle;
  const stale = draft !== null && draft.version !== shop.version;
  const valid = subtitle.trim().length > 0 && subtitle.length <= 80 && !/[\u0000-\u001f\u007f]/.test(subtitle);
  return <form className="admin-board space-y-4 p-5" onSubmit={(e) => {
    e.preventDefault();
    if (!valid || stale || save.isPending) return;
    setMessage("");
    save.mutate({data: {subtitle, expectedVersion: draft?.version ?? shop.version, requestId: crypto.randomUUID()}}, {
      onSuccess: (saved) => {
        qc.setQueryData(getGetShopQueryKey(), saved);
        setDraft(null);
        setMessage("Subtitle saved. Open café screens update automatically.");
        void qc.invalidateQueries({queryKey: getGetShopQueryKey()});
      },
      onError: () => {void qc.invalidateQueries({queryKey: getGetShopQueryKey()});},
    });
  }}>
    <label className="admin-label" htmlFor="shop-subtitle">Website subtitle</label>
    <input id="shop-subtitle" className="admin-field" value={subtitle} maxLength={80} required disabled={save.isPending}
      aria-describedby="subtitle-help" data-testid="input-shop-subtitle"
      onChange={(e) => {setDraft({subtitle: e.target.value, version: draft?.version ?? shop.version}); setMessage(""); save.reset();}} />
    <p id="subtitle-help">One line, 1–80 characters. Appears below Purra &amp; Pour. {subtitle.length}/80</p>
    {!valid && <p role="alert">Enter a nonblank subtitle of up to 80 characters without line breaks.</p>}
    {stale && <p role="alert">Another admin changed the subtitle. Your draft is preserved. Reload the saved subtitle before saving.</p>}
    {save.error && <p role="alert">{apiError(save.error)}</p>}
    {message && <p role="status" data-testid="status-subtitle-save">{message}</p>}
    <div className="flex flex-wrap gap-3">
      <button className="admin-btn admin-btn-hot" disabled={!valid || stale || !draft || save.isPending} data-testid="button-save-subtitle">{save.isPending ? "Saving…" : "Save subtitle"}</button>
      <button type="button" className="admin-btn" disabled={save.isPending} onClick={() => {setDraft(null); save.reset(); setMessage("");}}>Reload saved subtitle</button>
    </div>
  </form>;
}

export function ShopPanel() {
  const q = useGetShop();
  return <><div className="admin-view-head"><div><h1 className="admin-view-title">Café settings</h1><p className="admin-view-subtitle">Website text · saved in the café database</p></div></div>
    <div className="admin-content">
      {q.isLoading && <p role="status">Loading café settings…</p>}
      {q.error && <p role="alert">{apiError(q.error)} <button className="admin-btn" onClick={() => {void q.refetch();}}>Try again</button></p>}
      {q.data && <SubtitleEditor shop={q.data} />}
    </div></>;
}
