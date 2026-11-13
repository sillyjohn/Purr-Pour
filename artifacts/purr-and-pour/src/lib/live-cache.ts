import type {QueryClient} from "@tanstack/react-query";
import {
  getGetStaffOrderQueryKey, getGetOrderQueryKey, getGetQueueQueryKey,
  getGetAdminMenuQueryKey, getGetMenuQueryKey,
  type Order, type OrderPage, type QueueSnapshot, type MenuCatalog, type MenuItem,
} from "@workspace/api-client-react";

/** Install canonical writer responses before the cross-view freshness refetch. */
export function installOrder(qc: QueryClient, order: Order, staff: boolean) {
  qc.setQueryData(staff ? getGetStaffOrderQueryKey(order.id) : getGetOrderQueryKey(order.id), order);
  const path = staff ? "/api/staff/orders" : "/api/orders";
  qc.setQueriesData<OrderPage>({predicate: (query) => query.queryKey[0] === path}, (old) =>
    old ? {...old, items: old.items.map((o) => o.id === order.id ? order : o)} : old);
  if (staff) qc.setQueryData<QueueSnapshot>(getGetQueueQueryKey(), (old) => {
    if (!old) return old;
    const active = order.status === "placed" || order.status === "inprogress";
    const exists = old.orders.some((o) => o.id === order.id);
    const orders = old.orders.flatMap((o) => o.id !== order.id ? [o] : active ? [order] : []);
    if (active && !exists) orders.push(order);
    return {queueVersion: order.queueVersion, orders};
  });
}
export function installMenu(qc: QueryClient, item: MenuItem) {
  for (const [key, includeArchive] of [[getGetAdminMenuQueryKey(), true], [getGetMenuQueryKey(), false]] as const) {
    qc.setQueryData<MenuCatalog>(key, (old) => {
      if (!old) return old;
      let items = old.items.filter((i) => i.id !== item.id);
      if (includeArchive || !item.archived) items = [...items, item];
      return {revision: item.catalogRevision, items};
    });
  }
}
