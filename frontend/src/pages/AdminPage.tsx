import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import {
  downloadAdminInvoice,
  confirmAdminBankTransfer,
  rejectAdminBankTransfer,
  fetchAdminBankTransfers,
  fetchAdminOrder,
  fetchAdminOrders,
  fetchAdminOverview,
  fetchAdminRewards,
  resendAdminInvoice,
  dispatchAdminOrder,
  markAdminOrderDelivered,
  resolveAdminDeliveryIssue,
  type AdminOrder,
  type AdminBankTransfer,
  type AdminOrderDetail,
  type OrderQueue,
  type AdminRewards,
} from "../api/admin";
import { authTokenKey, fetchCurrentUser, login, type AuthUser } from "../api/auth";
import { fetchConfiguratorCatalog, type ConfiguratorCatalog } from "../api/configurator";
import BrandLockup from "../components/BrandLockup";
import AdminInventoryWorkspace from "./AdminInventoryWorkspace";
import AdminCustomBuildReview from "./AdminCustomBuildReview";
import "./AdminPage.css";
import { money, queueLabels } from "./adminFormat";
import Overview, { AdminIcon, type Dashboard } from "./AdminOverview";

type AdminView = "overview" | "orders" | "custom-build-review" | "inventory" | "rewards";

const adminViews: AdminView[] = ["overview", "orders", "custom-build-review", "inventory", "rewards"];

function AdminPage() {
  const [user, setUser] = useState<AuthUser | null>(null);
  const [authReady, setAuthReady] = useState(() => !window.localStorage.getItem(authTokenKey));
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [authError, setAuthError] = useState<string | null>(null);
  const [authBusy, setAuthBusy] = useState(false);
  const [view, setView] = useState<AdminView>("overview");
  const [dashboard, setDashboard] = useState<Dashboard | null>(null);
  const [queue, setQueue] = useState<OrderQueue>("ALL");
  const [page, setPage] = useState(0);
  const [bankOnly, setBankOnly] = useState(false);
  const [refreshKey, setRefreshKey] = useState(0);
  const [unavailable, setUnavailable] = useState(false);
  const detailRequest = useRef(0);
  const [orders, setOrders] = useState<AdminOrder[]>([]);
  const [orderTotal, setOrderTotal] = useState(0);
  const [bankTransfers, setBankTransfers] = useState<AdminBankTransfer[]>([]);
  const [orderQuery, setOrderQuery] = useState("");
  const [orderStatus, setOrderStatus] = useState("");
  const [selectedOrder, setSelectedOrder] = useState<AdminOrderDetail | null>(null);
  const [rewards, setRewards] = useState<AdminRewards | null>(null);
  const [showSystems, setShowSystems] = useState(false);
  const [inventoryRefreshKey, setInventoryRefreshKey] = useState(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token) return;
    fetchCurrentUser(token)
      .then(setUser)
      .catch(() => window.localStorage.removeItem(authTokenKey))
      .finally(() => setAuthReady(true));
  }, []);

  const refreshAdminData = useCallback(async () => {
    setRefreshKey(key => key + 1);
    setInventoryRefreshKey(key => key + 1);
  }, []);

  useEffect(() => {
    if (user?.role !== "ADMIN") return;
    let current = true;
    const load = async () => {
      setLoading(true);
      setError(null);
      setUnavailable(false);
      try {
        if (view === "overview") {
          const [overview, orders, bank] = await Promise.all([
            fetchAdminOverview(), fetchAdminOrders("", "", 0, "ALL", 5), fetchAdminBankTransfers(),
          ]);
          if (![overview.preparingOrders, overview.deliveryIssues, overview.missingInvoices,
            overview.paymentIssues, overview.invoiceEmailIssues, overview.customReviewsNeeded].every(Number.isInteger)) {
            throw new Error("Order checks are incomplete. Refresh after the admin API is updated.");
          }
          if (current) setDashboard({ overview, latest: orders.items, bank, updated: new Date() });
        } else if (view === "orders") {
          const [result, transfers] = await Promise.all([
            bankOnly ? null : fetchAdminOrders(orderQuery, orderStatus, page, queue),
            queue === "ALL" && !orderStatus ? fetchAdminBankTransfers() : [],
          ]);
          if (!current) return;
          if (result && page > 0 && page * result.size >= result.total) {
            setPage(Math.max(0, Math.ceil(result.total / result.size) - 1));
            return;
          }
          setOrders(result?.items ?? []);
          setOrderTotal(result?.total ?? 0);
          setBankTransfers(transfers);
        } else if (view === "rewards") {
          const next = await fetchAdminRewards();
          if (current) setRewards(next);
        }
      } catch (requestError) {
        if (current) {
          setUnavailable(true);
          setError(requestError instanceof Error ? requestError.message : "Unable to load admin data");
        }
      } finally {
        if (current) setLoading(false);
      }
    };
    const timer = window.setTimeout(() => void load(), view === "orders" && orderQuery ? 220 : 0);
    return () => { current = false; window.clearTimeout(timer); };
  }, [user, view, refreshKey, page, orderQuery, orderStatus, queue, bankOnly]);

  function changeView(next: AdminView, filter: OrderQueue = "ALL", status = "", bank = false, systems = false) {
    setShowSystems(systems);
    detailRequest.current++;
    setSelectedOrder(null);
    setQueue(filter);
    setOrderQuery("");
    setOrderStatus(status);
    setPage(0);
    setBankOnly(bank);
    setError(null);
    setUnavailable(false);
    setLoading(true);
    setRefreshKey(key => key + 1);
    setView(next);
    window.scrollTo({ top: 0, behavior: "instant" });
  }

  async function handleLogin(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setAuthBusy(true);
    setAuthError(null);
    try {
      const response = await login({ email, password });
      window.localStorage.setItem(authTokenKey, response.accessToken);
      setUser(response.user);
      setPassword("");
    } catch (requestError) {
      setAuthError(requestError instanceof Error ? requestError.message : "Unable to sign in");
    } finally {
      setAuthBusy(false);
    }
  }

  async function openOrder(orderId: string) {
    const request = ++detailRequest.current;
    setError(null);
    try {
      const order = await fetchAdminOrder(orderId);
      if (request === detailRequest.current) setSelectedOrder(order);
    } catch (requestError) {
      if (request === detailRequest.current) setError(requestError instanceof Error ? requestError.message : "Unable to load order");
    }
  }

  function signOut() {
    window.localStorage.removeItem(authTokenKey);
    setUser(null);
    setDashboard(null);
    setOrders([]);
    setOrderTotal(0);
    setBankTransfers([]);
    setRewards(null);
    changeView("overview");
  }

  if (!authReady) return <div className="admin-centred"><span className="admin-loader" />Loading admin workspace</div>;
  if (!user) return <AdminLogin email={email} password={password} busy={authBusy} error={authError} onEmail={setEmail} onPassword={setPassword} onSubmit={handleLogin} />;
  if (user.role !== "ADMIN") return (
    <div className="admin-access-page">
      <BrandLockup />
      <div><span>JON. PC / Admin</span><h1>Access restricted.</h1><p>This workspace is available to authorised administrators.</p><a href="/#top">Return to JON. PC</a><button type="button" onClick={signOut}>Use another account</button></div>
    </div>
  );

  return (
    <div className="admin-shell">
      <aside className="admin-sidebar">
        <a href="/#top" className="admin-brand" aria-label="Return to JON. PC"><BrandLockup /></a>
        <span className="admin-workspace-label">Admin workspace</span>
        <nav aria-label="Admin navigation">
          {adminViews.map((item) => (
            <button className={view === item ? "active" : ""} type="button" aria-current={view === item ? "page" : undefined} onClick={() => changeView(item)} key={item}>
              <i />{title(item)}
            </button>
          ))}
          <label className="admin-more">
            More <svg aria-hidden="true" width="14" height="14" viewBox="0 0 16 16"><path d="m3 6 5 5 5-5" fill="none" stroke="currentColor" strokeWidth="2" /></svg>
            <select aria-label="More sections" value="" onChange={event => changeView(event.target.value as AdminView)}>
              <option value="" disabled>More sections</option>
              {adminViews.slice(2).map(item => <option key={item} value={item}>{title(item)}</option>)}
            </select>
          </label>
        </nav>
        <div className="admin-profile"><span>{initials(user.displayName)}</span><div><strong>{user.displayName}</strong><small>{user.email}</small></div><button type="button" onClick={signOut}>Sign out</button></div>
      </aside>

      <main className="admin-main">
        <header className="admin-topbar">
          <div><h1>{title(view)}</h1>{view === "overview" && <small>{dashboard && !unavailable
            ? "Updated " + dashboard.updated.toLocaleTimeString("en-AU", { timeZone: "Australia/Melbourne", hour: "numeric", minute: "2-digit" }) + " · Melbourne"
            : "Melbourne"}</small>}</div>
          <button className="admin-refresh" type="button" onClick={() => void refreshAdminData()} disabled={loading}>
            <AdminIcon name="refresh" />{loading ? "Updating…" : "Refresh"}
          </button>
        </header>
        {error && <div className="admin-error" role="alert">{error}</div>}
        {view === "overview" && !unavailable && (dashboard && !loading
          ? <Overview data={dashboard} onNavigate={changeView} onSystems={() => changeView("inventory", "ALL", "", false, true)} onOrders={(filter, status) => changeView("orders", filter, status)}
              onBank={() => changeView("orders", "ALL", "", true)} onOpen={openOrder} />
          : <EmptyState label="Checking orders and tasks…" />)}
        {view === "orders" && !unavailable && <Orders orders={orders} bankTransfers={bankTransfers} total={orderTotal}
          query={orderQuery} status={orderStatus} queue={queue} page={page} bankOnly={bankOnly} loading={loading}
          onPage={next => { setLoading(true); setPage(next); }}
          onQuery={value => { setLoading(true); setOrderQuery(value); setPage(0); }}
          onStatus={value => { setLoading(true); setOrderStatus(value); setPage(0); }}
          onReset={() => changeView("orders")} onOpen={openOrder} onRefresh={refreshAdminData} />}
        {selectedOrder && <OrderDrawer key={selectedOrder.id} order={selectedOrder} onClose={() => {
          setSelectedOrder(null);
          void refreshAdminData();
        }} />}
        {view === "custom-build-review" && <AdminCustomBuildReview refreshKey={inventoryRefreshKey} />}
        {view === "inventory" && <AdminInventoryWorkspace key={String(showSystems)} refreshKey={inventoryRefreshKey} showSystems={showSystems} />}
        {view === "rewards" && <Rewards rewards={rewards} />}
      </main>
    </div>
  );
}

function AdminLogin({ email, password, busy, error, onEmail, onPassword, onSubmit }: { email: string; password: string; busy: boolean; error: string | null; onEmail: (value: string) => void; onPassword: (value: string) => void; onSubmit: (event: FormEvent<HTMLFormElement>) => void }) {
  return <div className="admin-login-page"><section><BrandLockup /><span className="admin-login-kicker">Admin workspace</span><h1>Operations, clearly.</h1><form onSubmit={onSubmit}><label>Email<input type="email" value={email} onChange={(event) => onEmail(event.target.value)} autoComplete="email" required /></label><label>Password<input type="password" value={password} onChange={(event) => onPassword(event.target.value)} autoComplete="current-password" required /></label>{error && <p role="alert">{error}</p>}<button type="submit" disabled={busy}>{busy ? "Signing in…" : "Sign in to admin"}<span>→</span></button></form><a href="/#top">← Return to JON. PC</a></section><div className="admin-login-visual"><span>JON. PC</span><strong>ADMIN</strong><small>ORDERS / INVENTORY / REWARDS</small></div></div>;
}

function Orders({ orders, bankTransfers, total, query, status, queue, page, bankOnly, loading, onQuery, onStatus, onPage, onOpen, onReset, onRefresh }: {
  orders: AdminOrder[]; bankTransfers: AdminBankTransfer[]; total: number; query: string; status: string;
  queue: OrderQueue; page: number; bankOnly: boolean; loading: boolean;
  onQuery: (value: string) => void; onStatus: (value: string) => void; onPage: (page: number) => void;
  onOpen: (id: string) => void; onReset: () => void; onRefresh: () => Promise<void>;
}) {
  const pages = Math.ceil(total / 25);
  return <>
    <div className="ops-filter-head">
      <h2>{bankOnly ? "Bank transfers" : queueLabels[queue]}</h2>
      {(bankOnly || queue !== "ALL" || status || query) && <button type="button" onClick={onReset}>View all orders</button>}
    </div>
    {queue === "PAYMENT" && <p className="ops-context">Check failed attempts, Stripe payments processing for over 30 minutes and payments awaiting reconciliation.</p>}
    {!loading && (bankOnly || (queue === "ALL" && !query && !status && bankTransfers.length > 0)) &&
      <BankTransferReview items={bankTransfers} onOpen={onOpen} onRefresh={onRefresh} />}
    {!bankOnly && <>
      <div className="admin-filters">
        <label>Search<input value={query} onChange={event => onQuery(event.target.value)} placeholder="Order, invoice, payment or customer" /></label>
        <label>Status<select value={status} onChange={event => onStatus(event.target.value)}>
          <option value="">All statuses</option><option>PENDING_PAYMENT</option><option>PAID</option>
          <option>REWARD_ELIGIBLE</option><option>CANCELLED</option><option>REFUNDED</option>
        </select></label>
      </div>
      {!loading && <><div className="admin-table-wrap"><table><thead><tr><th>Order</th><th>Customer</th><th>Total</th><th>Payment</th><th>Founder discount</th><th>Created</th></tr></thead><tbody>{orders.map((order) => <tr key={order.id} onClick={() => onOpen(order.id)}><td><button className="ops-order-link" type="button" onClick={event => { event.stopPropagation(); onOpen(order.id); }}>{order.orderReference}</button><Status value={order.status} />{order.invoiceNumber && <small>{order.invoiceNumber}</small>}</td><td>{order.customerName}<small>{order.customerReference}</small><small>{order.customerEmail}</small></td><td>{money(order.amountCents)}</td><td><Status value={order.paymentStatus ?? "NOT STARTED"} /><small>{order.paymentReference}</small></td><td><Status value={order.rewardStatus === "PROCESSING" ? "RESERVED" : order.rewardStatus === "PAID" ? "APPLIED" : "NONE"} /></td><td>{date(order.createdAt)}<small>View details →</small></td></tr>)}</tbody></table>
        {!orders.length && <EmptyState label="No matching orders" />}</div>
        <div className="ops-pager"><span>{total} {total === 1 ? "order" : "orders"}</span>
          {pages > 1 && <><button type="button" disabled={!page} onClick={() => onPage(page - 1)}>Previous</button>
            <span>{page + 1} / {pages}</span>
            <button type="button" disabled={page + 1 >= pages} onClick={() => onPage(page + 1)}>Next</button></>}
        </div>
      </>}
    </>}
    {loading && <EmptyState label="Loading orders…" />}
  </>;
}

function BankTransferReview({ items, onOpen, onRefresh }: { items: AdminBankTransfer[]; onOpen: (id: string) => void; onRefresh: () => Promise<void> }) {
  const [active, setActive] = useState<string | null>(null);
  const [reference, setReference] = useState("");
  const [receivedAt, setReceivedAt] = useState("");
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState<"confirm" | "reject" | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  async function confirm(paymentId: string) {
    if (!reference.trim()) { setActionError("Enter the ANZ transaction reference before confirming."); return; }
    if (!receivedAt) { setActionError("Enter the time ANZ received the funds."); return; }
    const received = new Date(receivedAt);
    if (Number.isNaN(received.getTime())) { setActionError("Enter a valid ANZ received time."); return; }
    setBusy("confirm"); setActionError(null);
    try {
      await confirmAdminBankTransfer(paymentId, { bankTransactionReference: reference, bankReceivedAt: received.toISOString(), reviewNote: note });
      setActive(null); setReference(""); setReceivedAt(""); setNote("");
      await onRefresh();
    } catch (requestError) {
      setActionError(requestError instanceof Error ? requestError.message : "Unable to confirm transfer");
    } finally { setBusy(null); }
  }
  async function reject(paymentId: string) {
    if (!note.trim()) { setActionError("Add an internal note before rejecting the transfer."); return; }
    setBusy("reject"); setActionError(null);
    try {
      await rejectAdminBankTransfer(paymentId, { reviewNote: note });
      setActive(null); setReference(""); setReceivedAt(""); setNote("");
      await onRefresh();
    } catch (requestError) {
      setActionError(requestError instanceof Error ? requestError.message : "Unable to reject transfer");
    } finally { setBusy(null); }
  }
  return <section className="admin-bank-review"><div className="admin-bank-review-head"><div><span>ANZ verification queue</span><strong>{items.length ? `${items.length} awaiting review` : "Queue clear"}</strong></div><small>Review oldest reports first · Monthly eligibility uses ANZ received time</small></div>{items.length === 0 ? <p className="admin-bank-empty"><i />Transferred orders will appear here for manual verification.</p> : <ol>{items.map((item, index) => <li key={item.paymentId}><button className="admin-bank-row" type="button" onClick={() => { const opening = active !== item.paymentId; setActive(opening ? item.paymentId : null); setReference(""); setReceivedAt(""); setNote(""); setActionError(null); }}><b>{String(index + 1).padStart(2, "0")}</b><div><strong>{item.orderReference}</strong><small>{item.customerName} · {item.customerEmail}</small></div><div><strong>{money(item.amountCents)}</strong><small>Submitted {dateTime(item.customerReportedAt)}</small></div><span>{active === item.paymentId ? "Close" : "Review"} →</span></button>{active === item.paymentId && <div className="admin-bank-confirm"><div className="admin-bank-reference"><span>Customer payment reference</span><strong>{item.paymentReference}</strong><button type="button" onClick={() => onOpen(item.orderId)}>Open order ↗</button></div><label>ANZ transaction reference<input value={reference} onChange={(event) => setReference(event.target.value)} maxLength={160} placeholder="Transaction ID shown in ANZ" /></label><label>Funds received in ANZ<input type="datetime-local" value={receivedAt} onChange={(event) => setReceivedAt(event.target.value)} /></label><label className="admin-bank-note">Internal note <small>Required only when rejecting</small><textarea value={note} onChange={(event) => setNote(event.target.value)} maxLength={500} /></label>{actionError && <p role="alert">{actionError}</p>}<div className="admin-bank-actions"><button className="admin-bank-reject-action" type="button" disabled={Boolean(busy)} onClick={() => void reject(item.paymentId)}>{busy === "reject" ? "Rejecting…" : "No matching funds"}</button><button className="admin-bank-confirm-action" type="button" disabled={Boolean(busy)} onClick={() => void confirm(item.paymentId)}>{busy === "confirm" ? "Confirming…" : "Confirm funds received"}<span>→</span></button></div><small className="admin-bank-warning">Match the exact discounted amount and payment reference in ANZ. Confirmation allocates stock, applies the reserved Founder place and issues the tax invoice.</small></div>}</li>)}</ol>}</section>;
}

function OrderDrawer({ order, onClose }: { order: AdminOrderDetail; onClose: () => void }) {
  const [catalog, setCatalog] = useState<ConfiguratorCatalog | null>(null);
  const answers = order.configuration.answers && typeof order.configuration.answers === "object"
    ? order.configuration.answers as Record<string, unknown> : {};
  const featured = typeof answers.systemSku === "string";
  useEffect(() => {
    if (featured) return;
    fetchConfiguratorCatalog().then(setCatalog).catch(() => {});
  }, [featured]);
  const featuredSpecs = ["CPU", "GPU", "Memory", "Storage", "Motherboard", "PSU", "Case", "Cooler"];
  const customSpecs = [
    ["cpuId", "Processor"], ["gpuId", "Graphics"], ["memoryId", "Memory"], ["storageId", "Storage"],
    ["motherboardId", "Motherboard"], ["psuId", "Power supply"], ["caseId", "Case"], ["coolingId", "Cooling"],
  ] as const;
  return <div className="admin-drawer-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}><aside className="admin-drawer" aria-label={`Order ${order.orderReference}`}><button className="admin-drawer-close" aria-label="Close order" type="button" onClick={onClose}>×</button><span>Order detail</span><h2>{order.orderReference}</h2><div className="admin-detail-grid"><div><small>Customer</small><strong>{order.customerName}</strong><p>{order.customerReference}</p><p>{order.customerEmail}</p></div><div><small>Total incl. GST</small><strong>{money(order.amountCents)}</strong><Status value={order.status} /></div></div>
    <DetailSection title={order.systems.length ? "Systems" : featured ? "Featured system" : "Selected configuration"}><dl><div><dt>Build request</dt><dd>{order.buildRequestReference ?? "—"}</dd></div>{order.systems.length ? order.systems.map((system) => <div key={system.sku}><dt>{system.quantity} × {system.sku}</dt><dd>{system.name} · {money(system.lineTotalCents)}</dd></div>) : featured ? <><div><dt>System</dt><dd>{String(answers.systemName ?? answers.systemSku)}</dd></div><div><dt>SKU</dt><dd>{String(answers.systemSku)}</dd></div>{featuredSpecs.filter((key) => answers[key]).map((key) => <div key={key}><dt>{key}</dt><dd>{String(answers[key])}</dd></div>)}</> : <>{customSpecs.filter(([key]) => order.configuration[key]).map(([key, label]) => { const id = String(order.configuration[key]); const name = catalog?.options[key.replace(/Id$/, "")]?.find((option) => option.id === id)?.label ?? id; return <div key={key}><dt>{label}</dt><dd>{name}</dd></div>; })}{Object.entries(answers).filter(([key, value]) => typeof value === "string" && value && key !== "cartCheckout").map(([key, value]) => <div key={key}><dt>{formatLabel(key)}</dt><dd>{String(value)}</dd></div>)}{!order.buildRequestReference && <p className="admin-muted">No product configuration is attached to this order.</p>}</>}</dl></DetailSection>
    <DetailSection title="Delivery details">{order.delivery ? <div className="admin-delivery-card"><small>{order.delivery.deliveryMethod === "PICKUP" ? "West Melbourne pickup" : "Melbourne delivery"}</small><strong>{order.delivery.recipientName}</strong><a href={`tel:${order.delivery.phone}`}>{order.delivery.phone}</a><address>{order.delivery.addressLine1}{order.delivery.addressLine2 && <><br />{order.delivery.addressLine2}</>}<br />{order.delivery.suburb} {order.delivery.state} {order.delivery.postcode}<br />Australia</address></div> : <p className="admin-delivery-missing">No delivery address is recorded for this order. Do not dispatch until the details are confirmed.</p>}</DetailSection>
    {order.fulfilment && <DetailSection title="Fulfilment"><AdminFulfilmentPanel order={order} /></DetailSection>}
    <DetailSection title="Payments">{order.payments.length === 0 ? <p className="admin-muted">No payment attempts.</p> : order.payments.map((payment) => <article className="admin-payment-row" key={payment.id}><div><strong>{payment.paymentReference}</strong><small>{payment.provider} / {date(payment.createdAt)}</small>{payment.providerPaymentId && <small>{payment.providerPaymentId}</small>}{payment.failureReason && <small>{payment.failureReason}</small>}{payment.bankReceivedAt && <small>ANZ received {dateTime(payment.bankReceivedAt)}</small>}</div><div><b>{money(payment.amountCents)}</b><Status value={payment.status} /></div></article>)}</DetailSection><DetailSection title="Tax invoice">{order.invoice ? <AdminInvoicePanel invoice={order.invoice} /> : <p className="admin-muted">No tax invoice issued.</p>}</DetailSection><DetailSection title="Founder discount">{order.reward ? <div className="admin-reward-detail"><strong>Monthly place #{String(order.reward.founderNumber).padStart(2, "0")}</strong><Status value={order.reward.status} /><div><span>{order.reward.rateBasisPoints / 100}% off</span><span>{money(order.reward.cashbackAmountCents)} saved</span></div></div> : <p className="admin-muted">No Founder discount for this order.</p>}</DetailSection><DetailSection title="Timeline"><ol className="admin-timeline"><li><i /><div><strong>Order created</strong><span>{dateTime(order.createdAt)}</span></div></li>{order.paidAt && <li><i /><div><strong>Payment confirmed</strong><span>{dateTime(order.paidAt)}</span></div></li>}{order.invoice && <li><i /><div><strong>Tax invoice issued</strong><span>{dateTime(order.invoice.issuedAt)}</span></div></li>}{order.reward?.paidAt && <li><i /><div><strong>Founder discount applied</strong><span>{dateTime(order.reward.paidAt)}</span></div></li>}</ol></DetailSection></aside></div>;
}

function AdminFulfilmentPanel({ order }: { order: AdminOrderDetail }) {
  const [fulfilment, setFulfilment] = useState(order.fulfilment);
  const [carrier, setCarrier] = useState("");
  const [trackingNumber, setTrackingNumber] = useState("");
  const [deliveredAt, setDeliveredAt] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  if (!fulfilment) return null;
  async function act(action: "dispatch" | "deliver" | "resolve") {
    setBusy(true); setError(null);
    try {
      if (action === "dispatch") setFulfilment(await dispatchAdminOrder(order.id, { carrier, trackingNumber }) as NonNullable<AdminOrderDetail["fulfilment"]>);
      if (action === "deliver") {
        const value = deliveredAt ? new Date(deliveredAt) : new Date();
        if (Number.isNaN(value.getTime())) throw new Error("Enter a valid delivered time.");
        setFulfilment(await markAdminOrderDelivered(order.id, value.toISOString()) as NonNullable<AdminOrderDetail["fulfilment"]>);
      }
      if (action === "resolve") setFulfilment(await resolveAdminDeliveryIssue(order.id) as NonNullable<AdminOrderDetail["fulfilment"]>);
    } catch (requestError) { setError(requestError instanceof Error ? requestError.message : "Unable to update fulfilment."); }
    finally { setBusy(false); }
  }
  return <div className="admin-fulfilment-card"><div className="admin-fulfilment-status"><Status value={fulfilment.status} />{fulfilment.trackingNumber && <span>{fulfilment.carrier} · {fulfilment.trackingNumber}</span>}</div>
    {order.delivery?.deliveryMethod === "DELIVERY" && ["PREPARING", "DISPATCHED"].includes(fulfilment.status) && <div className="admin-fulfilment-form"><label>Carrier<input value={carrier} onChange={(event) => setCarrier(event.target.value)} placeholder="Australia Post" /></label><label>Tracking number<input value={trackingNumber} onChange={(event) => setTrackingNumber(event.target.value)} /></label>{fulfilment.status === "PREPARING" && <><button type="button" disabled={busy || !carrier.trim() || !trackingNumber.trim()} onClick={() => void act("dispatch")}>Mark dispatched →</button><small>Use this when the parcel has been handed to the carrier and the tracking number is active.</small></>}</div>}
    {((order.delivery?.deliveryMethod === "PICKUP" && fulfilment.status === "PREPARING") || (order.delivery?.deliveryMethod === "DELIVERY" && fulfilment.status === "DISPATCHED")) && <div className="admin-fulfilment-form"><label>{order.delivery?.deliveryMethod === "PICKUP" ? "Collected at" : "Carrier delivered event"}<input type="datetime-local" value={deliveredAt} onChange={(event) => setDeliveredAt(event.target.value)} /></label><button type="button" disabled={busy || (order.delivery?.deliveryMethod === "DELIVERY" && !deliveredAt)} onClick={() => void act("deliver")}>Mark delivered / collected →</button>{order.delivery?.deliveryMethod === "DELIVERY" && <small>Enter the exact Delivered event time shown by the carrier. The customer’s 48-hour review period starts from this time.</small>}</div>}
    {fulfilment.status === "DELIVERED" && <p>Customer has 48 hours to confirm receipt or report an issue. Automatic confirmation: {fulfilment.autoConfirmAt ? dateTime(fulfilment.autoConfirmAt) : "—"}.</p>}
    {fulfilment.status === "ISSUE_REPORTED" && <div className="admin-fulfilment-issue"><strong>Customer report</strong><p>{fulfilment.issueSummary}</p><button type="button" disabled={busy} onClick={() => void act("resolve")}>Resolve and reopen 48-hour check →</button></div>}
    {fulfilment.status === "RECEIVED" && <p>Receipt confirmed {fulfilment.receivedAt ? dateTime(fulfilment.receivedAt) : ""}. The Founder discount was already applied at checkout.</p>}
    {error && <p className="admin-inline-error" role="alert">{error}</p>}</div>;
}

function AdminInvoicePanel({ invoice }: { invoice: NonNullable<AdminOrderDetail["invoice"]> }) {
  const [busy, setBusy] = useState<"download" | "resend" | null>(null);
  const [deliveryStatus, setDeliveryStatus] = useState(invoice.deliveryStatus ?? "PENDING");
  const [actionError, setActionError] = useState<string | null>(null);

  async function download() {
    setBusy("download"); setActionError(null);
    try { await downloadAdminInvoice(invoice.id, invoice.invoiceNumber); }
    catch (requestError) { setActionError(requestError instanceof Error ? requestError.message : "Unable to download invoice"); }
    finally { setBusy(null); }
  }

  async function resend() {
    setBusy("resend"); setActionError(null);
    try { setDeliveryStatus((await resendAdminInvoice(invoice.id)).deliveryStatus); }
    catch (requestError) { setActionError(requestError instanceof Error ? requestError.message : "Unable to resend invoice"); }
    finally { setBusy(null); }
  }

  return <div className="admin-invoice-card"><div className="admin-invoice-heading"><div><strong>{invoice.invoiceNumber}</strong><small>{date(invoice.issuedAt)}</small></div><Status value={invoice.status} /></div><div className="admin-invoice-values"><span>Subtotal<strong>{money(invoice.subtotalExGstCents)}</strong></span><span>GST<strong>{money(invoice.gstCents)}</strong></span><span>Total<strong>{money(invoice.totalCents)}</strong></span></div><div className="admin-invoice-actions"><span>Email <Status value={deliveryStatus} /></span><button type="button" onClick={download} disabled={busy !== null}>{busy === "download" ? "Preparing…" : "Download PDF ↓"}</button><button type="button" onClick={resend} disabled={busy !== null}>{busy === "resend" ? "Sending…" : "Resend email →"}</button></div>{actionError && <p className="admin-inline-error" role="alert">{actionError}</p>}</div>;
}

function Rewards({ rewards }: { rewards: AdminRewards | null }) {
  if (!rewards) return <EmptyState label="Loading rewards" />;
  return <><section className="admin-section-heading compact"><span>Founder 5% discount</span><h2>Monthly discount places.</h2></section><div className="admin-kpi-grid"><article><span>Places this month</span><strong>{rewards.campaign.confirmedPositions} / {rewards.campaign.maxPositions}</strong></article><article><span>Customer savings</span><strong>{money(rewards.campaign.committedCents)}</strong></article><article><span>Applied</span><strong>{money(rewards.campaign.paidCents)}</strong></article><article><span>Places remaining</span><strong>{rewards.campaign.availablePositions}</strong></article></div><p className="admin-reward-note">Places are reserved before payment and the discount is applied automatically when payment succeeds.</p><div className="admin-table-wrap"><RewardTable rewards={rewards} /></div></>;
}

function RewardTable({ rewards }: { rewards: AdminRewards }) {
  return <table><thead><tr><th>Monthly place</th><th>Order</th><th>Customer</th><th>Offer</th><th>Saved</th><th>Status</th></tr></thead><tbody>{rewards.commitments.map((item) => <tr key={item.id}><td><strong>#{String(item.founderNumber).padStart(2, "0")}</strong><small>{item.tierName}</small></td><td>{item.orderReference}<small>{money(item.purchaseAmountCents)}</small></td><td>{item.customerEmail}</td><td>{item.rateBasisPoints / 100}% off</td><td><strong>{money(item.cashbackAmountCents)}</strong></td><td><Status value={item.status === "PROCESSING" ? "RESERVED" : item.status === "PAID" ? "APPLIED" : "RELEASED"} />{item.paidAt && <small>{date(item.paidAt)}</small>}</td></tr>)}</tbody></table>;
}

function DetailSection({ title: sectionTitle, children }: { title: string; children: React.ReactNode }) { return <section className="admin-detail-section"><h3>{sectionTitle}</h3>{children}</section>; }
function Status({ value }: { value: string }) { const state = value.toLowerCase().replaceAll("_", "-").replaceAll(" ", "-"); return <span className={`admin-status ${state}`}>{value.replaceAll("_", " ")}</span>; }
function EmptyState({ label }: { label: string }) { return <div className="admin-empty">{label}</div>; }
function title(value: string) { return value === "custom-build-review" ? "Custom Build Review" : value === "rewards" ? "Founder Discount" : value.charAt(0).toUpperCase() + value.slice(1); }
function initials(value: string) { return value.split(/\s+/).slice(0, 2).map((part) => part[0]?.toUpperCase()).join(""); }
function date(value: string) { return new Intl.DateTimeFormat("en-AU", { day: "2-digit", month: "short", year: "numeric" }).format(new Date(value)); }
function dateTime(value: string) { return new Intl.DateTimeFormat("en-AU", { day: "2-digit", month: "short", hour: "2-digit", minute: "2-digit" }).format(new Date(value)); }
function formatLabel(value: string) { return value.replace(/([A-Z])/g, " $1").replace(/^./, (letter) => letter.toUpperCase()); }

export default AdminPage;
