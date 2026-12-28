package com.aicyber.backend.payment.service;

import com.aicyber.backend.auth.model.User;
import com.aicyber.backend.auth.repository.UserRepository;
import com.aicyber.backend.order.service.SalesOrderService;
import com.aicyber.backend.payment.config.BankTransferProperties;
import com.aicyber.backend.payment.config.StripeProperties;
import com.aicyber.backend.payment.model.Payment;
import com.aicyber.backend.payment.repository.PaymentRepository;
import com.aicyber.backend.payment.stripe.StripeCheckoutGateway;
import com.aicyber.backend.reward.service.FounderDiscountService;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CheckoutSafetyTest {
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final SalesOrderService orders = mock(SalesOrderService.class);
    private final FounderDiscountService discounts = mock(FounderDiscountService.class);
    private final UUID user = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();

    private Payment attempt(String provider, String status) {
        return new Payment(id, order, "SO-TEST", user, "PAY-TEST", provider, null, "cs_test",
                9500, 10000, 500, 0, "AUD", "PENDING_PAYMENT", status, "key",
                null, null, null, null, null, null, null, null);
    }

    @Test
    void expiryDoesNotReleaseHoldsWhenAnotherWorkerAlreadyHandledThePayment() {
        when(payments.findExpiredBankTransfers()).thenReturn(List.of(attempt("BANK_TRANSFER", "CREATED")));
        var config = new BankTransferProperties(true, 24, "Test", "Test", "000000", "00000000");
        new BankTransferExpiryService(payments, orders, config, discounts).expireDue();
        verifyNoInteractions(orders, discounts);
    }

    @Test
    void aStripeLookupTimeoutDoesNotFailAnExistingPayableSession() {
        var gateway = mock(StripeCheckoutGateway.class);
        var service = mock(PaymentService.class);
        var users = mock(UserRepository.class);
        var settlement = mock(StripePaymentSettlementService.class);
        when(users.findById(user)).thenReturn(Optional.of(new User(user, "test@example.test", "", "Test",
                "CUSTOMER", "ACTIVE", OffsetDateTime.now(), 1, null, null)));
        when(service.createStripe(eq(user), eq("REQ"), eq("key"), any())).thenReturn(attempt("STRIPE", "CREATED"));
        when(gateway.retrieve("cs_test")).thenThrow(new IllegalStateException("Timeout"));
        var config = new StripeProperties(true, "sk_test_dummy", "", 30, "https://example.test/");
        var workflow = new StripePaymentWorkflowService(config, gateway, service, payments, settlement, users, null, null, null);
        assertEquals("Timeout", assertThrows(IllegalStateException.class,
                () -> workflow.create(user, "REQ", "key")).getMessage());
        verifyNoInteractions(settlement);
        verify(service).createStripe(eq(user), eq("REQ"), eq("key"),
                argThat(end -> end.isAfter(OffsetDateTime.now().plusMinutes(30))));
    }

    @Test
    void conflictingIntentOnSettledPaymentRequiresReconciliation() {
        when(payments.lock(id)).thenReturn(Optional.of(attempt("STRIPE", "SUCCEEDED")));
        var settlement = new StripePaymentSettlementService(payments, null, null, orders, discounts);
        assertThrows(IllegalStateException.class, () -> settlement.succeed(id, "pi_another"));
    }

    @Test
    void mismatchedOrderTotalCannotStartFulfilment() {
        var service = new SuccessfulPaymentSettlementService(orders, discounts, null, null);
        var wrongTotal = new Payment(id, order, "SO-TEST", user, "PAY-TEST", "STRIPE", "pi_test", "cs_test",
                9500, 10000, 0, 2500, "AUD", "PENDING_PAYMENT", "SUCCEEDED", "key",
                null, null, null, null, null, null, null, null);
        assertThrows(IllegalStateException.class, () -> service.settle(wrongTotal));
        verifyNoInteractions(orders, discounts);
    }

    @Test
    void delayedStripeSuccessCannotSilentlyCancelANewerPayment() {
        when(payments.lock(id)).thenReturn(Optional.of(attempt("STRIPE", "CANCELLED")));
        when(payments.hasOtherActiveAttempt(order, id)).thenReturn(true);
        var settlement = new StripePaymentSettlementService(payments, null, null, orders, discounts);
        assertThrows(IllegalStateException.class, () -> settlement.succeed(id, "pi_test"));
        verifyNoInteractions(discounts);
        verify(payments, never()).markStripeSucceeded(any(), any());
    }
}
