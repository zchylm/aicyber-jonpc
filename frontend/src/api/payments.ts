import type { RewardCheckoutPreview, RewardEntry } from "./rewards";

const apiBaseUrl = (import.meta.env.VITE_API_BASE_URL ?? "").replace(/\/$/, "");

export type MockPayment = {
  paymentId: string;
  paymentReference: string;
  orderId: string;
  orderReference: string;
  amountCents: number;
  productSubtotalCents: number;
  discountCents: number;
  shippingFeeCents: number;
  currency: string;
  status: "CREATED" | "PROCESSING" | "SUCCEEDED" | "FAILED" | "CANCELLED";
  failureReason: string | null;
  invoiceId: string | null;
  invoiceNumber: string | null;
  rewardState: "NOT_ELIGIBLE" | "PROCESSING" | "JOINED";
  rewardPreview: RewardCheckoutPreview | null;
  reward: RewardEntry | null;
};

export type BankTransferPayment = MockPayment & {
  expiresAt: string;
  customerReportedAt: string | null;
  bankName: string;
  accountName: string;
  bsb: string;
  accountNumber: string;
};

export type StripePayment = MockPayment & {
  checkoutUrl: string | null;
};

export type DeliveryDetails = {
  deliveryMethod: "DELIVERY" | "PICKUP";
  recipientName: string;
  phone: string;
  addressLine1: string;
  addressLine2: string;
  suburb: string;
  state: string;
  postcode: string;
};

export function closePayment(token: string, paymentId: string) {
  return request<void>(`/api/orders/payments/${encodeURIComponent(paymentId)}/close`, token, {});
}

type SavedDelivery = DeliveryDetails & { activePaymentId?: string; activeProvider?: "STRIPE" | "BANK_TRANSFER" };

export async function fetchDeliveryDetails(token: string, reference: string): Promise<SavedDelivery | null> {
  const response = await fetch(`${apiBaseUrl}/api/orders/delivery/${encodeURIComponent(reference)}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!response.ok) throw new Error(`Unable to load delivery address (${response.status})`);
  if (response.status === 204) return null;
  const body = await response.text();
  return body ? JSON.parse(body) as SavedDelivery : null;
}

export async function saveDeliveryDetails(token: string, reference: string, details: DeliveryDetails): Promise<DeliveryDetails> {
  const response = await fetch(`${apiBaseUrl}/api/orders/delivery/${encodeURIComponent(reference)}`, {
    method: "PUT",
    headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
    body: JSON.stringify(details),
  });
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.detail ?? body?.message ?? `Unable to save delivery address (${response.status})`);
  }
  return response.json();
}

export function createMockPayment(token: string, requestReference: string, idempotencyKey: string) {
  return request<MockPayment>("/api/payments/mock", token, {
    requestReference,
    idempotencyKey,
  });
}

export function completeMockPayment(token: string, paymentId: string, outcome: "SUCCEEDED" | "FAILED") {
  return request<MockPayment>(`/api/payments/mock/${paymentId}/complete`, token, { outcome });
}

export function createBankTransfer(token: string, requestReference: string, idempotencyKey: string) {
  return request<BankTransferPayment>("/api/payments/bank-transfer", token, { requestReference, idempotencyKey });
}

export function reportBankTransfer(token: string, paymentId: string) {
  return request<BankTransferPayment>(`/api/payments/bank-transfer/${paymentId}/reported`, token, {});
}

export function createStripePayment(token: string, requestReference: string, idempotencyKey: string) {
  return request<StripePayment>("/api/payments/stripe", token, { requestReference, idempotencyKey });
}

export async function fetchStripePayment(token: string, paymentId: string) {
  const response = await fetch(`${apiBaseUrl}/api/payments/stripe/${paymentId}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  const responseBody = await response.json().catch(() => null) as (StripePayment & { detail?: string; message?: string }) | null;
  if (!response.ok) throw new Error(responseBody?.detail ?? responseBody?.message ?? `Unable to check Stripe payment (${response.status})`);
  return responseBody as StripePayment;
}

export async function fetchBankTransfer(token: string, paymentId: string) {
  const response = await fetch(`${apiBaseUrl}/api/payments/bank-transfer/${paymentId}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  const responseBody = await response.json().catch(() => null) as (BankTransferPayment & { detail?: string; message?: string }) | null;
  if (!response.ok) throw new Error(responseBody?.detail ?? responseBody?.message ?? `Unable to check bank transfer (${response.status})`);
  return responseBody as BankTransferPayment;
}

export async function downloadInvoicePdf(token: string, invoiceId: string, invoiceNumber: string) {
  const response = await fetch(`${apiBaseUrl}/api/invoices/${invoiceId}/pdf`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!response.ok) throw new Error(`Invoice download failed with status ${response.status}`);
  const url = URL.createObjectURL(await response.blob());
  const link = document.createElement("a");
  link.href = url;
  link.download = `${invoiceNumber}.pdf`;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

async function request<T>(path: string, token: string, body: unknown): Promise<T> {
  const response = await fetch(`${apiBaseUrl}${path}`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify(body),
  });
  const responseBody = await response.json().catch(() => null) as (T & { detail?: string; message?: string }) | null;
  if (!response.ok) {
    throw new Error(responseBody?.detail ?? responseBody?.message ?? `Payment request failed with status ${response.status}`);
  }
  return responseBody as T;
}
