package com.aicyber.backend.email;

import com.aicyber.backend.email.model.EmailDraft;
import com.aicyber.backend.email.repository.EmailOutboxRepository;
import com.aicyber.backend.email.webhook.ResendWebhookService;
import com.aicyber.backend.email.service.EmailOutboxService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = "jonpc.email.dispatch-enabled=false")
@ActiveProfiles("local")
@Transactional
class EmailOutboxIntegrationTest {
    @Autowired EmailOutboxService outbox;
    @Autowired JdbcTemplate jdbc;
    @Autowired EmailOutboxRepository repository;
    @Autowired ResendWebhookService webhooks;

    @ParameterizedTest
    @CsvSource({"bounced,BOUNCED", "delivered,DELIVERED", "suppressed,SUPPRESSED", "failed,FAILED"})
    void earlyWebhookSurvivesSendResponseAndDuplicate(String type, String expected) {
        UUID id = pending();
        String message = UUID.randomUUID().toString();
        event("first", type, message);
        repository.markAccepted(id, message);
        assertEquals(expected, status(id));
        event("first", type, message);
        event("late", "sent", message);
        assertEquals(expected, status(id));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM transactional_email_webhook_events WHERE provider_message_id = ?
                """, Integer.class, message));
    }

    @Test
    void delayedMessageCanReceiveComplaintWithoutAffectingAnotherSend() {
        UUID id = pending();
        UUID other = pending();
        event("delayed", "delivery_delayed", "one");
        repository.markAccepted(other, "two");
        repository.markAccepted(id, "one");
        assertEquals("DELAYED", status(id));
        event("complaint", "complained", "one");
        event("late-delivery", "delivered", "one");
        assertEquals("COMPLAINED", status(id));
        assertEquals("ACCEPTED", status(other));
    }

    private UUID pending() {
        var id = outbox.enqueue(new EmailDraft("TAX_INVOICE", "test@example.invalid", "Test",
                null, "Test", "body", null, null, null, null, UUID.randomUUID().toString()));
        assertTrue(repository.claim(id));
        return id;
    }

    private String status(UUID id) {
        return jdbc.queryForObject("SELECT status FROM transactional_email_outbox WHERE id = ?", String.class, id);
    }

    private void event(String eventId, String type, String messageId) {
        webhooks.handle(eventId, """
                {"type":"email.%s","data":{"email_id":"%s"}}
                """.formatted(type, messageId).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void storesSendsAndScrubsSensitiveContent() {
        var id = outbox.enqueue(new EmailDraft("ACCOUNT_VERIFICATION", "test@example.com", "Test",
                null, "Verify", "secret link", "<p>secret link</p>", null,
                "ACCOUNT", null, "verify:test-key"));

        outbox.deliver(id);

        assertEquals("ACCEPTED", jdbc.queryForObject(
                "SELECT status FROM transactional_email_outbox WHERE id = ?", String.class, id));
        assertNull(jdbc.queryForObject(
                "SELECT text_body FROM transactional_email_outbox WHERE id = ?", String.class, id));
    }
}
