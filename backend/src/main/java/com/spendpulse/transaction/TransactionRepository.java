package com.spendpulse.transaction;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class TransactionRepository {
    private static final String COLUMNS = """
            id, transaction_date AS date, merchant, amount, direction, category, note, payment_mode, tax, source,
            predicted_category
            """;
    private static final DataClassRowMapper<Entry> ENTRY_MAPPER = new DataClassRowMapper<>(Entry.class);

    private static final String BUCKET_CASE = """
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

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    public TransactionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        namedJdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    /**
     * Inserts an already reviewed transaction. The unique constraint decides duplicates atomically,
     * including when two imports submit the same transaction concurrently.
     */
    public boolean insertIfNew(UUID userId, LocalDate date, BigDecimal amount, String merchant, Direction direction) {
        return insert(userId, new TransactionInput(date, merchant, amount, direction, null, null, null, null),
                Source.MANUAL).isPresent();
    }

    Optional<Entry> insert(UUID userId, TransactionInput input, Source source) {
        return insert(userId, input, source, null);
    }

    Optional<Entry> insert(UUID userId, TransactionInput input, Source source, UUID receiptId) {
        return insert(userId, input, source, receiptId, null);
    }

    @Transactional
    Optional<Entry> insert(UUID userId, TransactionInput input, Source source, UUID receiptId, String prediction) {
        var inserted = jdbc.query("""
                INSERT INTO transactions
                    (user_id, transaction_date, amount, merchant, normalized_merchant, direction, dedup_hash,
                     category, note, payment_mode, tax, source, receipt_upload_id, predicted_category)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, dedup_hash) DO NOTHING
                RETURNING
                """ + COLUMNS, ENTRY_MAPPER, userId, input.date(), input.amount(), input.merchant(),
                TransactionDeduplication.normalizeMerchant(input.merchant()), input.direction().name(),
                TransactionDeduplication.hash(userId, input.date(), input.amount(), input.merchant()),
                TransactionInput.optional(input.category()), TransactionInput.optional(input.note()),
                TransactionInput.optional(input.paymentMode()), input.tax(), source.name(), receiptId, prediction)
                .stream().findFirst();
        inserted.ifPresent(entry -> saveItems(userId, entry.id(), input.items()));
        return inserted;
    }

    private void saveItems(UUID userId, UUID transactionId, List<TransactionInput.ItemInput> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("""
                INSERT INTO transaction_items
                    (transaction_id, user_id, item_name, quantity, unit_price, total_price, category, ocr_confidence)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, items.stream().map(item -> new Object[] {
                transactionId, userId, item.itemName().strip(),
                item.quantity() == null ? BigDecimal.ONE : item.quantity(), item.unitPrice(), item.totalPrice(),
                TransactionInput.optional(item.category()), item.ocrConfidence()
        }).toList());
    }

    private void replaceItems(UUID userId, UUID transactionId, List<TransactionInput.ItemInput> items) {
        jdbc.update("DELETE FROM transaction_items WHERE user_id = ? AND transaction_id = ?", userId, transactionId);
        saveItems(userId, transactionId, items);
    }

    Map<UUID, List<Item>> itemsFor(UUID userId, Collection<UUID> transactionIds) {
        if (transactionIds.isEmpty()) {
            return Map.of();
        }
        var items = namedJdbc.query("""
                SELECT id, transaction_id AS transactionId, item_name AS itemName, quantity,
                    unit_price AS unitPrice, total_price AS totalPrice, category,
                    ocr_confidence AS ocrConfidence
                FROM transaction_items
                WHERE user_id = :user AND transaction_id IN (:ids)
                ORDER BY transaction_id, id
                """, Map.of("user", userId, "ids", transactionIds),
                new DataClassRowMapper<>(Item.class));
        Map<UUID, List<Item>> byTransaction = new LinkedHashMap<>();
        for (Item item : items) {
            byTransaction.computeIfAbsent(item.transactionId(), ignored -> new java.util.ArrayList<>()).add(item);
        }
        return byTransaction;
    }

    UUID recordReceipt(UUID userId, String filename, String mediaType) {
        return jdbc.queryForObject("""
                INSERT INTO receipt_uploads (user_id, original_filename, media_type, status)
                VALUES (?, ?, ?, 'REVIEWED') RETURNING id
                """, UUID.class, userId, filename, mediaType);
    }

    Optional<Entry> find(UUID userId, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM transactions WHERE user_id = ? AND id = ?",
                ENTRY_MAPPER, userId, id).stream().findFirst();
    }

    Optional<Entry> findForUpdate(UUID userId, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM transactions WHERE user_id = ? AND id = ? FOR UPDATE",
                ENTRY_MAPPER, userId, id).stream().findFirst();
    }

    Page list(UUID userId, Filters filters) {
        var params = new MapSqlParameterSource("userId", userId);
        var where = new StringBuilder(" FROM transactions WHERE user_id = :userId");
        if (filters.search() != null) {
            where.append("""
                     AND (strpos(lower(merchant), lower(:search)) > 0
                       OR strpos(lower(coalesce(note, '')), lower(:search)) > 0
                       OR EXISTS (SELECT 1 FROM transaction_items ti
                                  WHERE ti.user_id = transactions.user_id
                                    AND ti.transaction_id = transactions.id
                                    AND strpos(lower(ti.item_name), lower(:search)) > 0))
                    """);
            params.addValue("search", filters.search());
        }
        if (filters.category() != null) {
            // Fixed explorer buckets (e.g. "Food & Dining") also match raw stored
            // categories mapped into the bucket; keep this CASE in sync with
            // AnalyticsRepository.BUCKET_CASE / WheelAnalytics.bucketOf.
            where.append(" AND (lower(coalesce(category, 'Uncategorized')) = lower(:category) OR (")
                    .append(BUCKET_CASE).append(") = :category)");
            params.addValue("category", filters.category());
        }
        if (filters.direction() != null) {
            where.append(" AND direction = :direction");
            params.addValue("direction", filters.direction().name());
        }
        if (filters.from() != null) {
            where.append(" AND transaction_date >= :fromDate");
            params.addValue("fromDate", filters.from());
        }
        if (filters.to() != null) {
            where.append(" AND transaction_date <= :toDate");
            params.addValue("toDate", filters.to());
        }
        long total = namedJdbc.queryForObject("SELECT count(*)" + where, params, Long.class);
        params.addValue("limit", filters.size()).addValue("offset", (long) filters.page() * filters.size());
        List<Entry> entries = namedJdbc.query("SELECT " + COLUMNS + where
                + " ORDER BY transaction_date DESC, id DESC LIMIT :limit OFFSET :offset", params, ENTRY_MAPPER);
        return new Page(entries, total);
    }

    @Transactional
    Optional<Entry> update(UUID userId, UUID id, TransactionInput input, String prediction) {
        var updated = jdbc.query("""
                UPDATE transactions SET transaction_date = ?, amount = ?, merchant = ?, normalized_merchant = ?,
                    direction = ?, dedup_hash = ?, category = ?, note = ?, payment_mode = ?, tax = ?, predicted_category = ?
                WHERE user_id = ? AND id = ?
                RETURNING
                """ + COLUMNS, ENTRY_MAPPER, input.date(), input.amount(), input.merchant(),
                TransactionDeduplication.normalizeMerchant(input.merchant()), input.direction().name(),
                TransactionDeduplication.hash(userId, input.date(), input.amount(), input.merchant()),
                TransactionInput.optional(input.category()), TransactionInput.optional(input.note()),
                TransactionInput.optional(input.paymentMode()), input.tax(), prediction, userId, id)
                .stream().findFirst();
        if (updated.isPresent() && input.items() != null) {
            replaceItems(userId, id, input.items());
        }
        return updated;
    }

    Optional<Entry> updateCategory(UUID userId, UUID id, String category) {
        return jdbc.query("""
                UPDATE transactions SET category = ? WHERE user_id = ? AND id = ?
                RETURNING
                """ + COLUMNS, ENTRY_MAPPER, TransactionInput.optional(category), userId, id).stream().findFirst();
    }

    boolean delete(UUID userId, UUID id) {
        jdbc.update("UPDATE feedback_logs SET transaction_id = NULL WHERE user_id = ? AND transaction_id = ?", userId, id);
        return jdbc.update("DELETE FROM transactions WHERE user_id = ? AND id = ?", userId, id) == 1;
    }

    record Filters(String search, String category, Direction direction, LocalDate from, LocalDate to,
                   int page, int size) {}

    record Page(List<Entry> items, long total) {}

    record Entry(UUID id, LocalDate date, String merchant, BigDecimal amount, Direction direction,
                 String category, String note, String paymentMode, BigDecimal tax, String source, String predictedCategory) {}

    record Item(long id, UUID transactionId, String itemName, BigDecimal quantity, BigDecimal unitPrice,
                BigDecimal totalPrice, String category, BigDecimal ocrConfidence) {}

    enum Source { MANUAL, CSV, RECEIPT, PDF, UPI }

    public enum Direction { INCOME, EXPENSE }
}
