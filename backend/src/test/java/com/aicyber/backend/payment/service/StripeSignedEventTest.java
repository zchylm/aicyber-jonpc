package com.aicyber.backend.payment.service;

import com.aicyber.backend.invoice.service.InvoiceDeliveryService;
import com.aicyber.backend.payment.config.StripeProperties;
import com.aicyber.backend.payment.controller.StripePaymentController;
import com.aicyber.backend.payment.model.Payment;
import com.aicyber.backend.payment.model.PaymentSettlement;
import com.aicyber.backend.payment.repository.PaymentRepository;
import com.aicyber.backend.payment.stripe.StripeJavaCheckoutGateway;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

// Signed synthetic requests to the controller. No network, persistent orders or external mail.
class StripeSignedEventTest {
    private final String secret = "whsec_" + UUID.randomUUID();
    private final StripeProperties props = new StripeProperties(true, "sk_test_fixture", secret, 31, "https://example.test/");
    private final PaymentRepository repo = mock(PaymentRepository.class);
    private final StripePaymentSettlementService settlement = mock(StripePaymentSettlementService.class);
    private final InvoiceDeliveryService delivery = mock(InvoiceDeliveryService.class);
    private final Payment pay = new Payment(UUID.randomUUID(), UUID.randomUUID(), "SO-TEST", UUID.randomUUID(),
            "PAY-TEST", "STRIPE", null, "cs_test_local", 239905, 249900, 12495, 2500, "AUD", "PENDING_PAYMENT",
            "CREATED", "key", null, null, null, null, null, null, null, null);
    private final StripePaymentController controller = new StripePaymentController(new StripePaymentWorkflowService(
            props, new StripeJavaCheckoutGateway(props), null, repo, settlement, null, null, null, delivery));

    StripeSignedEventTest() {
        when(repo.findByStripeSession("cs_test_local")).thenReturn(Optional.of(pay));
    }

    private String event(String type, String status) {
        return """
                {"id":"evt_%s","object":"event","api_version":"2026-09-30.endive","livemode":false,
                 "type":"checkout.session.%s","data":{"object":{"object":"checkout.session","id":"cs_test_local",
                 "livemode":false,"amount_total":239905,"currency":"aud","payment_status":"%s","payment_intent":"pi_local"}}}
                """.formatted(type, type, status);
    }

    private String sign(String body, int ageSeconds) throws Exception {
        long time = Instant.now().getEpochSecond() - ageSeconds;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
        return "t=" + time + ",v1=" + HexFormat.of().formatHex(mac.doFinal((time + "." + body).getBytes(UTF_8)));
    }

    private void send(String body) throws Exception { controller.webhook(body, sign(body, 0)); }

    private void reject(String body, String signature) {
        var error = assertThrows(ResponseStatusException.class, () -> controller.webhook(body, signature));
        assertEquals(400, error.getStatusCode().value());
        verifyNoInteractions(settlement, delivery);
    }

    @Test void paid() throws Exception {
        UUID invoice = UUID.randomUUID();
        when(settlement.succeed(pay.id(), "pi_local")).thenReturn(new PaymentSettlement(pay, true, invoice));
        send(event("completed", "paid"));
        verify(delivery).deliver(invoice);
    }

    @Test void delayedSuccessAndDuplicate() throws Exception {
        send(event("completed", "unpaid"));
        verify(settlement).markProcessing(pay.id());
        verifyNoMoreInteractions(settlement);
        verifyNoInteractions(delivery);
        UUID invoice = UUID.randomUUID();
        when(settlement.succeed(pay.id(), "pi_local")).thenReturn(new PaymentSettlement(pay, true, invoice),
                new PaymentSettlement(pay, false, invoice));
        String body = event("async_payment_succeeded", "paid");
        send(body);
        send(body);
        verify(settlement, times(2)).succeed(pay.id(), "pi_local");
        verify(delivery, times(1)).deliver(invoice);
    }

    @Test void failed() throws Exception {
        send(event("async_payment_failed", "unpaid"));
        verify(settlement).fail(eq(pay.id()), anyString());
        verifyNoInteractions(delivery);
    }

    @Test void expired() throws Exception {
        send(event("expired", "unpaid"));
        verify(settlement).cancel(pay.id());
        verifyNoInteractions(delivery);
    }

    @Test void changedBody() throws Exception {
        String body = event("completed", "paid");
        reject(body + " ", sign(body, 0));
        verifyNoInteractions(repo);
    }

    @Test void stale() throws Exception {
        String body = event("completed", "paid");
        reject(body, sign(body, 900));
        verifyNoInteractions(repo);
    }

    @Test void wrongAmount() throws Exception {
        String body = event("completed", "paid").replace("239905", "239904");
        reject(body, sign(body, 0));
    }

    @Test void wrongCurrency() throws Exception {
        String body = event("completed", "paid").replace("aud", "usd");
        reject(body, sign(body, 0));
    }

    @Test void unknownSession() throws Exception {
        String body = event("completed", "paid").replace("cs_test_local", "cs_test_unknown");
        reject(body, sign(body, 0));
    }
}
