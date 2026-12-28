package com.aicyber.backend.order.repository;

import com.aicyber.backend.configurator.dto.ConfiguratorSelection;
import com.aicyber.backend.order.dto.OrderHistoryResponse;
import com.aicyber.backend.order.dto.OrderSystemItemResponse;
import com.aicyber.backend.order.dto.OrderFulfilmentResponse;
import com.aicyber.backend.reward.dto.RewardEntryResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public class OrderHistoryRepository {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final OrderReservationRepository reservations;

    public OrderHistoryRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, OrderReservationRepository reservations) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.reservations = reservations;
    }

    public List<OrderHistoryResponse> findAllByUserId(UUID userId) {
        List<OrderHistoryResponse> orders = jdbcTemplate.query(
                "SELECT b.id, b.request_reference, b.direction, " +
                        "COALESCE(s.product_subtotal_cents, " +
                        "(SELECT SUM(si.line_total_cents) FROM build_request_system_items si WHERE si.build_request_id = b.id), " +
                        "CASE WHEN b.configuration_snapshot->'answers'->>'systemSku' IS NOT NULL AND b.estimated_price > 0 " +
                        "THEN b.estimated_price * 100::bigint END)::bigint AS product_subtotal_cents, " +
                        "b.status, b.created_at, b.configuration_snapshot, " +
                        "s.id AS sales_order_id, s.order_reference, s.status AS order_status, " +
                        "latest_payment.payment_reference, latest_payment.status AS payment_status, " +
                        "i.id AS invoice_id, i.invoice_number, i.issued_at AS invoice_issued_at, " +
                        "q.id AS quote_id, q.status AS quote_status, q.total_cents AS quote_total_cents, " +
                        "q.valid_until AS quote_valid_until, q.review_note AS quote_note, " +
                        "f.status AS fulfilment_status, f.carrier, f.tracking_number, f.dispatched_at, f.delivered_at, " +
                        "f.auto_confirm_at, f.received_at, f.issue_reported_at, f.issue_summary, " +
                        "c.id AS reward_id, c.founder_sequence, t.display_name AS reward_tier_name, " +
                        "c.rate_basis_points, c.cap_cents, c.purchase_amount_cents, c.cashback_amount_cents, " +
                        "c.status AS reward_status, c.locked_at, c.paid_at " +
                        "FROM build_requests b LEFT JOIN sales_orders s ON s.build_request_id = b.id " +
                        "LEFT JOIN LATERAL (SELECT p.payment_reference, p.status FROM payments p WHERE p.order_id = s.id " +
                        "ORDER BY p.created_at DESC, p.id DESC LIMIT 1) latest_payment ON TRUE " +
                        "LEFT JOIN sales_invoices i ON i.sales_order_id = s.id " +
                        "LEFT JOIN LATERAL (SELECT id, status, total_cents, valid_until, review_note FROM custom_build_quotes " +
                        "WHERE build_request_id = b.id ORDER BY version DESC LIMIT 1) q ON TRUE " +
                        "LEFT JOIN order_fulfilments f ON f.sales_order_id = s.id " +
                        "LEFT JOIN reward_commitments c ON c.order_id = s.id AND c.status <> 'VOID' " +
                        "LEFT JOIN reward_founder_tiers t ON t.id = c.tier_id " +
                        "WHERE b.user_id = ? AND b.status <> 'CANCELLED' ORDER BY b.created_at DESC",
                (resultSet, rowNum) -> map(resultSet), userId
        );
        return orders.stream().map(order -> new OrderHistoryResponse(
                order.id(), order.requestReference(), order.direction(), order.productSubtotalCents(), order.status(), order.createdAt(),
                order.configuration(), order.salesOrderId(), order.orderReference(), order.orderStatus(),
                order.paymentReference(), order.paymentStatus(), order.invoiceId(), order.invoiceNumber(),
                order.invoiceIssuedAt(), order.quoteId(), order.quoteStatus(), order.quoteTotalCents(),
                order.quoteValidUntil(), order.quoteNote(), order.fulfilment(), order.reward(), items(order.id()),
                order.salesOrderId() == null ? null : reservations.find(order.salesOrderId())
        )).toList();
    }

    private OrderHistoryResponse map(ResultSet resultSet) throws SQLException {
        try {
            return new OrderHistoryResponse(
                    resultSet.getObject("id", UUID.class),
                    resultSet.getString("request_reference"),
                    resultSet.getString("direction"),
                    resultSet.getObject("product_subtotal_cents", Long.class),
                    resultSet.getString("status"),
                    resultSet.getObject("created_at", OffsetDateTime.class),
                    objectMapper.readValue(resultSet.getString("configuration_snapshot"), ConfiguratorSelection.class),
                    resultSet.getObject("sales_order_id", UUID.class),
                    resultSet.getString("order_reference"),
                    resultSet.getString("order_status"),
                    resultSet.getString("payment_reference"),
                    resultSet.getString("payment_status"),
                    resultSet.getObject("invoice_id", UUID.class),
                    resultSet.getString("invoice_number"),
                    resultSet.getObject("invoice_issued_at", OffsetDateTime.class),
                    resultSet.getObject("quote_id", UUID.class),
                    resultSet.getString("quote_status"),
                    resultSet.getObject("quote_total_cents", Long.class),
                    resultSet.getObject("quote_valid_until", OffsetDateTime.class),
                    resultSet.getString("quote_note"),
                    mapFulfilment(resultSet),
                    mapReward(resultSet),
                    List.of(),
                    null
            );
        } catch (JsonProcessingException exception) {
            throw new SQLException("Order configuration is invalid", exception);
        }
    }

    private OrderFulfilmentResponse mapFulfilment(ResultSet resultSet) throws SQLException {
        if (resultSet.getString("fulfilment_status") == null) return null;
        return new OrderFulfilmentResponse(
                resultSet.getString("fulfilment_status"), resultSet.getString("carrier"),
                resultSet.getString("tracking_number"), resultSet.getObject("dispatched_at", OffsetDateTime.class),
                resultSet.getObject("delivered_at", OffsetDateTime.class),
                resultSet.getObject("auto_confirm_at", OffsetDateTime.class),
                resultSet.getObject("received_at", OffsetDateTime.class),
                resultSet.getObject("issue_reported_at", OffsetDateTime.class), resultSet.getString("issue_summary")
        );
    }

    private List<OrderSystemItemResponse> items(UUID buildRequestId) {
        return jdbcTemplate.query("""
                SELECT system_build_id, sku_snapshot, name_snapshot, unit_price_cents, quantity, line_total_cents
                FROM build_request_system_items WHERE build_request_id = ? ORDER BY created_at, id
                """, (resultSet, rowNum) -> new OrderSystemItemResponse(
                resultSet.getObject("system_build_id", UUID.class), resultSet.getString("sku_snapshot"),
                resultSet.getString("name_snapshot"), resultSet.getLong("unit_price_cents"),
                resultSet.getInt("quantity"), resultSet.getLong("line_total_cents")
        ), buildRequestId);
    }

    private RewardEntryResponse mapReward(ResultSet resultSet) throws SQLException {
        UUID rewardId = resultSet.getObject("reward_id", UUID.class);
        if (rewardId == null) return null;
        long purchase = resultSet.getLong("purchase_amount_cents");
        long cashback = resultSet.getLong("cashback_amount_cents");
        return new RewardEntryResponse(
                rewardId, resultSet.getString("order_reference"), resultSet.getLong("founder_sequence"),
                resultSet.getString("reward_tier_name"), resultSet.getInt("rate_basis_points"),
                resultSet.getLong("cap_cents"), purchase, cashback, purchase - cashback,
                resultSet.getString("reward_status"), resultSet.getObject("locked_at", OffsetDateTime.class),
                resultSet.getObject("paid_at", OffsetDateTime.class)
        );
    }
}
