import {Link, useLocation} from "wouter";
import {Coffee, ListOrdered, Menu, BarChart3, ShoppingBag, Settings2} from "lucide-react";
import {useGetQueue, useGetEventHealth} from "@workspace/api-client-react";
import {asset} from "@/lib/cafe";
import {useLiveStatus} from "@/hooks/live-data";
import {OrdersPanel, QueuePanel} from "./live-orders";
import {MenuPanel} from "./live-menu";
import {AnalyticsPanel} from "./live-analytics";
import {ShopPanel} from "./live-shop";
import "./admin.css";

type View = "orders" | "queue" | "menu" | "analytics" | "settings" | "customer" | "structure";
const NAV = [
  {id: "orders", label: "Orders", Icon: ShoppingBag},
  {id: "queue", label: "Queue", Icon: ListOrdered},
  {id: "menu", label: "Edit Menu", Icon: Menu},
  {id: "analytics", label: "Analytics", Icon: BarChart3},
  {id: "settings", label: "Settings", Icon: Settings2},
];
export default function AdminWorkspace({view, onSignOut}: {view: View; onSignOut: () => void}) {
  const [, navigate] = useLocation();
  const live = useLiveStatus();
  const queue = useGetQueue();
  const health = useGetEventHealth();
  return <div className="admin-prototype admin-logged-in">
    <header className="admin-header">
      <Link href="/" className="admin-brand" aria-label="Back to the café">
        <img className="admin-brand-mark" src={asset("/logo.svg")} alt="" />
        <div><div className="admin-brand-name">Purra &amp; Pour</div><div className="admin-brand-sub">NEIGHBORHOOD COFFEE · OPERATIONS</div></div>
      </Link>
      <span className="admin-flag" role="status">Live database · {live}{health.data && <> · {health.data.rabbitConfigured ? "RabbitMQ configured" : "Single-process practice updates"}{health.data.delivery.pending > 0 && <> · {health.data.delivery.pending} events pending ({health.data.delivery.oldestPendingSeconds}s)</>}</>}</span>
      <div className="admin-header-spacer" />
      <button className="admin-reset admin-header-light" onClick={onSignOut} data-testid="button-admin-signout">Sign out</button>
    </header>
    <div className="admin-shell">
      <aside className="admin-sidebar"><div className="admin-side-kicker">Behind the counter</div>
        <nav className="admin-nav" aria-label="Café operations">{NAV.map(({id, label, Icon}) =>
          <button key={id} aria-current={view === id ? "page" : undefined} onClick={() => navigate(`/admin/${id}`)} data-testid={`nav-${id}`}><Icon />{label}{id === "queue" && <span className="admin-count">{queue.data?.orders.length ?? "—"}</span>}</button>)}
          <Link href="/"><Coffee />View café</Link>
        </nav>
        <div className="admin-sidebar-bottom"><strong>MISO · BARISTA</strong><p>Practice tickets are labeled.<br />No charges or refunds.</p></div>
      </aside>
      <main className="admin-main">
        {view === "orders" && <OrdersPanel />}
        {view === "queue" && <QueuePanel />}
        {view === "menu" && <MenuPanel />}
        {view === "analytics" && <AnalyticsPanel />}
        {view === "settings" && <ShopPanel />}
        {(view === "customer" || view === "structure") && <div className="admin-content"><h1 className="admin-view-title">The café</h1><p>The customer window uses the same live menu and your own tickets only.</p><Link href="/" className="admin-btn admin-btn-hot">Open café</Link></div>}
      </main>
    </div>
    <nav className="admin-mobile-tabs" aria-label="Café views">{NAV.map(({id, label, Icon}) =>
      <button key={id} aria-current={view === id ? "page" : undefined} onClick={() => navigate(`/admin/${id}`)} data-testid={`mobile-nav-${id}`}><Icon /><span>{label}</span></button>)}<Link href="/"><Coffee /><span>Café</span></Link></nav>
  </div>;
}
