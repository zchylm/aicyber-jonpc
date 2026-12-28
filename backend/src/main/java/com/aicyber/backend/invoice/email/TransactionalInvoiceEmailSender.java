package com.aicyber.backend.invoice.email;

import com.aicyber.backend.email.model.EmailAttachment;
import com.aicyber.backend.email.model.EmailDraft;
import com.aicyber.backend.email.service.EmailOutboxService;
import com.aicyber.backend.email.template.EmailContent;
import com.aicyber.backend.email.template.EmailTemplateFactory;
import com.aicyber.backend.invoice.model.SalesInvoice;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@ConditionalOnExpression("'${jonpc.email.provider:disabled}' == 'resend' && ${jonpc.invoice.email-delivery-enabled:false}")
public class TransactionalInvoiceEmailSender implements InvoiceEmailSender {
    private final EmailOutboxService outbox;
    private final EmailTemplateFactory templates;
    private final String ordersFrom;

    public TransactionalInvoiceEmailSender(
            EmailOutboxService outbox,
            EmailTemplateFactory templates,
            @Value("${jonpc.email.orders-from:JON. PC Orders <orders@jonpc.com.au>}") String ordersFrom
    ) {
        this.outbox = outbox;
        this.templates = templates;
        this.ordersFrom = ordersFrom;
    }

    @Override
    public void prepare(SalesInvoice invoice, UUID deliveryAttemptId) {
        outbox.enqueue(draft(invoice, deliveryAttemptId));
    }

    @Override
    public String send(SalesInvoice invoice, UUID deliveryAttemptId) {
        // The same key also covers an immediate send racing the scheduled dispatcher.
        return outbox.enqueueAndSend(draft(invoice, deliveryAttemptId));
    }

    private EmailDraft draft(SalesInvoice invoice, UUID deliveryAttemptId) {
        EmailContent content = templates.invoice(invoice.buyerName(), invoice.invoiceNumber(), invoice.orderReference(),
                invoice.lines(), "Your JON.PC", invoice.amountPaidCents(), invoice.founderCashbackAmountCents());
        return new EmailDraft(
                "TAX_INVOICE", invoice.buyerEmail(), invoice.buyerName(), ordersFrom,
                content.subject(), content.text(), content.html(),
                new EmailAttachment(invoice.invoiceNumber() + ".pdf", "application/pdf", invoice.pdfContent()),
                "SALES_INVOICE", invoice.id(), "invoice-delivery:" + deliveryAttemptId
        );
    }
}
