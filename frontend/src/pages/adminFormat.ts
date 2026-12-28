import type { OrderQueue } from "../api/admin";

export const queueLabels: Record<OrderQueue, string> = {
  ALL: "All orders", TODAY: "Orders today", PAYMENT: "Payment exceptions",
  DELIVERY: "Delivery issues", MISSING_INVOICE: "Missing invoices",
  EMAIL: "Invoice email issues", PREPARING: "Orders to prepare",
};

const currency = new Intl.NumberFormat("en-AU", { style: "currency", currency: "AUD" });
export function money(cents: number) { return currency.format(cents / 100); }
