package com.aicyber.backend.payment.service;

import com.aicyber.backend.payment.dto.StripePaymentResponse;
import com.aicyber.backend.payment.stripe.StripeCheckoutGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("local")
@Transactional
class StripePaymentWorkflowServiceIntegrationTest {
    @Autowired
    private StripePaymentWorkflowService service;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private StripeCheckoutGateway stripe;

    @Test
    void verifiedWebhookSettlesExactlyOnceUsingServerOrderAmount() {
        isolateRewardProgram();
        UUID userId = createUser();
        String requestReference = createBuildRequest(userId, 3_299);
        when(stripe.create(any(), anyString(), anyLong())).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_jonpc", "https://checkout.stripe.test/session", "open", "unpaid", null, null, null)
        );

        StripePaymentResponse checkout = service.create(userId, requestReference, "stripe-attempt-1");

        assertEquals(315_905L, checkout.amountCents());
        assertEquals(16_495L, checkout.discountCents());
        assertEquals("CREATED", checkout.status());
        assertEquals("https://checkout.stripe.test/session", checkout.checkoutUrl());
        assertNotNull(checkout.rewardPreview());

        StripeCheckoutGateway.CheckoutEvent paid = new StripeCheckoutGateway.CheckoutEvent(
                "evt_test_paid", "checkout.session.completed", "cs_test_jonpc", "paid",
                "pi_test_jonpc", 315_905L, "aud"
        );
        when(stripe.parseWebhook("payload", "signature")).thenReturn(paid);

        service.handleWebhook("payload", "signature");
        service.handleWebhook("payload", "signature");

        assertEquals("SUCCEEDED", value("SELECT status FROM payments WHERE id = ?", checkout.paymentId(), String.class));
        assertEquals("pi_test_jonpc", value("SELECT provider_payment_id FROM payments WHERE id = ?", checkout.paymentId(), String.class));
        assertEquals(1L, count("SELECT COUNT(*) FROM sales_invoices WHERE sales_order_id = ?", checkout.orderId()));
        assertEquals(1L, count("SELECT COUNT(*) FROM reward_commitments WHERE order_id = ?", checkout.orderId()));
    }

    @Test
    void mismatchedWebhookAmountCannotConfirmOrder() {
        isolateRewardProgram();
        UUID userId = createUser();
        String requestReference = createBuildRequest(userId, 1_899);
        when(stripe.create(any(), anyString(), anyLong())).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_wrong_amount", "https://checkout.stripe.test/session", "open", "unpaid", null, null, null)
        );
        StripePaymentResponse checkout = service.create(userId, requestReference, "stripe-attempt-2");
        when(stripe.parseWebhook("payload", "signature")).thenReturn(new StripeCheckoutGateway.CheckoutEvent(
                "evt_test_wrong", "checkout.session.completed", "cs_test_wrong_amount", "paid",
                "pi_test_wrong", 100L, "aud"
        ));

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> service.handleWebhook("payload", "signature"));

        assertEquals("Stripe payment amount does not match the order", exception.getMessage());
        assertEquals("CREATED", value("SELECT status FROM payments WHERE id = ?", checkout.paymentId(), String.class));
        assertEquals(0L, count("SELECT COUNT(*) FROM sales_invoices WHERE sales_order_id = ?", checkout.orderId()));
    }

    @Test
    void authenticatedStatusCheckRecoversACompletedSessionWhenWebhookIsUnavailable() {
        isolateRewardProgram();
        UUID userId = createUser();
        String requestReference = createBuildRequest(userId, 2_799);
        when(stripe.create(any(), anyString(), anyLong())).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_return", "https://checkout.stripe.test/session", "open", "unpaid", null, null, null)
        );
        StripePaymentResponse checkout = service.create(userId, requestReference, "stripe-return-attempt");
        when(stripe.retrieve("cs_test_return")).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_return", null, "complete", "paid", "pi_test_return", 268405L, "aud")
        );

        StripePaymentResponse confirmed = service.status(userId, checkout.paymentId());

        assertEquals("SUCCEEDED", confirmed.status());
        assertEquals("JOINED", confirmed.rewardState());
        assertNotNull(confirmed.invoiceId());
        assertNotNull(confirmed.reward());
        assertEquals(1L, count("SELECT COUNT(*) FROM reward_commitments WHERE order_id = ?", checkout.orderId()));
    }

    @Test
    void authenticatedStatusCheckClosesAnExpiredSessionWithoutDeletingTheOrder() {
        isolateRewardProgram();
        UUID userId = createUser();
        String requestReference = createBuildRequest(userId, 1_899);
        when(stripe.create(any(), anyString(), anyLong())).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_expired", "https://checkout.stripe.test/session", "open", "unpaid", null, null, null)
        );
        StripePaymentResponse checkout = service.create(userId, requestReference, "stripe-expired-attempt");
        when(stripe.retrieve("cs_test_expired")).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_expired", null, "expired", "unpaid", null, null, null)
        );

        StripePaymentResponse expired = service.status(userId, checkout.paymentId());

        assertEquals("CANCELLED", expired.status());
        assertEquals("PENDING_PAYMENT", value("SELECT status FROM sales_orders WHERE id = ?", checkout.orderId(), String.class));
        assertEquals(0L, count("SELECT COUNT(*) FROM reward_commitments WHERE order_id = ? AND status <> 'VOID'", checkout.orderId()));
    }

    @Test
    void verifiedPaidSessionWinsIfAnExpiredEventWasProcessedFirst() {
        isolateRewardProgram();
        UUID userId = createUser();
        String requestReference = createBuildRequest(userId, 2_799);
        when(stripe.create(any(), anyString(), anyLong())).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_late_paid", "https://checkout.stripe.test/session", "open", "unpaid", null, null, null)
        );
        StripePaymentResponse checkout = service.create(userId, requestReference, "stripe-late-paid-attempt");
        when(stripe.retrieve("cs_test_late_paid")).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_late_paid", null, "expired", "unpaid", null, null, null)
        );
        assertEquals("CANCELLED", service.status(userId, checkout.paymentId()).status());

        when(stripe.retrieve("cs_test_late_paid")).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_test_late_paid", null, "complete", "paid", "pi_test_late_paid", 268405L, "aud")
        );
        StripePaymentResponse recovered = service.status(userId, checkout.paymentId());

        assertEquals("SUCCEEDED", recovered.status());
        assertEquals("JOINED", recovered.rewardState());
        assertEquals(1L, count("SELECT COUNT(*) FROM reward_commitments WHERE order_id = ?", checkout.orderId()));
    }

    @Test
    void completedUnpaidSessionWaitsForAsyncSettlementAndIgnoresStaleExpiry() {
        isolateRewardProgram();
        UUID user = createUser();
        String request = createBuildRequest(user, 2799);
        var pending = new StripeCheckoutGateway.CheckoutSession("cs_async", null, "complete", "unpaid", null, 268405L, "aud");
        when(stripe.create(any(), anyString(), anyLong())).thenReturn(pending);
        var checkout = service.create(user, request, "delayed");
        assertEquals("PROCESSING", checkout.status());
        when(stripe.parseWebhook("old", "signature")).thenReturn(new StripeCheckoutGateway.CheckoutEvent(
                "evt_old", "checkout.session.expired", "cs_async", "unpaid", null, checkout.amountCents(), "aud"));
        service.handleWebhook("old", "signature");
        assertEquals("PROCESSING", value("SELECT status FROM payments WHERE id = ?", checkout.paymentId(), String.class));
        when(stripe.retrieve("cs_async")).thenReturn(
                new StripeCheckoutGateway.CheckoutSession("cs_async", null, "complete", "paid", "pi_async", 1L, "aud"));
        assertThrows(IllegalStateException.class, () -> service.status(user, checkout.paymentId()));
        assertEquals(0L, count("SELECT COUNT(*) FROM sales_invoices WHERE sales_order_id = ?", checkout.orderId()));
        when(stripe.parseWebhook("success", "signature")).thenReturn(new StripeCheckoutGateway.CheckoutEvent(
                "evt_ok", "checkout.session.async_payment_succeeded", "cs_async", "paid", "pi_async", checkout.amountCents(), "aud"));
        service.handleWebhook("success", "signature");
        service.handleWebhook("success", "signature");
        assertEquals(1L, count("SELECT COUNT(*) FROM sales_invoices WHERE sales_order_id = ?", checkout.orderId()));
    }

    private UUID createUser() {
        UUID userId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO users (id, email, password_hash, display_name, email_verified_at) " +
                        "VALUES (?, ?, 'test-password-hash', 'Stripe Test User', CURRENT_TIMESTAMP)",
                userId, userId + "@example.com"
        );
        return userId;
    }

    private String createBuildRequest(UUID userId, int price) {
        UUID requestId = UUID.randomUUID();
        String reference = "STRIPE-" + requestId.toString().substring(0, 12);
        jdbc.update(
                "INSERT INTO build_requests " +
                        "(id, user_id, request_reference, name, email, location, direction, estimated_price, " +
                        "recommended_baseline, configuration_snapshot) " +
                        "VALUES (?, ?, ?, 'Stripe User', ?, 'Melbourne', 'gaming', ?, ?, " +
                        "'{\"answers\":{\"systemSku\":\"TEST-STRIPE\"}}'::jsonb)",
                requestId, userId, reference, userId + "@example.com", price, price
        );
        jdbc.update("""
                INSERT INTO build_delivery_details
                    (build_request_id, recipient_name, phone, address_line_1, suburb, state, postcode)
                VALUES (?, 'Stripe User', '0400000000', '1 Test Street', 'Melbourne', 'VIC', '3000')
                """, requestId);
        return reference;
    }

    private void isolateRewardProgram() {
        jdbc.query("SELECT id FROM reward_programs WHERE code = 'JON_FOUNDERS_CASHBACK'", resultSet -> {
            if (!resultSet.next()) return null;
            UUID programId = resultSet.getObject("id", UUID.class);
            jdbc.update("DELETE FROM reward_commitments WHERE program_id = ?", programId);
            jdbc.update("DELETE FROM reward_allocations WHERE contribution_id IN " +
                    "(SELECT id FROM reward_contributions WHERE program_id = ?) OR recipient_queue_entry_id IN " +
                    "(SELECT id FROM reward_queue_entries WHERE program_id = ?)", programId, programId);
            jdbc.update("DELETE FROM reward_contributions WHERE program_id = ?", programId);
            jdbc.update("DELETE FROM reward_inbox_events WHERE program_id = ?", programId);
            jdbc.update("DELETE FROM reward_queue_entries WHERE program_id = ?", programId);
            jdbc.update("DELETE FROM reward_policy_versions WHERE program_id = ?", programId);
            jdbc.update("DELETE FROM reward_founder_tiers WHERE program_id = ?", programId);
            jdbc.update("DELETE FROM reward_months WHERE program_id = ?", programId);
            jdbc.update("DELETE FROM reward_programs WHERE id = ?", programId);
            return null;
        });
    }

    private long count(String sql, UUID id) {
        return jdbc.queryForObject(sql, Long.class, id);
    }

    private <T> T value(String sql, UUID id, Class<T> type) {
        return jdbc.queryForObject(sql, type, id);
    }
}
