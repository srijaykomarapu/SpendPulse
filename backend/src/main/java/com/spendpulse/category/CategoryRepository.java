package com.spendpulse.category;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
class CategoryRepository {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    CategoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        named = new NamedParameterJdbcTemplate(jdbc);
    }

    void lockOwner(UUID userId) {
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", UUID.class, userId);
    }

    Map<String, String> rules(UUID userId, Set<String> merchants) {
        return named.query("""
                SELECT normalized_merchant, category FROM merchant_rules
                WHERE user_id = :user AND normalized_merchant IN (:merchants)
                  AND btrim(category) <> ''
                """, Map.of("user", userId, "merchants", merchants), rs -> {
            Map<String, String> rules = new LinkedHashMap<>();
            while (rs.next()) {
                rules.put(rs.getString("normalized_merchant"), rs.getString("category"));
            }
            return rules;
        });
    }

    void saveCorrection(UUID userId, UUID transactionId, String merchant, String text, String previousPrediction, String category) {
        jdbc.update("""
                INSERT INTO merchant_rules (user_id, normalized_merchant, category, updated_at)
                VALUES (?, ?, ?, clock_timestamp())
                ON CONFLICT (user_id, normalized_merchant) DO UPDATE SET
                    category = EXCLUDED.category, canonical_merchant = NULL, updated_at = EXCLUDED.updated_at
                """, userId, merchant, category);
        jdbc.update("""
                INSERT INTO feedback_logs
                    (user_id, transaction_id, raw_text, predicted_category, final_category, created_at)
                VALUES (?, ?, ?, ?, ?, clock_timestamp())
                """, userId, transactionId, text, previousPrediction, category);
    }

    Map<String, String> canonicalMerchants(UUID userId, Set<String> merchants) {
        return named.query("""
                SELECT normalized_merchant, canonical_merchant FROM merchant_rules
                WHERE user_id = :user AND normalized_merchant IN (:merchants)
                  AND canonical_merchant IS NOT NULL AND btrim(canonical_merchant) <> ''
                """, Map.of("user", userId, "merchants", merchants), rs -> {
            Map<String, String> aliases = new LinkedHashMap<>();
            while (rs.next()) {
                aliases.put(rs.getString("normalized_merchant"), rs.getString("canonical_merchant"));
            }
            return aliases;
        });
    }

    void saveStoreAlias(UUID userId, String aliasMerchant, String canonicalMerchant) {
        jdbc.update("""
                INSERT INTO merchant_rules (user_id, normalized_merchant, category, canonical_merchant, updated_at)
                VALUES (?, ?, '', ?, clock_timestamp())
                ON CONFLICT (user_id, normalized_merchant) DO UPDATE SET
                    canonical_merchant = EXCLUDED.canonical_merchant, updated_at = EXCLUDED.updated_at
                """, userId, aliasMerchant, canonicalMerchant);
    }

    void removeMatchingRule(UUID userId, String merchant, String category) {
        jdbc.update("""
                DELETE FROM merchant_rules WHERE user_id = ? AND normalized_merchant = ? AND lower(category) = lower(?)
                """, userId, merchant, category);
    }

    Snapshot feedback(UUID userId) {
        var recent = jdbc.query("""
                SELECT id, raw_text, final_category, count(*) OVER () AS total
                FROM feedback_logs WHERE user_id = ?
                ORDER BY created_at DESC, id DESC LIMIT 2000
                """, (rs, index) -> new Correction(rs.getObject("id", UUID.class), rs.getString("raw_text"),
                rs.getString("final_category"), rs.getLong("total")), userId);
        return new Snapshot(recent.isEmpty() ? 0 : recent.getFirst().total(), recent.reversed());
    }

    long correctionCount(UUID userId) {
        return jdbc.queryForObject("SELECT count(*) FROM feedback_logs WHERE user_id = ?", Long.class, userId);
    }

    List<Version> versions(UUID userId) {
        return jdbc.query("""
                SELECT version, macro_f1, correction_count, promoted, feedback_revision
                FROM model_versions WHERE user_id = ? ORDER BY version
                """, (rs, row) -> new Version(rs.getInt("version"), rs.getDouble("macro_f1"),
                rs.getInt("correction_count"), rs.getBoolean("promoted"), rs.getLong("feedback_revision")), userId);
    }

    UUID activeArtifact(UUID userId) {
        return jdbc.query("""
                SELECT artifact_key FROM model_versions
                WHERE user_id = ? AND promoted AND version > 1 ORDER BY version DESC LIMIT 1
                """, (rs, row) -> UUID.fromString(rs.getString(1)), userId).stream().findFirst().orElse(null);
    }

    void recordVersion(UUID userId, int version, double score, int count, String key, boolean promoted, long revision) {
        jdbc.update("""
                INSERT INTO model_versions (user_id, version, macro_f1, correction_count, artifact_key, promoted, feedback_revision)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, userId, version, score, count, key, promoted, revision);
    }

    record Correction(UUID id, String text, String category, long total) {}

    record Snapshot(long revision, List<Correction> corrections) {}

    record Version(int version, double macroF1, int correctionCount, boolean promoted, long feedbackRevision) {}
}
