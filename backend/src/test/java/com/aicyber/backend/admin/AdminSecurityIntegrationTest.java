package com.aicyber.backend.admin;

import com.aicyber.backend.auth.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminSecurityIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtService jwtService;

    @Test
    void anonymousUserCannotAccessAdminApi() throws Exception {
        mockMvc.perform(get("/api/admin/overview"))
                .andExpect(status().isForbidden());
    }

    @Test
    void customerCannotAccessAdminApi() throws Exception {
        String token = createUser("CUSTOMER");

        mockMvc.perform(get("/api/admin/overview").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanReadOverviewAndOrders() throws Exception {
        String token = createUser("ADMIN");

        mockMvc.perform(get("/api/admin/overview").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalOrders").isNumber())
                .andExpect(jsonPath("$.failedRewardEvents").isNumber())
                .andExpect(jsonPath("$.ordersToday").isNumber())
                .andExpect(jsonPath("$.revenueTodayCents").isNumber())
                .andExpect(jsonPath("$.rewardsAllocatedTodayCents").isNumber())
                .andExpect(jsonPath("$.inventoryAlerts").isArray())
                .andExpect(jsonPath("$.recentActivity").isArray());

        mockMvc.perform(get("/api/admin/orders").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.total").isNumber());

        mockMvc.perform(get("/api/admin/rewards").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campaign.maxPositions").value(50))
                .andExpect(jsonPath("$.campaign.maxLiabilityCents").value(2_500_000))
                .andExpect(jsonPath("$.campaign.committedCents").isNumber())
                .andExpect(jsonPath("$.commitments").isArray());
    }

    @Test
    void taskCountsMatchFilteredOrdersBeyondTheFirstPage() throws Exception {
        String token = createUser("ADMIN");
        UUID user = jdbcTemplate.queryForObject("SELECT id FROM users WHERE display_name = 'Admin Security Test' LIMIT 1", UUID.class);
        jdbcTemplate.update("""
                INSERT INTO sales_orders (id,user_id,order_reference,amount_cents,product_subtotal_cents,status,created_at)
                SELECT gen_random_uuid(), ?, 'OPS-' || n, 733715, 733715,
                    CASE WHEN n <= 2 THEN 'PAID' ELSE 'PENDING_PAYMENT' END,
                    CURRENT_TIMESTAMP - (30 - n) * INTERVAL '1 minute'
                FROM generate_series(1,29) n
                """, user);
        jdbcTemplate.update("""
                INSERT INTO order_fulfilments(sales_order_id,status,delivered_at,issue_reported_at)
                SELECT id, CASE WHEN order_reference = 'OPS-1' THEN 'PREPARING' ELSE 'ISSUE_REPORTED' END,
                       CASE WHEN order_reference = 'OPS-2' THEN CURRENT_TIMESTAMP - INTERVAL '5 minutes' END,
                       CASE WHEN order_reference = 'OPS-2' THEN CURRENT_TIMESTAMP END
                FROM sales_orders WHERE user_id = ? AND status = 'PAID'
                """, user);
        jdbcTemplate.update("""
                INSERT INTO payments(id,order_id,payment_reference,provider,amount_cents,currency,status,idempotency_key,updated_at)
                SELECT gen_random_uuid(),id,'PAY-' || order_reference,
                    CASE WHEN order_reference='OPS-5' THEN 'BANK_TRANSFER' ELSE 'STRIPE' END,
                    733715,'AUD','PROCESSING',order_reference,CURRENT_TIMESTAMP -
                    CASE WHEN order_reference='OPS-4' THEN INTERVAL '1 minute' ELSE INTERVAL '1 hour' END
                FROM sales_orders WHERE user_id = ? AND order_reference IN ('OPS-3','OPS-4','OPS-5')
                """, user);
        String auth = "Bearer " + token;
        mockMvc.perform(get("/api/admin/overview").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentIssues").value(1))
                .andExpect(jsonPath("$.preparingOrders").value(1))
                .andExpect(jsonPath("$.deliveryIssues").value(1))
                .andExpect(jsonPath("$.missingInvoices").value(2));
        for (String queue : new String[]{"PAYMENT", "PREPARING", "DELIVERY", "MISSING_INVOICE"}) {
            mockMvc.perform(get("/api/admin/orders").header("Authorization", auth).param("queue", queue))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(queue.equals("MISSING_INVOICE") ? 2 : 1))
                    .andExpect(jsonPath("$.items[0].orderReference").value(
                            queue.equals("PAYMENT") ? "OPS-3" : queue.equals("PREPARING") ? "OPS-1" : "OPS-2"));
        }
        mockMvc.perform(get("/api/admin/orders").header("Authorization", auth).param("query", "OPS-").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.total").value(29));
    }

    private String createUser(String role) {
        UUID userId = UUID.randomUUID();
        String email = userId + "@example.com";
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, display_name, role, email_verified_at) " +
                        "VALUES (?, ?, 'test-password-hash', 'Admin Security Test', ?, CURRENT_TIMESTAMP)",
                userId, email, role
        );
        return jwtService.createToken(userId, email, role, 1);
    }
}
