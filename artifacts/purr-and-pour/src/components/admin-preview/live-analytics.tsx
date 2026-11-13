import {useState} from "react";
import {useGetAnalytics} from "@workspace/api-client-react";
import {money} from "@/lib/cafe";
import {Feedback} from "./live-common";
import {SalesCharts} from "./live-charts";

/** Accessible tables use the exact canonical snapshot, including zeros. */
export function AnalyticsPanel() {
  const [start, setStart] = useState(""), [end, setEnd] = useState(""), [least, setLeast] = useState(false);
  const q = useGetAnalytics({start: start || undefined, end: end || undefined});
  const a = q.data;
  const rankings = [...(a?.rankings ?? [])].sort((x, y) => (least ? x.units - y.units : y.units - x.units) || x.name.localeCompare(y.name));
  return <><div className="admin-view-head"><div><h1 className="admin-view-title">How the café’s humming</h1><p className="admin-view-subtitle">Snapshot-based operational sales—not a payment or refund ledger.</p></div></div>
    <div className="admin-content">
      <div className="admin-toolbar"><label>From<input className="admin-field" type="date" value={start} onChange={(e) => setStart(e.target.value)} aria-label="Analytics start date" /></label>
        <label>Before · exclusive<input className="admin-field" type="date" value={end} onChange={(e) => setEnd(e.target.value)} aria-label="Analytics end date" /></label>
        <button className="admin-btn" onClick={() => {setStart(""); setEnd("");}}>Shop today</button>
      </div><Feedback error={q.error} loading={q.isLoading} retry={() => {void q.refetch();}} />
      {a && <><p className="admin-subtle">{a.period.start} through before {a.period.end} · {a.timezone} · refreshed {new Date(a.generatedAt).toLocaleString()}</p><p className="admin-alert">{a.definitions}</p>
        {a.orderVolume === 0 && <p className="admin-alert">No non-practice orders in this period. No sample values are shown.</p>}
        <div className="admin-kpi-row">{[
          ["Gross item sales", money(a.grossItemSalesCents)], ["Paid sale orders", a.eligibleOrders], ["Units sold", a.unitsSold], ["Excluded tickets", a.excludedCount],
        ].map(([label, value]) => <div className="admin-kpi" key={label}><div className="admin-kpi-label">{label}</div><div className="admin-kpi-value font-number">{value}</div></div>)}</div>
        <p>{a.orderVolume} non-practice orders · {a.practiceCount} practice tickets excluded</p>
        <SalesCharts data={a} least={least} />
        <section className="admin-chart-card"><h2>{least ? "Least sold items" : "Best sellers"}</h2><button className="admin-btn" onClick={() => setLeast(!least)}>Show {least ? "best" : "least"} sellers</button>
          <table className="admin-live-table"><caption>Complete item ranking · zeros and archived items included</caption><thead><tr><th>Item</th><th>Current category</th><th>Units</th><th>Gross</th></tr></thead><tbody>{rankings.map((r) => <tr key={r.id}><td>{r.name}{r.id === "legacy-unknown" ? " (legacy unknown attribution)" : ""}</td><td>{r.category}</td><td>{r.units}</td><td>{money(r.salesCents)}</td></tr>)}</tbody></table>
        </section>
        <div className="admin-grid-two"><section className="admin-chart-card"><h2>Category mix · immutable snapshots</h2><table className="admin-live-table"><thead><tr><th>Category</th><th>Units</th><th>Gross</th></tr></thead><tbody>{a.categoryTotals.map((c) => <tr key={c.id}><td>{c.name}</td><td>{c.units}</td><td>{money(c.salesCents)}</td></tr>)}</tbody></table></section>
          <section className="admin-chart-card"><h2>Order status breakdown</h2><table className="admin-live-table"><thead><tr><th>Status</th><th>Orders</th></tr></thead><tbody>{a.statusCounts.map((c) => <tr key={c.label}><td>{c.label}</td><td>{c.orders}</td></tr>)}</tbody></table></section></div>
        <div className="admin-grid-two">{[["Order-time pattern · shop-local hour", a.byHour], ["Order volume · shop-local day", a.byDay]].map(([title, rows]) => <section className="admin-chart-card" key={title as string}><h2>{title as string}</h2><table className="admin-live-table"><thead><tr><th>Time</th><th>Orders</th></tr></thead><tbody>{(rows as typeof a.byHour).map((r) => <tr key={r.label}><td>{r.label}</td><td>{r.orders}</td></tr>)}</tbody></table></section>)}</div>
      </>}
    </div>
  </>;
}
