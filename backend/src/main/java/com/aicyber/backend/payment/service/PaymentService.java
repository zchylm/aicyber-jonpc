package com.aicyber.backend.payment.service;

import com.aicyber.backend.auth.model.User;
import com.aicyber.backend.auth.repository.UserRepository;
import com.aicyber.backend.order.model.SalesOrder;
import com.aicyber.backend.order.service.SalesOrderService;
import com.aicyber.backend.payment.model.Payment;
import com.aicyber.backend.payment.config.BankTransferProperties;
import com.aicyber.backend.payment.repository.PaymentRepository;
import com.aicyber.backend.reward.service.FounderDiscountService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.time.OffsetDateTime;
import java.util.UUID;

@Service
public class PaymentService {
    private final UserRepository userRepository;
    private final SalesOrderService salesOrderService;
    private final PaymentRepository repository;
    private final JdbcTemplate jdbc;
    private final BankTransferProperties bankTransferProperties;
    private final FounderDiscountService founderDiscounts;

    public PaymentService(UserRepository userRepository, SalesOrderService salesOrderService, PaymentRepository repository, JdbcTemplate jdbc, BankTransferProperties bankTransferProperties, FounderDiscountService founderDiscounts) {
        this.userRepository = userRepository;
        this.salesOrderService = salesOrderService;
        this.repository = repository;
        this.jdbc = jdbc;
        this.bankTransferProperties = bankTransferProperties;
        this.founderDiscounts = founderDiscounts;
    }

    @Transactional
    public Payment createMockCheckout(UUID userId, String requestReference, String idempotencyKey) {
        String key = validateCheckout(userId, requestReference, idempotencyKey);
        Payment existing = existingAttempt(userId, requestReference, key, "MOCK");
        if (existing != null) return existing;
        SalesOrder order = salesOrderService.createFromBuildRequest(userId, requestReference);
        if (!"PENDING_PAYMENT".equals(order.status())) {
            return repository.findSuccessfulByOrder(order.id())
                    .orElseThrow(() -> new IllegalStateException("Sales order is not awaiting payment"));
        }
        founderDiscounts.reserve(order.id(), userId, OffsetDateTime.now().plusMinutes(30));
        order = salesOrderService.find(order.id());
        return repository.create(order, paymentReference(), key);
    }

    @Transactional
    public Payment createBankTransfer(UUID userId, String requestReference, String idempotencyKey) {
        bankTransferProperties.requireConfigured();
        String key = validateCheckout(userId, requestReference, idempotencyKey);
        Payment active = existingAttempt(userId, requestReference, key, "BANK_TRANSFER");
        if (active != null) return active;
        OffsetDateTime expiresAt = OffsetDateTime.now().plusHours(bankTransferProperties.reservationHours());
        SalesOrder order = salesOrderService.createFromBuildRequest(userId, requestReference, expiresAt);
        if (!"PENDING_PAYMENT".equals(order.status())) {
            return repository.findSuccessfulByOrder(order.id())
                    .orElseThrow(() -> new IllegalStateException("Sales order is not awaiting payment"));
        }
        founderDiscounts.reserve(order.id(), userId, expiresAt);
        order = salesOrderService.find(order.id());
        return repository.createBankTransfer(order, bankReference(), key, expiresAt);
    }

    @Transactional
    public Payment createStripe(UUID userId, String requestReference, String idempotencyKey, OffsetDateTime expiresAt) {
        String key = validateCheckout(userId, requestReference, idempotencyKey);
        Payment active = existingAttempt(userId, requestReference, key, "STRIPE");
        if (active != null) return active;
        SalesOrder order = salesOrderService.createFromBuildRequest(userId, requestReference, expiresAt);
        if (!"PENDING_PAYMENT".equals(order.status())) {
            return repository.findSuccessfulByOrder(order.id())
                    .orElseThrow(() -> new IllegalStateException("Sales order is not awaiting payment"));
        }
        founderDiscounts.reserve(order.id(), userId, expiresAt);
        order = salesOrderService.find(order.id());
        return repository.createStripe(order, stripeReference(), key, expiresAt);
    }

    private Payment existingAttempt(UUID userId, String reference, String key, String provider) {
        UUID orderId = jdbc.query("""
                SELECT s.id FROM sales_orders s JOIN build_requests b ON b.id = s.build_request_id
                WHERE b.user_id = ? AND b.request_reference = ? FOR UPDATE OF s
                """, (rs, row) -> rs.getObject(1, UUID.class), userId, reference).stream().findFirst().orElse(null);
        if (orderId == null) return null;
        Payment attempt = repository.existingAttempt(orderId, key).orElse(null);
        if (attempt != null && !provider.equals(attempt.provider())) {
            throw new IllegalStateException("Resume the existing payment in My Orders. Close it before changing payment method.");
        }
        return attempt;
    }

    private String validateCheckout(UUID userId, String requestReference, String idempotencyKey) {
        requireVerifiedEmail(userId);
        String key = requireIdempotencyKey(idempotencyKey);
        // Serialise first checkout, delivery edits and cancellation even before an order exists.
        boolean owned = !jdbc.queryForList("""
                SELECT id FROM build_requests WHERE user_id = ? AND request_reference = ?
                  AND status <> 'CANCELLED' FOR UPDATE
                """, UUID.class, userId, requestReference).isEmpty();
        if (!owned) throw new IllegalArgumentException("Build request not found for this account");
        Long completeAddress = jdbc.queryForObject("""
                SELECT COUNT(*) FROM build_requests b
                JOIN build_delivery_details d ON d.build_request_id = b.id
                WHERE b.user_id = ? AND b.request_reference = ?
                  AND d.recipient_name <> '' AND d.phone <> ''
                  AND (d.delivery_method = 'PICKUP' OR (d.address_line_1 <> ''
                       AND d.suburb <> '' AND d.state <> '' AND d.postcode <> ''))
                """, Long.class, userId, requestReference);
        if (completeAddress == null || completeAddress == 0)
            throw new IllegalStateException("Confirm a complete delivery address before payment");
        return key;
    }

    private void requireVerifiedEmail(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User account not found"));
        if (user.emailVerifiedAt() == null) {
            throw new IllegalStateException("Verify your email before checkout");
        }
    }

    private String requireIdempotencyKey(String value) {
        if (value == null || value.isBlank() || value.trim().length() > 120) {
            throw new IllegalArgumentException("A valid payment idempotency key is required");
        }
        return value.trim();
    }

    private String paymentReference() {
        String suffix = UUID.randomUUID().toString().replace("-", "")
                .substring(0, 12).toUpperCase(Locale.ROOT);
        return "PAY-" + suffix;
    }

    private String bankReference() {
        String suffix = UUID.randomUUID().toString().replace("-", "")
                .substring(0, 10).toUpperCase(Locale.ROOT);
        return "JON-" + suffix;
    }

    private String stripeReference() {
        String suffix = UUID.randomUUID().toString().replace("-", "")
                .substring(0, 12).toUpperCase(Locale.ROOT);
        return "STR-" + suffix;
    }
}
