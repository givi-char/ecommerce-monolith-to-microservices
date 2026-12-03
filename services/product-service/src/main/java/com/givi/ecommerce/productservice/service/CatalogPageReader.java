package com.givi.ecommerce.productservice.service;

import com.givi.ecommerce.productservice.common.Money;
import com.givi.ecommerce.productservice.dto.ProductResponse;
import com.givi.ecommerce.productservice.enums.ProductStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;
import org.springframework.data.domain.PageImpl;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Optional;

/** Single-statement read models: count/page share one statement snapshot,
 * without opening a separate physical transaction for a standalone API read.
 */
@Component
public class CatalogPageReader {
    private final JdbcTemplate jdbc;
    public CatalogPageReader(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean supports(Pageable pageable) {
        if (!pageable.isPaged() || pageable.getPageSize() > 100) return false;
        var sort = pageable.getSort().stream().toList();
        return sort.isEmpty() || (sort.size() == 1 && sort.getFirst().getProperty().equals("id")
                && !sort.getFirst().isIgnoreCase()
                && sort.getFirst().getNullHandling() == Sort.NullHandling.NATIVE);
    }

    public Page<ProductResponse> read(Pageable pageable) {
        if (!supports(pageable)) throw new IllegalArgumentException("Unsupported catalog read shape");
        String direction = pageable.getSort().getOrderFor("id") != null
                && pageable.getSort().getOrderFor("id").isDescending() ? "DESC" : "ASC";
        // LIMIT prevents derived-table merging in MySQL: category/brand joins
        // process only the requested IDs, not every row skipped by a deep offset.
        // Only these fixed direction constants enter SQL; page values are bound.
        String sql = """
                SELECT catalog_total.total_count,catalog_rows.*
                FROM (SELECT COUNT(*) AS total_count FROM products) catalog_total
                LEFT JOIN (
                SELECT p.id,p.name,p.description,p.price_amount,p.price_currency,p.sku,
                       p.image_url,p.status,p.seller_user_id,
                       c.id AS category_id,c.name AS category_name,
                       b.id AS brand_id,b.name AS brand_name
                FROM (SELECT id FROM products ORDER BY id
                """ + direction + " LIMIT ? OFFSET ?) page_ids " + """
                JOIN products p ON p.id=page_ids.id
                LEFT JOIN categories c ON c.id=p.category_id
                LEFT JOIN brands b ON b.id=p.brand_id
                ) catalog_rows ON 1=1
                ORDER BY catalog_rows.id
                """ + direction;
        var rows = new ArrayList<ProductResponse>();
        long[] total = {0};
        jdbc.query(sql, (RowCallbackHandler) row -> {
            total[0] = row.getLong("total_count");
            // The LEFT JOIN retains the exact count for an empty/out-of-range page.
            if (row.getObject("id") != null) rows.add(map(row, rows.size()));
        }, pageable.getPageSize(), pageable.getOffset());
        return new PageImpl<>(rows, pageable, total[0]);
    }

    public Optional<ProductResponse> readById(Long id) {
        return jdbc.query("""
                SELECT p.id,p.name,p.description,p.price_amount,p.price_currency,p.sku,
                       p.image_url,p.status,p.seller_user_id,
                       c.id AS category_id,c.name AS category_name,
                       b.id AS brand_id,b.name AS brand_name
                FROM products p
                LEFT JOIN categories c ON c.id=p.category_id
                LEFT JOIN brands b ON b.id=p.brand_id
                WHERE p.id=?
                """, this::map, id).stream().findFirst();
    }

    private ProductResponse map(ResultSet row, int index) throws SQLException {
        var amount = row.getBigDecimal("price_amount");
        String currency = row.getString("price_currency");
        return new ProductResponse(row.getLong("id"), row.getString("name"), row.getString("description"),
                amount == null && currency == null ? null : new Money(amount, currency),
                row.getString("sku"), row.getString("image_url"), ProductStatus.valueOf(row.getString("status")),
                row.getObject("category_id", Long.class), row.getString("category_name"),
                row.getObject("brand_id", Long.class), row.getString("brand_name"),
                row.getObject("seller_user_id", Long.class));
    }
}
