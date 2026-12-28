package com.aicyber.backend.email;

import com.aicyber.backend.configurator.dto.ConfiguratorBuildRequest;
import com.aicyber.backend.configurator.dto.ConfiguratorSelection;
import com.aicyber.backend.email.model.EmailDraft;
import com.aicyber.backend.email.service.CustomerEmailService;
import com.aicyber.backend.email.service.EmailOutboxService;
import com.aicyber.backend.email.template.EmailTemplateFactory;
import com.aicyber.backend.invoice.email.TransactionalInvoiceEmailSender;
import com.aicyber.backend.invoice.model.InvoiceLine;
import com.aicyber.backend.invoice.model.SalesInvoice;
import com.aicyber.backend.invoice.model.InvoiceDeliveryAttempt;
import com.aicyber.backend.invoice.repository.InvoiceRepository;
import com.aicyber.backend.invoice.service.InvoiceDeliveryService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerMailTest {
    private final EmailOutboxService outbox = mock(EmailOutboxService.class);
    private final EmailTemplateFactory templates = new EmailTemplateFactory("https://shop.example.test/", "help@example.test");

    @Test
    void customRequestIncludesChosenPartsForBothRecipientsButNoPrivateNotesOrRecommendations() {
        var service = new CustomerEmailService(outbox, templates, "ops@example.test");
        var selection = new ConfiguratorSelection("gaming", Map.of("private", "hidden-answer"),
                "ryzen-5-9600x", "rtx-5070", "16gb", "1tb", "b850m-wifi", "650-bronze", "compact", "tower-air",
                "ryzen-5-9600x", "rtx-5060", "32gb", "2tb", "b850m-wifi", "650-bronze", "compact", "tower-air", "white");
        var request = new ConfiguratorBuildRequest("Buyer", "buyer@example.test", "", "VIC", "hidden-note", true, selection);
        service.buildReceived(UUID.randomUUID(), request, "JON-GAM-TEST");
        var messages = ArgumentCaptor.forClass(EmailDraft.class);
        verify(outbox, times(2)).enqueue(messages.capture());
        assertEquals(List.of("buyer@example.test", "ops@example.test"),
                messages.getAllValues().stream().map(EmailDraft::recipientEmail).toList());
        assertTrue(messages.getAllValues().get(0).textBody().contains("open=orders&order=JON-GAM-TEST"));
        for (var message : messages.getAllValues()) {
            for (var body : List.of(message.textBody(), message.htmlBody())) {
                for (String label : List.of("JON-GAM-TEST", "RTX 5060", "9600X", "32GB DDR5", "2TB Gen4",
                        "B850M", "650W", "Compact", "Tower air", "White")) assertTrue(body.contains(label), label);
                assertFalse(body.contains("RTX 5070") || body.contains("hidden-"));
            }
        }
    }

    @Test
    void anotherWorkerOwningTheMessageIsNotProofOfSending() {
        var repository = mock(InvoiceRepository.class);
        var invoiceId = UUID.randomUUID();
        var attemptId = UUID.randomUUID();
        when(repository.deliveryAttempt(invoiceId)).thenReturn(java.util.Optional.of(
                new InvoiceDeliveryAttempt(attemptId, invoiceId, "buyer@example.test", "PENDING", 0)));
        when(repository.findById(invoiceId)).thenReturn(java.util.Optional.of(sampleInvoice()));
        new InvoiceDeliveryService(repository, (invoice, id) -> null).deliver(invoiceId);
        verify(repository, never()).markDeliverySent(any(), any());
    }

    @Test
    void paidEmailIncludesEveryLineTaxInclusiveTotalAttachmentAndOrderLink() {
        var sender = new TransactionalInvoiceEmailSender(outbox, templates, "orders@example.test");
        var invoice = sampleInvoice();
        var attempt = UUID.randomUUID();
        sender.prepare(invoice, attempt);
        var queued = ArgumentCaptor.forClass(EmailDraft.class);
        verify(outbox).enqueue(queued.capture());
        verifyNoMoreInteractions(outbox);
        sender.send(invoice, attempt);
        var message = ArgumentCaptor.forClass(EmailDraft.class);
        verify(outbox).enqueueAndSend(message.capture());
        var draft = message.getValue();
        assertEquals(queued.getValue().idempotencyKey(), draft.idempotencyKey());
        assertEquals(queued.getValue().htmlBody(), draft.htmlBody());
        assertNotNull(draft.attachment());
        assertArrayEquals(invoice.pdfContent(), draft.attachment().content());
        assertEquals("invoice-delivery:" + attempt, draft.idempotencyKey());
        assertTrue(draft.htmlBody().contains("&lt;Ti&gt;"));
        assertFalse(draft.htmlBody().contains("<Ti>"));
        for (var body : List.of(draft.textBody(), draft.htmlBody())) {
            for (String value : List.of("2 × Strike", "STK-32", "Edge Mini", "$2,200.00", "$550.00",
                    "$25.00", "$137.50", "$2,637.50", "open=orders", "order=SO-TEST")) assertTrue(body.contains(value), value);
            assertEquals(body.indexOf("$137.50"), body.lastIndexOf("$137.50"));
        }
    }

    @Test
    void quoteLinksToTheRequestAndUsesTheMelbourneCalendarDate() {
        var quote = templates.quoteReady("Buyer", "JON-GAM-TEST", 123400, OffsetDateTime.parse("2026-12-31T18:00:00Z"));
        assertTrue(quote.text().contains("1 Jan 2027"));
        assertTrue(quote.text().contains("open=orders&order=JON-GAM-TEST"));
        assertTrue(quote.html().contains("open=orders&amp;order=JON-GAM-TEST"));
    }

    private SalesInvoice sampleInvoice() {
        var lines = List.of(
                new InvoiceLine(UUID.randomUUID(), 1, "STK-32", "Strike <Ti> 32GB", 2, 100000, 1000, 20000, 220000, true),
                new InvoiceLine(UUID.randomUUID(), 2, "EDGE", "Edge Mini", 1, 50000, 1000, 5000, 55000, true),
                new InvoiceLine(UUID.randomUUID(), 3, "DELIVERY-MEL-METRO", "Melbourne metro delivery", 1, 2273, 1000, 227, 2500, true),
                new InvoiceLine(UUID.randomUUID(), 4, "FOUNDER-5-OFF", "Founder 5% Discount", 1, -12500, 1000, -1250, -13750, true));
        return new SalesInvoice(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "TAX-TEST", "TAX_INVOICE", "ISSUED", "SO-TEST", "P-TEST", "Seller", "Shop", "123", "Address",
                "orders@example.test", "", "Buyer", "buyer@example.test", "C-TEST", "VIC", "", "AUD",
                239773, 23977, 263750, 263750, OffsetDateTime.now(), 1, "Founder", 13750L, null, lines, new byte[]{1,2,3}, "mock");
    }
}
