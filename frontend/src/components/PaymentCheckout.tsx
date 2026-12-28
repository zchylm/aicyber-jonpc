import { useEffect, useState } from "react";
import type { AuthUser } from "../api/auth";
import { authTokenKey, fetchCurrentUser, sendEmailVerification } from "../api/auth";
import { closePayment, completeMockPayment, createBankTransfer, createMockPayment, createStripePayment, downloadInvoicePdf, fetchBankTransfer, fetchDeliveryDetails, fetchStripePayment, reportBankTransfer, saveDeliveryDetails, type BankTransferPayment, type DeliveryDetails, type MockPayment, type StripePayment } from "../api/payments";
import { bankTransferEnabled, stripeEnabled, stripeTestMode } from "../config/runtime";
import { useHistoryPanel } from "../hooks/useHistoryPanel";
import "./PaymentCheckout.css";

type PaymentCheckoutProps = {
  user: AuthUser | null;
  onUserChange: (user: AuthUser) => void;
};

function stripeReturnFromUrl(): { result: "success" | "cancelled"; paymentId: string } | null {
  const params = new URLSearchParams(window.location.search);
  const result = params.get("stripe_result");
  const paymentId = params.get("stripe_payment");
  return (result === "success" || result === "cancelled") && paymentId
    ? { result, paymentId }
    : null;
}

function paymentConfirmed(reference: string | null) {
  if (reference) {
    window.sessionStorage.removeItem(`jonpc:stripe:${reference}`);
    window.sessionStorage.removeItem(`jonpc:bank-transfer:${reference}`);
    window.dispatchEvent(new CustomEvent("jonpc:checkout-committed", { detail: { requestReference: reference } }));
  }
  window.dispatchEvent(new CustomEvent("jonpc:order-requested"));
  window.dispatchEvent(new CustomEvent("jonpc:payment-completed"));
}

function PaymentCheckout({ user, onUserChange }: PaymentCheckoutProps) {
  const [initialStripeReturn, setInitialStripeReturn] = useState(stripeReturnFromUrl);
  const [isOpen, setIsOpen] = useState(Boolean(initialStripeReturn));
  const [requestReference, setRequestReference] = useState<string | null>(null);
  const [payment, setPayment] = useState<MockPayment | BankTransferPayment | StripePayment | null>(null);
  const [choosingPayment, setChoosingPayment] = useState(false);
  const [stripeReturn, setStripeReturn] = useState<"success" | "cancelled" | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [verificationBusy, setVerificationBusy] = useState(false);
  const [verificationMessage, setVerificationMessage] = useState<string | null>(null);
  const [restoringStripePayment, setRestoringStripePayment] = useState(Boolean(initialStripeReturn));
  const [editingPayment, setEditingPayment] = useState(false);
  const [transferAcknowledged, setTransferAcknowledged] = useState(false);
  const [delivery, setDelivery] = useState<DeliveryDetails>({ deliveryMethod: "DELIVERY", recipientName: "", phone: "", addressLine1: "", addressLine2: "", suburb: "", state: "VIC", postcode: "" });
  const [deliveryLoadedFor, setDeliveryLoadedFor] = useState<string | null>(null);
  const deliveryLoading = Boolean(isOpen && user?.emailVerified && requestReference && deliveryLoadedFor !== requestReference);
  const { open: openCheckoutPanel, close: closeCheckoutPanel, dismiss: dismissCheckoutPanel } = useHistoryPanel("checkout", isOpen, setIsOpen);

  useEffect(() => {
    const openCheckout = (event: Event) => {
      const reference = (event as CustomEvent<{ requestReference?: string }>).detail?.requestReference;
      if (!reference) return;
      if (!user) {
        window.dispatchEvent(new CustomEvent("jonpc:open-account"));
        return;
      }
      openCheckoutPanel();
      setInitialStripeReturn(null);
      setRestoringStripePayment(false);
      setRequestReference(reference);
      setEditingPayment(false);
      setPayment(null);
      setChoosingPayment(false);
      setStripeReturn(null);
      setError(null);
      setVerificationMessage(null);
      setTransferAcknowledged(false);
      setDeliveryLoadedFor(null);
      setDelivery({ deliveryMethod: "DELIVERY", recipientName: user.displayName ?? "", phone: "", addressLine1: "", addressLine2: "", suburb: "", state: "VIC", postcode: "" });
    };
    window.addEventListener("jonpc:open-checkout", openCheckout);
    return () => window.removeEventListener("jonpc:open-checkout", openCheckout);
  }, [openCheckoutPanel, user]);

  useEffect(() => {
    if (!initialStripeReturn || user?.emailVerified === undefined) return;
    if (!user.emailVerified) {
      openCheckoutPanel();
      return;
    }
    const { result, paymentId } = initialStripeReturn;
    let cancelled = false;
    const clean = new URL(window.location.href);
    clean.searchParams.delete("stripe_result");
    clean.searchParams.delete("stripe_payment");
    window.history.replaceState(window.history.state, "", clean);
    const restoreStripePayment = async () => {
      await Promise.resolve();
      if (cancelled) return;
      const token = window.localStorage.getItem(authTokenKey);
      if (!token) {
        setInitialStripeReturn(null);
        setRestoringStripePayment(false);
        setError("Sign in again to confirm this Stripe payment.");
        return;
      }
      setBusy(true);
      setError(null);
      setStripeReturn(result);
      openCheckoutPanel();
      try {
        const response = await fetchStripePayment(token, paymentId);
        if (cancelled) return;
        const savedRequestReference = window.sessionStorage.getItem(`jonpc:stripe-request:${paymentId}`);
        setPayment(response);
        setRequestReference(savedRequestReference);
        if (["SUCCEEDED", "FAILED", "CANCELLED"].includes(response.status) && savedRequestReference) {
          window.sessionStorage.removeItem(`jonpc:stripe:${savedRequestReference}`);
        }
        if (response.status === "SUCCEEDED") paymentConfirmed(savedRequestReference);
      } catch (requestError) {
        if (!cancelled) setError(requestError instanceof Error ? requestError.message : "Unable to confirm the Stripe payment.");
      } finally {
        if (!cancelled) {
          setBusy(false);
          setInitialStripeReturn(null);
          setRestoringStripePayment(false);
        }
      }
    };
    void restoreStripePayment();
    return () => { cancelled = true; };
  }, [initialStripeReturn, openCheckoutPanel, user?.emailVerified]);

  useEffect(() => {
    if (!isOpen || !user?.emailVerified || !requestReference || payment) return;
    const token = window.localStorage.getItem(authTokenKey);
    if (!token) return;
    let cancelled = false;
    void fetchDeliveryDetails(token, requestReference).then(async (saved) => {
      if (cancelled || !saved) return;
      const { activePaymentId, activeProvider, ...details } = saved;
      // The pickup address belongs to the shop, never autofill it as the customer's home.
      setDelivery(details.deliveryMethod === "PICKUP"
        ? { ...details, addressLine1: "", addressLine2: "", suburb: "", state: "VIC", postcode: "" }
        : { ...details, addressLine2: details.addressLine2 ?? "" });
      if (!activePaymentId) return;
      const current = activeProvider === "STRIPE"
        ? await fetchStripePayment(token, activePaymentId)
        : await fetchBankTransfer(token, activePaymentId);
      if (cancelled) return;
      if (activeProvider === "STRIPE") {
        window.sessionStorage.setItem(`jonpc:stripe-request:${activePaymentId}`, requestReference);
      }
      setPayment(current);
      if (current.status === "SUCCEEDED") paymentConfirmed(requestReference);
    }).catch((requestError) => {
      if (!cancelled) setError(requestError instanceof Error ? requestError.message : "Unable to load delivery address.");
    }).finally(() => { if (!cancelled) setDeliveryLoadedFor(requestReference); });
    return () => { cancelled = true; };
  }, [isOpen, requestReference, user?.emailVerified, payment]);

  useEffect(() => {
    if (!isOpen || !user || user.emailVerified) return;

    const refreshVerification = async () => {
      const token = window.localStorage.getItem(authTokenKey);
      if (!token) return;
      try {
        const currentUser = await fetchCurrentUser(token);
        if (currentUser.emailVerified) {
          setVerificationMessage(null);
          onUserChange(currentUser);
          window.dispatchEvent(new CustomEvent("jonpc:auth-refresh"));
        }
      } catch {
        // The normal checkout request will surface authentication failures.
      }
    };
    const refreshWhenVisible = () => {
      if (document.visibilityState === "visible") void refreshVerification();
    };
    const intervalId = window.setInterval(() => void refreshVerification(), 3000);
    window.addEventListener("focus", refreshVerification);
    document.addEventListener("visibilitychange", refreshWhenVisible);
    return () => {
      window.clearInterval(intervalId);
      window.removeEventListener("focus", refreshVerification);
      document.removeEventListener("visibilitychange", refreshWhenVisible);
    };
  }, [isOpen, onUserChange, user]);

  useEffect(() => {
    if (!isOpen) return;
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !busy) closeCheckoutPanel();
    };
    document.addEventListener("keydown", closeOnEscape);
    return () => document.removeEventListener("keydown", closeOnEscape);
  }, [busy, closeCheckoutPanel, isOpen]);

  useEffect(() => {
    if (!isOpen || !payment || payment.status !== "PROCESSING" || !isBankTransfer(payment)) return;
    const token = window.localStorage.getItem(authTokenKey);
    if (!token) return;
    let cancelled = false;
    const refresh = async () => {
      try {
        const response = await fetchBankTransfer(token, payment.paymentId);
        if (cancelled) return;
        setPayment(response);
        if (response.status === "SUCCEEDED") {
          window.dispatchEvent(new CustomEvent("jonpc:order-requested"));
          window.dispatchEvent(new CustomEvent("jonpc:payment-completed"));
        }
      } catch {
        // Keep the review screen stable; the user can reopen Orders to refresh later.
      }
    };
    const interval = window.setInterval(() => void refresh(), 5000);
    return () => { cancelled = true; window.clearInterval(interval); };
  }, [isOpen, payment]);

  const pendingStripeId = payment && isStripePayment(payment)
    && (payment.status === "PROCESSING" || (stripeReturn === "success" && payment.status === "CREATED"))
    ? payment.paymentId : null;

  useEffect(() => {
    if (!isOpen || !pendingStripeId) return;
    const token = window.localStorage.getItem(authTokenKey);
    if (!token) return;
    let cancelled = false;
    let attempts = 0;
    const refresh = async () => {
      try {
        const response = await fetchStripePayment(token, pendingStripeId);
        if (cancelled) return;
        setPayment(response);
        if (response.status === "SUCCEEDED") paymentConfirmed(requestReference);
        if (!["CREATED", "PROCESSING"].includes(response.status)) return;
      } catch {
        if (cancelled) return;
      }
      if (++attempts >= 12) {
        setError("Stripe is still confirming the payment. You can safely check My Orders in a moment.");
        return;
      }
      timer = window.setTimeout(refresh, 2000);
    };
    let timer = window.setTimeout(refresh, 2000);
    return () => { cancelled = true; window.clearTimeout(timer); };
  }, [isOpen, pendingStripeId, requestReference]);

  async function changeCheckout() {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token || !requestReference || !payment || payment.status !== "CREATED") return;
    setBusy(true);
    setError(null);
    try {
      await closePayment(token, payment.paymentId);
      window.sessionStorage.removeItem(`jonpc:stripe-request:${payment.paymentId}`);
      window.sessionStorage.removeItem(`jonpc:bank-transfer:${requestReference}`);
      window.sessionStorage.removeItem(`jonpc:stripe:${requestReference}`);
      setPayment(null);
      setEditingPayment(false);
      setDeliveryLoadedFor(null);
      setChoosingPayment(false);
      setTransferAcknowledged(false);
      setStripeReturn(null);
      window.dispatchEvent(new CustomEvent("jonpc:order-requested"));
    } catch (requestError) {
      setError(requestError instanceof Error ? requestError.message : "Unable to close this payment. Check My Orders.");
    } finally {
      setBusy(false);
    }
  }

  async function beginBankCheckout(reference: string, retry = false) {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token) {
      setError("Sign in again to continue to checkout.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const storageKey = `jonpc:${bankTransferEnabled ? "bank-transfer" : "mock-payment"}:${reference}`;
      const key = retry ? crypto.randomUUID() : window.sessionStorage.getItem(storageKey) ?? crypto.randomUUID();
      window.sessionStorage.setItem(storageKey, key);
      const response = bankTransferEnabled
        ? await createBankTransfer(token, reference, key)
        : await createMockPayment(token, reference, key);
      setPayment(response);
      if (response.status === "SUCCEEDED") paymentConfirmed(reference);
      if (["CANCELLED", "FAILED"].includes(response.status)) window.sessionStorage.removeItem(storageKey);
      setTransferAcknowledged(false);
    } catch (requestError) {
      setError(requestError instanceof Error ? requestError.message : "Unable to prepare checkout.");
    } finally {
      setBusy(false);
    }
  }

  async function beginStripeCheckout(reference: string, retry = false) {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token) {
      setError("Sign in again to continue to checkout.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const storageKey = `jonpc:stripe:${reference}`;
      const key = retry ? crypto.randomUUID() : window.sessionStorage.getItem(storageKey) ?? crypto.randomUUID();
      window.sessionStorage.setItem(storageKey, key);
      const response = await createStripePayment(token, reference, key);
      if (response.status === "SUCCEEDED") paymentConfirmed(reference);
      if (response.status === "CREATED" && !response.checkoutUrl) throw new Error("Stripe did not return a secure checkout page.");
      window.sessionStorage.setItem(`jonpc:stripe-request:${response.paymentId}`, reference);
      setStripeReturn(null);
      setPayment(response);
    } catch (requestError) {
      window.sessionStorage.removeItem(`jonpc:stripe:${reference}`);
      setError(requestError instanceof Error ? requestError.message : "Unable to prepare secure payment.");
    } finally {
      setBusy(false);
    }
  }

  async function confirmDelivery(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const phone = delivery.phone.replace(/[\s()-]/g, "");
    if (!/^(?:0[42378]\d{8}|\+61[42378]\d{8})$/.test(phone)) {
      setError("Enter an Australian mobile or landline number, such as 04xx xxx xxx or +61 4xx xxx xxx.");
      return;
    }
    const token = window.localStorage.getItem(authTokenKey);
    if (!token || !requestReference) return;
    setBusy(true);
    setError(null);
    try {
      await saveDeliveryDetails(token, requestReference, delivery);
      if (stripeEnabled || bankTransferEnabled) setChoosingPayment(true);
      else await beginBankCheckout(requestReference);
    } catch (requestError) {
      setError(requestError instanceof Error ? requestError.message : "Unable to confirm delivery address.");
    } finally {
      setBusy(false);
    }
  }

  async function resendVerification() {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token) return;
    setVerificationBusy(true);
    setVerificationMessage(null);
    try {
      await sendEmailVerification(token);
      setVerificationMessage("Verification email sent.");
    } catch (requestError) {
      setVerificationMessage(requestError instanceof Error ? requestError.message : "Unable to send verification email.");
    } finally {
      setVerificationBusy(false);
    }
  }

  async function complete(outcome: "SUCCEEDED" | "FAILED") {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token || !payment) return;
    setBusy(true);
    setError(null);
    try {
      const response = await completeMockPayment(token, payment.paymentId, outcome);
      setPayment(response);
      window.dispatchEvent(new CustomEvent("jonpc:order-requested"));
      if (response.status === "SUCCEEDED") {
        window.dispatchEvent(new CustomEvent("jonpc:checkout-committed", { detail: { requestReference } }));
        window.dispatchEvent(new CustomEvent("jonpc:payment-completed"));
      }
    } catch (requestError) {
      setError(requestError instanceof Error ? requestError.message : "Unable to complete payment.");
    } finally {
      setBusy(false);
    }
  }

  async function markTransferred() {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token || !payment || !isBankTransfer(payment) || !transferAcknowledged) return;
    setBusy(true);
    setError(null);
    try {
      setPayment(await reportBankTransfer(token, payment.paymentId));
      window.dispatchEvent(new CustomEvent("jonpc:checkout-committed", { detail: { requestReference } }));
      window.dispatchEvent(new CustomEvent("jonpc:order-requested"));
    } catch (requestError) {
      setError(requestError instanceof Error ? requestError.message : "Unable to submit the transfer for review.");
    } finally {
      setBusy(false);
    }
  }

  function viewRewards() {
    dismissCheckoutPanel();
    window.dispatchEvent(new CustomEvent("jonpc:open-rewards"));
  }

  function payLater() {
    dismissCheckoutPanel();
    window.dispatchEvent(new CustomEvent("jonpc:open-orders"));
  }

  async function downloadInvoice() {
    const token = window.localStorage.getItem(authTokenKey);
    if (!token || !payment?.invoiceId || !payment.invoiceNumber) return;
    setError(null);
    try {
      await downloadInvoicePdf(token, payment.invoiceId, payment.invoiceNumber);
    } catch (downloadError) {
      setError(downloadError instanceof Error ? downloadError.message : "Unable to download invoice.");
    }
  }

  if (!isOpen) return null;
  const editPayment = requestReference && stripeReturn !== "success" && !transferAcknowledged && !busy
    ? () => { setError(null); setEditingPayment(true); }
    : undefined;

  return (
    <div className="payment-backdrop" role="presentation" onMouseDown={(event) => { if (event.target === event.currentTarget && !busy) closeCheckoutPanel(); }}>
      <section className="payment-modal" role="dialog" aria-modal="true" aria-labelledby="payment-title">
        <button className="payment-close" type="button" onClick={closeCheckoutPanel} disabled={busy} aria-label="Close checkout">×</button>

        {restoringStripePayment && !user && (
          <div className="payment-verification">
            <span className="section-kicker">JON. PC / Checkout</span>
            <h2 id="payment-title">Check your payment.</h2>
            <p className="payment-intro">Sign in with the account you used at checkout. Check your payment status before trying to pay again.</p>
            <button className="button button-primary payment-primary" type="button" onClick={() => {
              dismissCheckoutPanel();
              window.dispatchEvent(new CustomEvent("jonpc:open-account"));
            }}>Sign in to check payment</button>
          </div>
        )}

        {user?.emailVerified && (restoringStripePayment || (deliveryLoading && !payment)) && (
          <div className="payment-loading" aria-live="polite"><i /> {restoringStripePayment ? "Confirming your secure payment..." : "Preparing your secure checkout..."}</div>
        )}

        {user && !user.emailVerified && (
          <div className="payment-verification" aria-live="polite">
            <span className="section-kicker">JON. PC / Checkout</span>
            <h2 id="payment-title">Verify to continue.</h2>
            <p className="payment-verification-email">{user?.email}</p>
            {verificationMessage && <p className="payment-verification-message" role="status">{verificationMessage}</p>}
            <button className="button button-primary payment-primary" type="button" onClick={resendVerification} disabled={verificationBusy}>
              {verificationBusy ? "Sending..." : "Send verification email"}<span aria-hidden="true">↗</span>
            </button>
            <small className="payment-verification-waiting"><i /> Waiting for verification</small>
          </div>
        )}

        {!restoringStripePayment && user?.emailVerified && !payment && !requestReference && error && (
          <>
            <h2 id="payment-title">Check your payment.</h2>
            <p className="payment-error" role="alert">{error}</p>
            <button type="button" className="button button-primary payment-primary" onClick={payLater}>View My Orders</button>
          </>
        )}

        {!restoringStripePayment && user?.emailVerified && requestReference && !deliveryLoading && !payment && !choosingPayment && (
          <>
            <span className="section-kicker">JON. PC / Checkout</span>
            <h2 id="payment-title">Delivery details.</h2>
            <p className="payment-intro">Choose Melbourne delivery or collect from West Melbourne.</p>
            <div className="payment-account-line"><span>Signed in as</span><span>{user.email}</span></div>
            <form className="payment-delivery-form" onSubmit={(event) => void confirmDelivery(event)}>
              <div className="payment-fulfilment-options" role="radiogroup" aria-label="Delivery method">
                <button className={delivery.deliveryMethod === "DELIVERY" ? "active" : ""} type="button" role="radio" aria-checked={delivery.deliveryMethod === "DELIVERY"} onClick={() => setDelivery({ ...delivery, deliveryMethod: "DELIVERY" })}><strong>Melbourne delivery</strong><span>A$25 · metro postcodes</span></button>
                <button className={delivery.deliveryMethod === "PICKUP" ? "active" : ""} type="button" role="radio" aria-checked={delivery.deliveryMethod === "PICKUP"} onClick={() => setDelivery({ ...delivery, deliveryMethod: "PICKUP" })}><strong>West Melbourne pickup</strong><span>Free · by appointment</span></button>
              </div>
              <div className="payment-delivery-grid">
                <label>Recipient name<input autoComplete="name" required maxLength={160} value={delivery.recipientName} onChange={(event) => setDelivery({ ...delivery, recipientName: event.target.value })} /></label>
                <label>Phone<input autoComplete="tel" type="tel" inputMode="tel" required maxLength={40} value={delivery.phone} onChange={(event) => setDelivery({ ...delivery, phone: event.target.value })} /></label>
              </div>
              {delivery.deliveryMethod === "DELIVERY" ? <>
                <label>Street address<input autoComplete="address-line1" required maxLength={200} value={delivery.addressLine1} onChange={(event) => setDelivery({ ...delivery, addressLine1: event.target.value })} /></label>
                <label>Apartment / unit <small>If applicable</small><input autoComplete="address-line2" maxLength={200} value={delivery.addressLine2} onChange={(event) => setDelivery({ ...delivery, addressLine2: event.target.value })} /></label>
                <div className="payment-delivery-grid payment-delivery-location">
                  <label>Suburb<input autoComplete="address-level2" required maxLength={100} value={delivery.suburb} onChange={(event) => setDelivery({ ...delivery, suburb: event.target.value })} /></label>
                  <label>State<select autoComplete="address-level1" value={delivery.state} onChange={(event) => setDelivery({ ...delivery, state: event.target.value })}>{["VIC", "NSW", "QLD", "SA", "WA", "TAS", "ACT", "NT"].map((state) => <option key={state}>{state}</option>)}</select></label>
                  <label>Postcode<input autoComplete="postal-code" required inputMode="numeric" pattern="[0-9]{4}" maxLength={4} value={delivery.postcode} onChange={(event) => setDelivery({ ...delivery, postcode: event.target.value })} /></label>
                </div>
                <small className="payment-area-note">Outside Melbourne metro? Contact support for a delivery quote.</small>
              </> : <div className="payment-pickup-note"><span>Pickup location</span><strong>205 Kensington Road, West Melbourne VIC 3003</strong><p>We’ll email you when your system is ready to collect.</p></div>}
              {error && <p className="payment-error" role="alert">{error}</p>}
              <button className="button button-primary payment-primary" type="submit" disabled={busy}>{busy ? "Preparing..." : "Continue to payment"}<span aria-hidden="true">↗</span></button>
            </form>
          </>
        )}

        {!restoringStripePayment && user?.emailVerified && !deliveryLoading && !payment && choosingPayment && requestReference && (
          <>
            <span className="section-kicker">JON. PC / Payment</span>
            <h2 id="payment-title">Choose how to pay.</h2>
            <p className="payment-intro">Review the total before you pay.</p>
            <div className="payment-methods">
              {stripeEnabled && <button className="payment-method payment-method-featured" type="button" onClick={() => void beginStripeCheckout(requestReference)} disabled={busy}>
                <span className="payment-method-icon" aria-hidden="true">S</span>
                <span><strong>Pay securely online</strong><small>{stripeTestMode ? "Test mode · No real charge" : "Cards and supported wallets"}</small></span>
                <i aria-hidden="true">→</i>
              </button>}
              {bankTransferEnabled && <button className="payment-method" type="button" onClick={() => void beginBankCheckout(requestReference)} disabled={busy}>
                <span className="payment-method-icon payment-method-bank" aria-hidden="true">ANZ</span>
                <span><strong>Bank transfer</strong><small>Reserved for 24 hours</small></span>
                <i aria-hidden="true">→</i>
              </button>}
            </div>
            <div className="payment-security-note"><i /> Secure checkout · Amount verified by JON. PC</div>
            {error && <p className="payment-error" role="alert">{error}</p>}
            <button className="payment-secondary" type="button" onClick={() => setChoosingPayment(false)} disabled={busy}>Back to delivery details</button>
          </>
        )}

        {editingPayment && payment?.status === "CREATED" && (
          <>
            <span className="section-kicker">JON. PC / Checkout</span>
            <h2 id="payment-title">Edit checkout?</h2>
            <p className="payment-intro">Editing releases your stock hold and any reserved discount.</p>
            {error && <p className="payment-error" role="alert">{error}</p>}
            <button className="button button-primary payment-primary" type="button" disabled={busy} onClick={changeCheckout}>
              {busy ? "Closing…" : isBankTransfer(payment) ? "No transfer sent · Edit" : "I haven’t paid · Edit"}
              <span aria-hidden="true">→</span>
            </button>
            <button className="payment-secondary" type="button" autoFocus disabled={busy} onClick={() => { setEditingPayment(false); setError(null); }}>Back to payment</button>
          </>
        )}

        {!editingPayment && payment?.status === "CREATED" && isBankTransfer(payment) && (
          <>
            <span className="section-kicker">JON. PC / Bank transfer</span>
            <h2 id="payment-title">Complete payment.</h2>
            <PaymentSummary payment={payment} onEdit={editPayment} />
            <div className="payment-bank-card">
              <div className="payment-bank-heading"><span>Transfer to</span><strong>{payment.bankName}</strong></div>
              <BankDetail label="Account name" value={payment.accountName} />
              <BankDetail label="BSB" value={payment.bsb} copy />
              <BankDetail label="Account number" value={payment.accountNumber} copy />
              <BankDetail label="Payment reference" value={payment.paymentReference} copy highlight />
            </div>
            <div className="payment-transfer-window"><span>Reserved until</span><strong>{formatDateTime(payment.expiresAt)}</strong></div>
            {error && <p className="payment-error" role="alert">{error}</p>}
            <label className="payment-transfer-confirm"><input type="checkbox" checked={transferAcknowledged} onChange={(event) => setTransferAcknowledged(event.target.checked)} /><span>I&apos;ve completed the bank transfer using reference <strong>{payment.paymentReference}</strong>.</span></label>
            <button className="button button-primary payment-primary" type="button" onClick={markTransferred} disabled={busy || !transferAcknowledged}>{busy ? "Submitting…" : "Submit for review"}<span aria-hidden="true">↗</span></button>
            <button className="payment-secondary" type="button" onClick={payLater} disabled={busy}>Finish later in My Orders</button>
          </>
        )}

        {!editingPayment && payment?.status === "CREATED" && isStripePayment(payment) && (
          <>
            <span className="section-kicker">JON. PC / Secure payment</span>
            <h2 id="payment-title">{stripeReturn === "success" ? "Confirming payment." : stripeReturn === "cancelled" ? "Payment paused." : "Review and pay."}</h2>
            {stripeReturn && <p className="payment-intro">{stripeReturn === "success" ? "Please wait for Stripe to confirm." : "Continue whenever you’re ready."}</p>}
            <PaymentSummary payment={payment} onEdit={editPayment} />
            {error && <p className="payment-error" role="alert">{error}</p>}
            {stripeReturn !== "success" && payment.checkoutUrl && <button className="button button-primary payment-primary" type="button" onClick={() => window.location.assign(payment.checkoutUrl!)}>{stripeReturn === "cancelled" ? "Return to secure payment" : "Continue to secure payment"} <span aria-hidden="true">↗</span></button>}
            <button className="payment-secondary" type="button" onClick={payLater}>View My Orders</button>
          </>
        )}

        {payment?.status === "CREATED" && !isBankTransfer(payment) && !isStripePayment(payment) && (
          <>
            <span className="section-kicker">JON. PC / Demo checkout</span>
            <h2 id="payment-title">Review and pay.</h2>
            <p className="payment-intro">Review your order and current Founder offer before payment.</p>
            <PaymentSummary payment={payment} />
            <div className="payment-build-window"><span>Build & dispatch</span><strong>7–14 business days after cleared payment.</strong></div>
            {payment.discountCents > 0 && <DiscountConfirmation payment={payment} hold="Applied to this checkout" />}
            {payment.invoiceNumber && <div className="payment-invoice-reference"><span>Tax invoice</span><strong>{payment.invoiceNumber}</strong></div>}
            <div className="payment-assurance">
              <span><i /> Amount confirmed by JON. PC</span>
              <span><i /> Founder discount applied before payment</span>
            </div>
            {error && <p className="payment-error" role="alert">{error}</p>}
            <button className="button button-primary payment-primary" type="button" onClick={() => complete("SUCCEEDED")} disabled={busy}>{busy ? "Confirming..." : `Complete payment · ${formatAudExact(payment.amountCents)}`} <span aria-hidden="true">↗</span></button>
            <button className="payment-secondary" type="button" onClick={payLater} disabled={busy}>Pay later</button>
            <small className="payment-demo-note">Internal test simulation only. No card details are collected or processed.</small>
          </>
        )}

        {payment?.status === "PROCESSING" && isBankTransfer(payment) && (
          <>
            <span className="section-kicker payment-review-kicker"><i /> Transfer submitted</span>
            <h2 id="payment-title">Bank review in progress.</h2>
            <p className="payment-intro">Your order is reserved. Review usually takes one business day.</p>
            <PaymentSummary payment={payment} />
            {error && <p className="payment-error" role="alert">{error}</p>}
            <button className="button button-primary payment-primary" type="button" onClick={payLater}>View my orders <span aria-hidden="true">→</span></button>
          </>
        )}

        {payment?.status === "PROCESSING" && isStripePayment(payment) && (
          <>
            <span className="section-kicker payment-review-kicker"><i /> Payment processing</span>
            <h2 id="payment-title">Almost there.</h2>
            <p className="payment-intro">Stripe is confirming your payment. Your order will update automatically.</p>
            <PaymentSummary payment={payment} />
            {error && <p className="payment-error" role="alert">{error}</p>}
            <button className="button button-primary payment-primary" type="button" onClick={payLater}>View My Orders <span aria-hidden="true">→</span></button>
          </>
        )}

        {payment?.status === "FAILED" && (
          <>
            <span className="section-kicker">Payment not completed</span>
            <h2 id="payment-title">Payment not confirmed.</h2>
            <p className="payment-intro">{isBankTransfer(payment) && payment.failureReason ? `${payment.failureReason}. Your order is still saved and no Founder place was claimed.` : "Your order is still saved and no Founder place was claimed."}</p>
            <PaymentSummary payment={payment} />
            {error && <p className="payment-error" role="alert">{error}</p>}
            {isStripePayment(payment)
              ? <button className="button button-primary payment-primary" type="button" onClick={() => requestReference && beginStripeCheckout(requestReference, true)} disabled={busy}>{busy ? "Preparing..." : "Try payment again"} <span aria-hidden="true">↗</span></button>
              : <button className="button button-primary payment-primary" type="button" onClick={() => requestReference && beginBankCheckout(requestReference, true)} disabled={busy}>{busy ? "Preparing..." : "Try payment again"} <span aria-hidden="true">↗</span></button>}
          </>
        )}

        {payment?.status === "CANCELLED" && (
          <>
            <span className="section-kicker">Payment window closed</span>
            <h2 id="payment-title">This payment attempt is closed.</h2>
            <p className="payment-intro">{isStripePayment(payment)
              ? "The secure payment session ended before this attempt was completed. Check My Orders for your order's current status."
              : payment.failureReason
                ? `${payment.failureReason}. Check My Orders for your order's current status.`
                : "This bank-transfer payment attempt was cancelled. Check My Orders for your order's current status."}</p>
            <PaymentSummary payment={payment} />
            {isStripePayment(payment)
              ? <button className="button button-primary payment-primary" type="button" onClick={() => requestReference && beginStripeCheckout(requestReference, true)} disabled={busy}>{busy ? "Preparing..." : "Start a new secure payment"} <span aria-hidden="true">↗</span></button>
              : <button className="button button-primary payment-primary" type="button" onClick={payLater}>View my orders <span aria-hidden="true">→</span></button>}
          </>
        )}

        {payment?.status === "SUCCEEDED" && (
          <>
            <span className="section-kicker payment-success-kicker"><i /> Payment confirmed</span>
            <h2 id="payment-title">You&apos;re in.</h2>
            <p className="payment-intro">{payment.shippingFeeCents > 0 ? "We’ll dispatch within 7–14 business days." : "We’ll contact you when your PC is ready for pickup."}</p>
            <PaymentSummary payment={payment} />
            {payment.discountCents > 0 && (
              <div className="payment-reward-result">
                <div><span>Monthly place</span><strong>Confirmed</strong></div>
                <div><span>Founder discount</span><strong>5% off</strong></div>
                <div><span>You saved</span><strong>{formatAudExact(payment.discountCents)}</strong></div>
              </div>
            )}
            {error && <p className="payment-error" role="alert">{error}</p>}
            {payment.invoiceId && payment.invoiceNumber && <button className="payment-invoice-download" type="button" onClick={downloadInvoice}>Download tax invoice ↓</button>}
            <button className="button button-primary payment-primary" type="button" onClick={viewRewards}>View my savings <span aria-hidden="true">→</span></button>
          </>
        )}
      </section>
    </div>
  );
}

function PaymentSummary({ payment, onEdit }: { payment: MockPayment | BankTransferPayment | StripePayment; onEdit?: () => void }) {
  return (
    <div className="payment-summary">
      <div className="payment-summary-reference">
        <span>Order</span>
        {onEdit && <button type="button" className="payment-edit" aria-label="Edit delivery or payment method" onClick={onEdit}>Edit</button>}
        <strong>{payment.orderReference}</strong>
      </div>
      <div className="payment-summary-total"><span>Total</span><strong>{formatAudExact(payment.amountCents)}</strong></div>
      <div className="payment-summary-breakdown">
        <span><i>Product subtotal</i><b>{formatAudExact(payment.productSubtotalCents)}</b></span>
        {payment.discountCents > 0 && <span className="payment-summary-discount"><i>Founder discount · 5% off</i><b>−{formatAudExact(payment.discountCents)}</b></span>}
        <span><i>{payment.shippingFeeCents > 0 ? "Melbourne delivery" : "West Melbourne pickup"}</i><b>{payment.shippingFeeCents > 0 ? formatAudExact(payment.shippingFeeCents) : "Free"}</b></span>
      </div>
    </div>
  );
}

function DiscountConfirmation({ payment, hold }: { payment: MockPayment | BankTransferPayment | StripePayment; hold: string }) {
  return <div className="payment-reward-preview"><div className="payment-reward-preview-heading"><span>Founder 5% discount</span><strong>−{formatAudExact(payment.discountCents)}</strong></div><div className="payment-reward-preview-details"><span>Applied to the product subtotal · delivery excluded</span><span>{hold}</span></div></div>;
}

function BankDetail({ label, value, copy = false, highlight = false }: { label: string; value: string; copy?: boolean; highlight?: boolean }) {
  const [copied, setCopied] = useState(false);
  async function copyValue() {
    await navigator.clipboard.writeText(value);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1500);
  }
  return <div className={`payment-bank-detail${highlight ? " highlight" : ""}`}><span>{label}</span><strong>{value}</strong>{copy && <button type="button" onClick={() => void copyValue()}>{copied ? "Copied" : "Copy"}</button>}</div>;
}

function isBankTransfer(payment: MockPayment | BankTransferPayment | StripePayment): payment is BankTransferPayment {
  return "bankName" in payment;
}

function isStripePayment(payment: MockPayment | BankTransferPayment | StripePayment): payment is StripePayment {
  return "checkoutUrl" in payment;
}

function formatDateTime(value: string) {
  return new Intl.DateTimeFormat("en-AU", { dateStyle: "medium", timeStyle: "short" }).format(new Date(value));
}

function formatAudExact(amountCents: number) {
  return new Intl.NumberFormat("en-AU", { style: "currency", currency: "AUD", minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(amountCents / 100);
}

export default PaymentCheckout;
