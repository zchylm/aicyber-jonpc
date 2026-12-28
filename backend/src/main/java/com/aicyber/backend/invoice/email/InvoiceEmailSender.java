package com.aicyber.backend.invoice.email;

import com.aicyber.backend.invoice.model.SalesInvoice;

public interface InvoiceEmailSender {
    // Production persists the draft in the invoice transaction. Local preview has no queue.
    default void prepare(SalesInvoice invoice, java.util.UUID deliveryAttemptId) {}

    String send(SalesInvoice invoice, java.util.UUID deliveryAttemptId);
}
