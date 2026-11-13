import {type ReactNode} from "react";
import {Dialog, DialogContent, DialogTitle, DialogDescription} from "@/components/ui/dialog";
import type {Order} from "@workspace/api-client-react";
import {apiError} from "@/lib/cafe";

export const STATUSES = ["placed", "inprogress", "complete", "cancelled"] as const;
export const LABELS = {placed: "Placed", inprogress: "In progress", complete: "Complete · ready for pickup", cancelled: "Cancelled"};
export function Feedback({error, loading, retry}: {error?: unknown; loading?: boolean; retry?: () => void}) {
  return <>{loading && <p role="status">Loading live café data…</p>}{!!error && <div className="admin-alert" role="alert">{typeof error === "string" ? error : apiError(error)} {retry && <button className="admin-btn" onClick={retry}>Refresh</button>}</div>}</>;
}
export function Modal({title, children, close}: {title: string; children: ReactNode; close: () => void}) {
  return <Dialog open onOpenChange={(open) => {if (!open) close();}}><DialogContent className="admin-prototype" style={{height: "auto", width: "min(95vw, 620px)", maxHeight: "90dvh", overflowY: "auto", background: "#f3ecd9"}}>
    <DialogTitle className="admin-view-title">{title}</DialogTitle><DialogDescription>Changes are saved to the café database.</DialogDescription>{children}
  </DialogContent></Dialog>;
}
export function Badge({order}: {order: Order}) {
  return <><span className={`admin-status admin-status-${order.status}`}>{LABELS[order.status]}</span>
    <span className="admin-tag">{order.practice ? "PRACTICE · do not make · no charge" : order.paymentStatus}</span>
    {order.legacyCollected && <span className="admin-tag">Legacy pickup recorded</span>}</>;
}
