package com.aicyber.backend.order.repository;

import com.aicyber.backend.order.dto.OrderReservationResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class OrderReservationRepository {
    private final JdbcTemplate jdbc;

    public OrderReservationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public OrderReservationResponse find(UUID orderId) {
        return jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM system_sale_reservations
                              WHERE sales_order_id = ? AND expires_at > CURRENT_TIMESTAMP) AS stock_reserved,
                       EXISTS(SELECT 1 FROM reward_commitments
                              WHERE order_id = ? AND status = 'PROCESSING'
                                AND reservation_expires_at > CURRENT_TIMESTAMP) AS founder_reserved
                """, (rs, row) -> new OrderReservationResponse(rs.getBoolean("stock_reserved"), rs.getBoolean("founder_reserved")),
                orderId, orderId);
    }
}
