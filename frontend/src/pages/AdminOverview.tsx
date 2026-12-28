import type { AdminBankTransfer, AdminOrder, AdminOverview, OrderQueue } from "../api/admin";
import { money } from "./adminFormat";
import "./AdminOverview.css";

const paths = {
  orders: "M5 4h14v17l-3-2-4 2-4-2-3 2Z M9 9h6m-6 5h4",
  sales: "M3 18l7-7 4 4 7-9m-6 0h6v6",
  clock: "M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0ZM12 7v5l3 2",
  bank: "M2 9l10-6 10 6H2Zm3 3v6m5-6v6m4-6v6m5-6v6M2 21h20",
  issue: "M12 3 2 21h20L12 3Zm0 6v5m0 3v.3",
  shipping: "M3 6h11v11H8m-4 0H3V6m11 4h4l3 4v3h-1m-6 0h2M8 18a2 2 0 1 1-4 0 2 2 0 1 1 4 0Zm12 0a2 2 0 1 1-4 0 2 2 0 1 1 4 0Z",
  mail: "M3 5h18v14H3ZM3 6l9 7 9-7",
  box: "M12 2 3 7v10l9 5 9-5V7ZM3 7l9 5 9-5m-9 5v10M7.5 4.5l9 5",
  build: "M4 4h16v12H4Zm4 16h8m-4-4v4m-4-9V8m4 3V8m4 3V8",
  stock: "M3 4h18v4H3Zm2 4v12h14V8m-9 4h4",
  check: "m5 12 4 4L19 6",
  arrow: "M4 12h16m-6-6 6 6-6 6",
  refresh: "M20 11a8 8 0 0 0-14-4L3 10m0-6v6h6m-5 3a8 8 0 0 0 14 4l3-3m0 6v-6h-6",
};

export function AdminIcon({ name }: { name: keyof typeof paths }) {
  return <svg aria-hidden="true" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><path d={paths[name]} /></svg>;
}

const localTime = new Intl.DateTimeFormat("en-AU", {
  timeZone: "Australia/Melbourne", day: "numeric", month: "short", hour: "numeric", minute: "2-digit",
});
type Task = {
  label: string;
  count: number;
  icon: keyof typeof paths;
  priority: "urgent" | "review" | "routine";
  open: () => void;
  detail?: string;
};

export type Dashboard = {
  overview: AdminOverview;
  latest: AdminOrder[];
  bank: AdminBankTransfer[];
  updated: Date;
};

type Props = {
  data: Dashboard;
  onNavigate: (view: "custom-build-review" | "inventory") => void;
  onOrders: (queue: OrderQueue, status?: string) => void;
  onBank: () => void;
  onSystems: () => void;
  onOpen: (id: string) => void;
};

export default function Overview({ data, onNavigate, onOrders, onBank, onSystems, onOpen }: Props) {
  const { overview: stats, latest, bank } = data;
  const tasks: Task[] = [
    { label: "Check payments", count: stats.paymentIssues, icon: "issue", priority: "urgent", open: () => onOrders("PAYMENT") },
    { label: "Resolve delivery issues", count: stats.deliveryIssues, icon: "shipping", priority: "urgent", open: () => onOrders("DELIVERY") },
    { label: "Check missing invoices", count: stats.missingInvoices, icon: "orders", priority: "urgent", open: () => onOrders("MISSING_INVOICE") },
    { label: "Verify bank transfers", count: bank.length, icon: "bank", priority: "review", open: onBank },
    { label: "Review invoice emails", count: stats.invoiceEmailIssues, icon: "mail", priority: "review", open: () => onOrders("EMAIL") },
    { label: "Review custom builds", count: stats.customReviewsNeeded, icon: "build", priority: "review", open: () => onNavigate("custom-build-review"),
      detail: stats.oldestCustomReviewHours ? "Oldest " + stats.oldestCustomReviewHours + "h" : undefined },
    { label: "Prepare paid orders", count: stats.preparingOrders, icon: "box", priority: "routine", open: () => onOrders("PREPARING") },
    { label: "Check sold-out PCs", count: stats.featuredSystemsSoldOut, icon: "stock", priority: "routine", open: onSystems },
  ];
  const active = tasks.filter(task => task.count > 0);
  const total = active.reduce((sum, item) => sum + item.count, 0);
  return <div className="ops">
    <section className="ops-metrics" aria-label="Order summary">
      <button type="button" onClick={() => onOrders("TODAY")}>
        <span><AdminIcon name="orders" />Orders today</span><strong>{stats.ordersToday}</strong><AdminIcon name="arrow" />
      </button>
      <div><span><AdminIcon name="sales" />Sales today</span><strong>{money(stats.revenueTodayCents)}</strong></div>
      <button type="button" onClick={() => onOrders("ALL", "PENDING_PAYMENT")}>
        <span><AdminIcon name="clock" />Awaiting payment</span><strong>{stats.pendingPaymentOrders}</strong><AdminIcon name="arrow" />
      </button>
    </section>
    <div className="ops-layout">
      <section className="ops-panel ops-work" aria-label="Needs attention">
        <header><h2>Needs attention</h2><span className="ops-count">{total} {total === 1 ? "task" : "tasks"}</span></header>
        {active.map(task => <button className={"ops-task " + task.priority} type="button" key={task.label} onClick={task.open}>
          <span className="ops-symbol"><AdminIcon name={task.icon} /></span>
          <span>{task.label}{task.detail && <small>{task.detail}</small>}</span>
          <strong>{task.count}</strong><AdminIcon name="arrow" />
        </button>)}
        {!total && <div className="ops-empty"><span className="ops-symbol"><AdminIcon name="check" /></span>No tasks waiting.</div>}
      </section>
      <section className="ops-panel" aria-label="Latest orders">
        <header><h2>Latest orders</h2><button type="button" onClick={() => onOrders("ALL")}>View all <AdminIcon name="arrow" /></button></header>
        {latest.map(order => <button type="button" key={order.id} className="ops-recent" onClick={() => onOpen(order.id)}>
          <span>{order.orderReference}<small>{localTime.format(new Date(order.createdAt))}</small></span>
          <span className={"ops-state " + order.status}>{order.status === "PENDING_PAYMENT" ? "Unpaid" : order.status.replaceAll("_", " ").toLowerCase()}</span>
          <strong>{money(order.amountCents)}</strong>
        </button>)}
        {!latest.length && <div className="ops-empty">No orders yet.</div>}
      </section>
      <section className="ops-panel ops-stock" aria-label="Inventory watch">
        <header><h2>Inventory watch</h2><button type="button" onClick={() => onNavigate("inventory")}>Inventory <AdminIcon name="arrow" /></button></header>
        {stats.inventoryAlerts.map(item => <button className="ops-item" type="button" key={item.itemType + item.sku} onClick={item.itemType === "SYSTEM" ? onSystems : () => onNavigate("inventory")}>
          <span>{item.name}<small>{item.sku}</small></span>
          <strong className={item.availableQuantity <= 0 ? "ops-danger" : ""}>{item.availableQuantity <= 0 ? "Sold out" : item.availableQuantity + " left"}</strong>
        </button>)}
        {!stats.inventoryAlerts.length && <div className="ops-empty">No stock alerts.</div>}
      </section>
      <section className="ops-panel" aria-label="Recent activity">
        <header><h2>Recent activity</h2></header>
        {stats.recentActivity.map((item, index) => <div className="ops-item" key={item.occurredAt + index}>
          <span>{item.title}<small>{localTime.format(new Date(item.occurredAt))} · {item.detail}</small></span>
          {item.amountCents != null && <strong>{money(item.amountCents)}</strong>}
        </div>)}
        {!stats.recentActivity.length && <div className="ops-empty">No recent activity.</div>}
      </section>
    </div>
    <footer className="ops-note">Today in Melbourne · {stats.customRequestsToday} custom requests · {money(stats.rewardsAllocatedTodayCents)} in Founder discounts reserved or applied</footer>
  </div>;
}
