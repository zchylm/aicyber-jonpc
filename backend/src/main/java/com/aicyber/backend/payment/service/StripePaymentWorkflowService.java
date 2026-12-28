package com.aicyber.backend.payment.service;

import com.aicyber.backend.auth.model.User;
import com.aicyber.backend.auth.repository.UserRepository;
import com.aicyber.backend.invoice.model.SalesInvoice;
import com.aicyber.backend.invoice.service.InvoiceDeliveryService;
import com.aicyber.backend.invoice.service.InvoiceService;
import com.aicyber.backend.payment.config.StripeProperties;
import com.aicyber.backend.payment.dto.StripePaymentResponse;
import com.aicyber.backend.payment.model.Payment;
import com.aicyber.backend.payment.model.PaymentSettlement;
import com.aicyber.backend.payment.repository.PaymentRepository;
import com.aicyber.backend.payment.stripe.StripeCheckoutGateway;
import com.aicyber.backend.reward.dto.RewardEntryResponse;
import com.aicyber.backend.reward.dto.RewardMeResponse;
import com.aicyber.backend.reward.service.RewardQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class StripePaymentWorkflowService {
    private static final Logger LOGGER = LoggerFactory.getLogger(StripePaymentWorkflowService.class);
    private static final Set<String> HANDLED_EVENTS = Set.of(
            "checkout.session.completed",
            "checkout.session.async_payment_succeeded",
            "checkout.session.async_payment_failed",
            "checkout.session.expired"
    );

    private final StripeProperties properties;
    private final StripeCheckoutGateway stripe;
    private final PaymentService paymentService;
    private final PaymentRepository payments;
    private final StripePaymentSettlementService settlement;
    private final UserRepository users;
    private final RewardQueryService rewardQueryService;
    private final InvoiceService invoiceService;
    private final InvoiceDeliveryService invoiceDeliveryService;

    public StripePaymentWorkflowService(
            StripeProperties properties,
            StripeCheckoutGateway stripe,
            PaymentService paymentService,
            PaymentRepository payments,
            StripePaymentSettlementService settlement,
            UserRepository users,
            RewardQueryService rewardQueryService,
            InvoiceService invoiceService,
            InvoiceDeliveryService invoiceDeliveryService
    ) {
        this.properties = properties;
        this.stripe = stripe;
        this.paymentService = paymentService;
        this.payments = payments;
        this.settlement = settlement;
        this.users = users;
        this.rewardQueryService = rewardQueryService;
        this.invoiceService = invoiceService;
        this.invoiceDeliveryService = invoiceDeliveryService;
    }

    public StripePaymentResponse create(UUID userId, String requestReference, String idempotencyKey) {
        properties.requireCheckoutConfigured();
        User user = users.findById(userId).orElseThrow(() -> new IllegalArgumentException("User account not found"));
        // Stripe checks its 30-minute minimum on arrival, after DB and network latency.
        OffsetDateTime expiresAt = OffsetDateTime.now().plusMinutes(Math.max(31, properties.checkoutMinutes()));
        Payment payment = paymentService.createStripe(userId, requestReference, idempotencyKey, expiresAt);
        if (!"CREATED".equals(payment.status())) return response(userId, payment, null);
        StripeCheckoutGateway.CheckoutSession session;
        if (payment.providerCheckoutSessionId() == null) {
            // Retrying the same Stripe idempotency key requires the original expiry too.
            OffsetDateTime deadline = payment.expiresAt() == null ? expiresAt : payment.expiresAt();
            if (!deadline.isAfter(OffsetDateTime.now())) {
                return response(userId, settlement.cancel(payment.id()), null);
            }
            session = stripe.create(payment, user.email(), deadline.toEpochSecond());
            payment = payments.attachStripeSession(payment.id(), session.id());
        } else {
            // A failed lookup says nothing about whether the existing session is payable.
            session = stripe.retrieve(payment.providerCheckoutSessionId());
        }
        return reconcile(userId, payment, session);
    }

    public StripePaymentResponse status(UUID userId, UUID paymentId) {
        properties.requireCheckoutConfigured();
        Payment payment = payments.findOwned(paymentId, userId)
                .orElseThrow(() -> new IllegalArgumentException("Stripe payment was not found for this account"));
        if (!"STRIPE".equals(payment.provider())) throw new IllegalArgumentException("Payment is not a Stripe payment");
        if ("SUCCEEDED".equals(payment.status()) || payment.providerCheckoutSessionId() == null) {
            return response(userId, payment, null);
        }
        return reconcile(userId, payment, stripe.retrieve(payment.providerCheckoutSessionId()));
    }

    private StripePaymentResponse reconcile(UUID userId, Payment payment, StripeCheckoutGateway.CheckoutSession session) {
        if (!payment.providerCheckoutSessionId().equals(session.id())) {
            throw new IllegalStateException("Unexpected Stripe Checkout session");
        }
        String checkoutUrl = null;
        if ("paid".equals(session.paymentStatus())) {
            validateAmount(payment, session.amountTotal(), session.currency());
            complete(payment, session.paymentIntentId());
            payment = payments.findOwned(payment.id(), userId).orElseThrow();
        } else if ("complete".equals(session.status())) {
            payment = settlement.markProcessing(payment.id());
        } else if ("expired".equals(session.status())) {
            payment = settlement.cancel(payment.id());
        } else if ("CREATED".equals(payment.status())) {
            if (!"open".equals(session.status()) || session.url() == null || session.url().isBlank()) {
                throw new IllegalStateException("Unable to verify Stripe Checkout. Resume this payment in My Orders.");
            }
            checkoutUrl = session.url();
        }
        return response(userId, payment, checkoutUrl);
    }

    public void handleWebhook(String payload, String signature) {
        StripeCheckoutGateway.CheckoutEvent event = stripe.parseWebhook(payload, signature);
        if (!HANDLED_EVENTS.contains(event.type())) return;
        if (event.checkoutSessionId() == null) throw new IllegalArgumentException("Stripe Checkout session is missing");
        Payment payment = payments.findByStripeSession(event.checkoutSessionId())
                .orElseThrow(() -> new IllegalArgumentException("Stripe Checkout session is not recognised"));
        validateAmount(payment, event.amountTotal(), event.currency());

        switch (event.type()) {
            case "checkout.session.completed" -> {
                if ("paid".equals(event.paymentStatus())) complete(payment, event.paymentIntentId());
                else settlement.markProcessing(payment.id());
            }
            case "checkout.session.async_payment_succeeded" -> {
                if (!"paid".equals(event.paymentStatus())) {
                    throw new IllegalStateException("Stripe has not confirmed payment");
                }
                complete(payment, event.paymentIntentId());
            }
            case "checkout.session.async_payment_failed" -> settlement.fail(payment.id(), "Stripe payment was not completed");
            case "checkout.session.expired" -> settlement.cancel(payment.id());
            default -> { }
        }
    }

    private PaymentSettlement complete(Payment payment, String paymentIntentId) {
        PaymentSettlement result = settlement.succeed(payment.id(), paymentIntentId);
        if (!result.newlySucceeded()) return result;
        try {
            invoiceDeliveryService.deliver(result.invoiceId());
        } catch (RuntimeException exception) {
            LOGGER.error("Invoice {} was issued but email delivery remains pending", result.invoiceId(), exception);
        }
        return result;
    }

    private void validateAmount(Payment payment, Long amount, String currency) {
        if (amount == null || amount != payment.amountCents()) {
            throw new IllegalStateException("Stripe payment amount does not match the order");
        }
        if (currency == null || !currency.toUpperCase(Locale.ROOT).equals(payment.currency())) {
            throw new IllegalStateException("Stripe payment currency does not match the order");
        }
    }

    private StripePaymentResponse response(UUID userId, Payment payment, String checkoutUrl) {
        SalesInvoice invoice = invoiceService.invoiceForOrder(payment.orderId()).orElse(null);
        RewardEntryResponse reward = rewardFor(userId, payment.orderReference());
        return new StripePaymentResponse(
                payment.id(), payment.paymentReference(), payment.orderId(), payment.orderReference(),
                payment.amountCents(), payment.productSubtotalCents(), payment.discountCents(), payment.shippingFeeCents(),
                payment.currency(), payment.status(), payment.failureReason(), checkoutUrl,
                invoice == null ? null : invoice.id(), invoice == null ? null : invoice.invoiceNumber(),
                reward == null ? ("SUCCEEDED".equals(payment.status()) ? "PROCESSING" : "NOT_ELIGIBLE") : "JOINED",
                "CREATED".equals(payment.status()) ? rewardQueryService.checkoutPreviewForOrder(userId, payment.orderId()) : null,
                reward
        );
    }

    private RewardEntryResponse rewardFor(UUID userId, String orderReference) {
        RewardMeResponse member = rewardQueryService.memberSummary(userId);
        return member.entries().stream().filter(entry -> entry.orderReference().equals(orderReference)).findFirst().orElse(null);
    }
}
