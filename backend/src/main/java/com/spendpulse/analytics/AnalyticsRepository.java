package com.spendpulse.analytics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Repository
class AnalyticsRepository {
    private final JdbcTemplate jdbc;

    AnalyticsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<DailyTotal> daily(UUID userId, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT transaction_date,
                    coalesce(sum(amount) FILTER (WHERE direction = 'EXPENSE'), 0) AS spend,
                    coalesce(sum(amount) FILTER (WHERE direction = 'INCOME'), 0) AS income
                FROM transactions
                WHERE user_id = ? AND transaction_date BETWEEN ? AND ?
                GROUP BY transaction_date
                ORDER BY transaction_date
                """, (rs, row) -> new DailyTotal(rs.getObject("transaction_date", LocalDate.class),
                rs.getBigDecimal("spend"), rs.getBigDecimal("income")), userId, from, through);
    }

    List<MerchantTotal> topMerchants(UUID userId, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT min(btrim(merchant)) AS merchant, sum(amount) AS amount, count(*) AS transactions
                FROM transactions
                WHERE user_id = ? AND transaction_date BETWEEN ? AND ? AND direction = 'EXPENSE'
                GROUP BY normalized_merchant
                ORDER BY amount DESC, normalized_merchant
                LIMIT 5
                """, (rs, row) -> new MerchantTotal(rs.getString("merchant"), rs.getBigDecimal("amount"),
                rs.getLong("transactions")), userId, from, through);
    }

    List<CategoryTotal> categoryTotals(UUID userId, LocalDate priorStart, LocalDate start, LocalDate through) {
        return jdbc.query("""
                WITH categorized AS (
                    SELECT transaction_date, amount, coalesce(nullif(btrim(category), ''), 'Uncategorized') AS name
                    FROM transactions
                    WHERE user_id = ? AND transaction_date BETWEEN ? AND ? AND direction = 'EXPENSE'
                )
                SELECT min(name) AS category,
                    coalesce(sum(amount) FILTER (WHERE transaction_date >= ?), 0) AS current_amount,
                    coalesce(sum(amount) FILTER (WHERE transaction_date < ?), 0) AS previous_amount
                FROM categorized
                GROUP BY lower(name)
                ORDER BY current_amount DESC, lower(name)
                """, (rs, row) -> new CategoryTotal(rs.getString("category"), rs.getBigDecimal("current_amount"),
                rs.getBigDecimal("previous_amount")), userId, priorStart, through, start, start);
    }

    List<CategorySpend> categorySpend(UUID userId, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT min(coalesce(nullif(btrim(category), ''), 'Uncategorized')) AS category,
                    sum(amount) AS total_amount, count(*) AS transaction_count
                FROM transactions
                WHERE user_id = ? AND direction = 'EXPENSE' AND transaction_date BETWEEN ? AND ?
                GROUP BY lower(coalesce(nullif(btrim(category), ''), 'Uncategorized'))
                ORDER BY total_amount DESC, category
                """, (rs, row) -> new CategorySpend(rs.getString("category"), rs.getBigDecimal("total_amount"),
                rs.getLong("transaction_count")), userId, from, through);
    }

    List<ChildSpend> topMerchantsByCategory(UUID userId, LocalDate from, LocalDate through) {
        return jdbc.query("""
                WITH ranked AS (
                    SELECT min(coalesce(nullif(btrim(category), ''), 'Uncategorized')) AS category_name,
                        min(btrim(merchant)) AS merchant_name, sum(amount) AS total_amount,
                        row_number() OVER (PARTITION BY lower(coalesce(nullif(btrim(category), ''), 'Uncategorized'))
                                           ORDER BY sum(amount) DESC, normalized_merchant) AS rn
                    FROM transactions
                    WHERE user_id = ? AND direction = 'EXPENSE' AND transaction_date BETWEEN ? AND ?
                    GROUP BY lower(coalesce(nullif(btrim(category), ''), 'Uncategorized')), normalized_merchant
                )
                SELECT category_name AS category, merchant_name, total_amount
                FROM ranked WHERE rn <= 5
                ORDER BY category, total_amount DESC
                """, (rs, row) -> new ChildSpend(rs.getString("category"), rs.getString("merchant_name"),
                rs.getBigDecimal("total_amount")), userId, from, through);
    }

    List<MerchantSpend> merchantsInCategory(UUID userId, String category, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT min(btrim(merchant)) AS merchant, sum(amount) AS total_amount, count(*) AS transaction_count
                FROM transactions
                WHERE user_id = ? AND direction = 'EXPENSE' AND transaction_date BETWEEN ? AND ?
                  AND lower(coalesce(nullif(btrim(category), ''), 'Uncategorized')) = lower(?)
                GROUP BY normalized_merchant
                ORDER BY total_amount DESC, normalized_merchant
                LIMIT 10
                """, (rs, row) -> new MerchantSpend(rs.getString("merchant"), rs.getBigDecimal("total_amount"),
                rs.getLong("transaction_count")), userId, from, through, category.strip());
    }

    List<ItemSpend> itemsInCategory(UUID userId, String category, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT min(btrim(ti.item_name)) AS item_name, sum(ti.total_price) AS total_spend,
                    coalesce(sum(ti.quantity), 0) AS units,
                    coalesce(sum(ti.total_price) FILTER (WHERE ti.unit_price IS NOT NULL)
                             / nullif(sum(ti.quantity) FILTER (WHERE ti.unit_price IS NOT NULL), 0),
                             case when sum(ti.quantity) > 0 then sum(ti.total_price) / sum(ti.quantity) end) AS avg_unit_price,
                    count(*) AS purchases
                FROM transaction_items ti
                JOIN transactions t ON t.id = ti.transaction_id AND t.user_id = ti.user_id
                WHERE ti.user_id = ? AND t.direction = 'EXPENSE' AND t.transaction_date BETWEEN ? AND ?
                  AND lower(coalesce(nullif(btrim(t.category), ''), 'Uncategorized')) = lower(?)
                GROUP BY lower(btrim(ti.item_name))
                ORDER BY total_spend DESC, item_name
                LIMIT 10
                """, (rs, row) -> new ItemSpend(rs.getString("item_name"), rs.getBigDecimal("total_spend"),
                rs.getBigDecimal("units"), rs.getBigDecimal("avg_unit_price"), rs.getLong("purchases")),
                userId, from, through, category.strip());
    }

    List<DaySpend> dailyInCategory(UUID userId, String category, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT transaction_date, sum(amount) AS total_amount
                FROM transactions
                WHERE user_id = ? AND direction = 'EXPENSE' AND transaction_date BETWEEN ? AND ?
                  AND lower(coalesce(nullif(btrim(category), ''), 'Uncategorized')) = lower(?)
                GROUP BY transaction_date
                ORDER BY transaction_date
                """, (rs, row) -> new DaySpend(rs.getObject("transaction_date", LocalDate.class),
                rs.getBigDecimal("total_amount")), userId, from, through, category.strip());
    }

    java.util.Optional<BiggestBill> biggestBill(UUID userId, String category, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT t.id, t.transaction_date, min(btrim(t.merchant)) AS merchant, t.amount,
                    count(ti.id) AS item_count
                FROM transactions t
                LEFT JOIN transaction_items ti ON ti.transaction_id = t.id AND ti.user_id = t.user_id
                WHERE t.user_id = ? AND t.direction = 'EXPENSE' AND t.transaction_date BETWEEN ? AND ?
                  AND lower(coalesce(nullif(btrim(t.category), ''), 'Uncategorized')) = lower(?)
                GROUP BY t.id
                ORDER BY t.amount DESC, t.transaction_date DESC
                LIMIT 1
                """, (rs, row) -> new BiggestBill(rs.getObject("id", UUID.class),
                rs.getObject("transaction_date", LocalDate.class), rs.getString("merchant"),
                rs.getBigDecimal("amount"), rs.getLong("item_count")), userId, from, through, category.strip())
                .stream().findFirst();
    }

    List<ItemCountRow> merchantItemCounts(UUID userId, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT t.bucket, t.normalized_merchant, count(ti.id) AS item_count
                FROM (
                    SELECT *, (""" + BUCKET_CASE + """
                    ) AS bucket FROM transactions
                    WHERE user_id = ? AND direction = 'EXPENSE' AND transaction_date BETWEEN ? AND ?
                ) t
                JOIN transaction_items ti ON ti.transaction_id = t.id AND ti.user_id = t.user_id
                GROUP BY t.bucket, t.normalized_merchant
                """, (rs, row) -> new ItemCountRow(rs.getString("bucket"),
                rs.getString("normalized_merchant"), rs.getLong("item_count")), userId, from, through);
    }

    record ItemCountRow(String bucket, String normalizedMerchant, long itemCount) {}

    record CategorySpend(String category, BigDecimal totalAmount, long transactionCount) {}

    record ChildSpend(String category, String name, BigDecimal totalAmount) {}

    record MerchantSpend(String merchant, BigDecimal totalAmount, long transactionCount) {}

    record ItemSpend(String itemName, BigDecimal totalSpend, BigDecimal unitsPurchased,
                     BigDecimal avgUnitPrice, long purchaseCount) {}

    record DaySpend(LocalDate date, BigDecimal totalAmount) {}

    record BiggestBill(UUID id, LocalDate date, String merchant, BigDecimal amount, long itemCount) {}

    // Maps a free-form stored category onto the fixed explorer buckets.
    // Keep in sync with WheelAnalytics.bucketOf.
    static final String BUCKET_CASE = """
            CASE
              WHEN lower(coalesce(category, '')) LIKE '%grocer%' THEN 'Groceries'
              WHEN lower(coalesce(category, '')) LIKE '%medplus%'
                   OR lower(coalesce(category, '')) LIKE '%pharmac%'
                   OR lower(coalesce(category, '')) LIKE '%medicine%'
                   OR lower(coalesce(category, '')) LIKE '%health%'
                   OR lower(coalesce(category, '')) LIKE '%medical%' THEN 'Medicine & Health'
              WHEN lower(coalesce(category, '')) LIKE '%subscription%' THEN 'Subscriptions'
              WHEN lower(coalesce(category, '')) LIKE '%transport%' OR lower(coalesce(category, '')) LIKE '%travel%'
                   OR lower(coalesce(category, '')) LIKE '%fuel%' THEN 'Transport'
              WHEN lower(coalesce(category, '')) LIKE '%utilit%' OR lower(coalesce(category, '')) LIKE '%electric%'
                   OR lower(coalesce(category, '')) LIKE '%household%' OR lower(coalesce(category, '')) LIKE '%rent%'
                   OR lower(coalesce(category, '')) LIKE '%broadband%' OR lower(coalesce(category, '')) LIKE '%wifi%'
                   OR lower(coalesce(category, '')) LIKE '%internet%' THEN 'Utilities'
              WHEN lower(coalesce(category, '')) LIKE '%food%' OR lower(coalesce(category, '')) LIKE '%dining%'
                   OR lower(coalesce(category, '')) LIKE '%restaurant%' OR lower(coalesce(category, '')) LIKE '%cafe%'
                   THEN 'Food & Dining'
              WHEN lower(coalesce(category, '')) LIKE '%entertainment%' OR lower(coalesce(category, '')) LIKE '%movie%'
                   OR lower(coalesce(category, '')) LIKE '%gaming%' OR lower(coalesce(category, '')) LIKE '%culture%'
                   THEN 'Entertainment'
              WHEN lower(coalesce(category, '')) LIKE '%shopping%' OR lower(coalesce(category, '')) LIKE '%apparel%'
                   OR lower(coalesce(category, '')) LIKE '%beauty%' OR lower(coalesce(category, '')) LIKE '%retail%'
                   THEN 'Shopping'
              ELSE 'Other'
            END
            """;

    List<BucketTxnRow> bucketTransactions(UUID userId, String bucket, LocalDate from, LocalDate through) {
        return jdbc.query("""
                SELECT t.id, t.transaction_date AS date, t.merchant, t.normalized_merchant, t.amount,
                    t.category, t.note, t.payment_mode, t.source,
                    ti.id AS item_id, ti.item_name, ti.quantity, ti.unit_price, ti.total_price,
                    ti.category AS item_category, ti.ocr_confidence
                FROM (
                    SELECT *, (""" + BUCKET_CASE + """
                    ) AS bucket FROM transactions
                    WHERE user_id = ? AND direction = 'EXPENSE' AND transaction_date BETWEEN ? AND ?
                ) t
                LEFT JOIN transaction_items ti ON ti.transaction_id = t.id AND ti.user_id = t.user_id
                WHERE t.bucket = ?
                ORDER BY t.transaction_date DESC, t.id DESC, ti.id ASC
                """, (rs, row) -> new BucketTxnRow(rs.getObject("id", UUID.class),
                rs.getObject("date", LocalDate.class), rs.getString("merchant"),
                rs.getString("normalized_merchant"), rs.getBigDecimal("amount"), rs.getString("category"),
                rs.getString("note"), rs.getString("payment_mode"), rs.getString("source"),
                rs.getObject("item_id", Long.class), rs.getString("item_name"), rs.getBigDecimal("quantity"),
                rs.getBigDecimal("unit_price"), rs.getBigDecimal("total_price"), rs.getString("item_category"),
                rs.getBigDecimal("ocr_confidence")), userId, from, through, bucket);
    }

    record BucketTxnRow(UUID id, LocalDate date, String merchant, String normalizedMerchant, BigDecimal amount,
                        String category, String note, String paymentMode, String source, Long itemId,
                        String itemName, BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalPrice,
                        String itemCategory, BigDecimal ocrConfidence) {}

    record DailyTotal(LocalDate date, BigDecimal spend, BigDecimal income) {}

    record MerchantTotal(String merchant, BigDecimal amount, long transactions) {}

    record CategoryTotal(String category, BigDecimal current, BigDecimal previous) {}
}
