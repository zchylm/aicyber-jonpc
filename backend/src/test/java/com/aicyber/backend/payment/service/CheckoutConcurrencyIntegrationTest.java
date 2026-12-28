package com.aicyber.backend.payment.service;

import com.aicyber.backend.cart.CartCheckoutService;
import com.aicyber.backend.cart.dto.CartPreparationRequest;
import com.aicyber.backend.payment.model.Payment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

// Real commits on two connections. Only run in the disposable verification cluster.
@EnabledIfSystemProperty(named = "jonpc.isolatedTests", matches = "true")
@SpringBootTest(properties = "jonpc.catalog.demo-store-enabled=false")
@ActiveProfiles("local")
class CheckoutConcurrencyIntegrationTest {
    @Autowired CartCheckoutService cart;
    @Autowired PaymentService payments;
    @Autowired JdbcTemplate jdbc;

    @Test
    void lastFounderSlotAndLastUnitEachHaveOneWinner() throws Exception {
        assertEquals("jonpc_verify", jdbc.queryForObject("SELECT current_database()", String.class));
        UUID standard = stock("JON-STK-5060", 50);
        UUID upgraded = stock("JON-STK-5060-32GB", 2);
        for (int i = 0; i < 49; i++) assertTrue(buyer(standard).call().discountCents() > 0);

        // Different inventory rows so the stock lock cannot serialise this discount race.
        var discounts = race(buyer(standard), buyer(upgraded));
        assertEquals(1, discounts.stream().filter(outcome -> outcome == Outcome.DISCOUNTED).count());
        assertEquals(1, discounts.stream().filter(outcome -> outcome == Outcome.FULL_PRICE).count());
        var stock = race(buyer(upgraded), buyer(upgraded));
        assertEquals(1, stock.stream().filter(outcome -> outcome == Outcome.SOLD_OUT).count());
        assertEquals(1, stock.stream().filter(outcome -> outcome == Outcome.FULL_PRICE).count());
        assertEquals(2, jdbc.queryForObject("""
                SELECT SUM(quantity) FROM system_sale_reservations
                WHERE system_build_id = ? AND expires_at > CURRENT_TIMESTAMP
                """, Integer.class, upgraded));
    }

    private UUID stock(String code, int quantity) {
        UUID id = jdbc.queryForObject("SELECT id FROM system_builds WHERE code = ?", UUID.class, code);
        jdbc.update("UPDATE system_builds SET sale_enabled = TRUE, preview_enabled = TRUE WHERE id = ?", id);
        assertEquals(1, jdbc.update("UPDATE system_inventory_balances SET on_hand_quantity = ? WHERE system_build_id = ?", quantity, id));
        return id;
    }

    private Callable<Payment> buyer(UUID system) {
        UUID user = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, password_hash, display_name, email_verified_at)
                VALUES (?, ?, 'hash', 'Test Buyer', CURRENT_TIMESTAMP)
                """, user, user + "@example.test");
        String reference = cart.prepare(user, new CartPreparationRequest(
                List.of(new CartPreparationRequest.Item(system, 1)))).requestReference();
        jdbc.update("""
                INSERT INTO build_delivery_details
                    (build_request_id, recipient_name, phone, address_line_1, suburb, state, postcode)
                SELECT id, 'Test Buyer', '0412345678', '1 Test St', 'Melbourne', 'VIC', '3000'
                FROM build_requests WHERE request_reference = ?
                """, reference);
        return () -> payments.createMockCheckout(user, reference, UUID.randomUUID().toString());
    }

    private List<Outcome> race(Callable<Payment> first, Callable<Payment> second) throws Exception {
        var start = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var a = workers.submit(() -> checkout(start, first));
            var b = workers.submit(() -> checkout(start, second));
            return List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        } finally {
            workers.shutdownNow();
        }
    }

    private Outcome checkout(CyclicBarrier start, Callable<Payment> buyer) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            return buyer.call().discountCents() > 0 ? Outcome.DISCOUNTED : Outcome.FULL_PRICE;
        } catch (IllegalStateException e) {
            if (e.getMessage().endsWith("does not have enough stock")) return Outcome.SOLD_OUT;
            throw e;
        }
    }

    private enum Outcome { DISCOUNTED, FULL_PRICE, SOLD_OUT }
}
