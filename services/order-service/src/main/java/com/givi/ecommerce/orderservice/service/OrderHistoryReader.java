package com.givi.ecommerce.orderservice.service;

import com.givi.ecommerce.orderservice.common.Money;
import com.givi.ecommerce.orderservice.dto.OrderItemResponse;
import com.givi.ecommerce.orderservice.dto.OrderResponse;
import com.givi.ecommerce.orderservice.enums.OrderStatus;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Bounded read model. The service's existing read-only transaction also binds
 * JdbcTemplate to the same connection, keeping headers/items/count consistent.
 */
@Component
public class OrderHistoryReader {
    private final JdbcTemplate jdbc;
    public OrderHistoryReader(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean supports(Pageable pageable) {
        if (!pageable.isPaged() || pageable.getPageSize() > 100) return false;
        var sort = pageable.getSort().stream().toList();
        return sort.isEmpty() || (sort.size() == 1 && sort.getFirst().getProperty().equals("id")
                && !sort.getFirst().isIgnoreCase()
                && sort.getFirst().getNullHandling() == Sort.NullHandling.NATIVE);
    }

    public Page<OrderResponse> read(Long userId, Pageable pageable) {
        if (!supports(pageable)) throw new IllegalArgumentException("Unsupported history read shape");
        var rows = new LinkedHashMap<Long, OrderResponse>();
        // The only SQL fragment is selected from fixed direction constants;
        // identifiers/user input are never interpolated into the statement.
        String direction = pageable.getSort().getOrderFor("id") != null
                && pageable.getSort().getOrderFor("id").isDescending() ? "DESC" : "ASC";
        jdbc.query("""
                SELECT id,user_id,total_amount_amount,total_amount_currency,status,created_at,updated_at
                FROM orders WHERE user_id=? ORDER BY id
                """ + direction + " LIMIT ? OFFSET ?", (RowCallbackHandler) row -> {
            var response = new OrderResponse(row.getLong("id"), row.getLong("user_id"),
                    money(row, "total_amount_amount", "total_amount_currency"), status(row.getString("status")),
                    new ArrayList<>(), row.getObject("created_at", LocalDateTime.class),
                    row.getObject("updated_at", LocalDateTime.class));
            rows.put(response.getId(), response);
        }, userId, pageable.getPageSize(), pageable.getOffset());
        if (!rows.isEmpty()) {
            String parameters = String.join(",", Collections.nCopies(rows.size(), "?"));
            jdbc.query("""
                    SELECT order_id,id,product_id,quantity,price_amount,price_currency
                    FROM order_items WHERE order_id IN (
                    """ + parameters + ") ORDER BY order_id,id", (RowCallbackHandler) row -> {
                Integer quantity = row.getObject("quantity", Integer.class);
                if (quantity == null) throw new DataRetrievalFailureException("Missing stored order quantity");
                rows.get(row.getLong("order_id")).getItems().add(new OrderItemResponse(
                        row.getLong("id"), row.getLong("product_id"), quantity,
                        money(row, "price_amount", "price_currency")));
            }, rows.keySet().toArray());
        }
        rows.values().forEach(row -> row.setItems(List.copyOf(row.getItems())));
        return PageableExecutionUtils.getPage(new ArrayList<>(rows.values()), pageable, () -> {
            Long count = jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id=?", Long.class, userId);
            if (count == null) throw new DataRetrievalFailureException("Missing history count");
            return count;
        });
    }

    private static Money money(ResultSet row, String amount, String currency) throws SQLException {
        var value = row.getBigDecimal(amount);
        String unit = row.getString(currency);
        return value == null && unit == null ? null : new Money(value, unit);
    }
    private static OrderStatus status(String value) {
        if (value == null) return null;
        try { return OrderStatus.valueOf(value); }
        catch (IllegalArgumentException invalid) {
            throw new DataRetrievalFailureException("Invalid stored order status", invalid);
        }
    }
}
