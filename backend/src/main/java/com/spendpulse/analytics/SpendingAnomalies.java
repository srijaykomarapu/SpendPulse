package com.spendpulse.analytics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Repository
class SpendingAnomalies {
    private final JdbcTemplate jdbc;

    SpendingAnomalies(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Result find(UUID userId, LocalDate from, LocalDate through) {
        List<Alert> alerts = jdbc.query("""
                WITH observations AS (
                    SELECT t.id, t.transaction_date, t.merchant, t.amount, bucket.dimension, bucket.label, bucket.key
                    FROM transactions t
                    CROSS JOIN LATERAL (VALUES
                        ('Merchant', t.merchant, t.normalized_merchant),
                        ('Category', nullif(btrim(t.category), ''), lower(nullif(btrim(t.category), '')))
                    ) AS bucket(dimension, label, key)
                    WHERE t.user_id = ? AND t.direction = 'EXPENSE'
                        AND t.transaction_date BETWEEN ? AND ? AND bucket.key IS NOT NULL
                ), history AS (
                    SELECT *, count(*) OVER recent AS n30, avg(amount) OVER recent AS avg30,
                        stddev_samp(amount) OVER recent AS sd30, count(*) OVER longer AS n90,
                        avg(amount) OVER longer AS avg90, stddev_samp(amount) OVER longer AS sd90
                    FROM observations
                    WINDOW recent AS (PARTITION BY dimension, key ORDER BY transaction_date
                        RANGE BETWEEN INTERVAL '30 days' PRECEDING AND INTERVAL '1 day' PRECEDING),
                    longer AS (PARTITION BY dimension, key ORDER BY transaction_date
                        RANGE BETWEEN INTERVAL '90 days' PRECEDING AND INTERVAL '1 day' PRECEDING)
                ), matches AS (
                    SELECT DISTINCT ON (id) id, transaction_date, merchant, amount, dimension, label,
                        reason.days, reason.observations, reason.average, reason.z_score
                    FROM history
                    CROSS JOIN LATERAL (VALUES
                        (30, n30, avg30, (amount - avg30) / nullif(sd30, 0)),
                        (90, n90, avg90, (amount - avg90) / nullif(sd90, 0))
                    ) AS reason(days, observations, average, z_score)
                    WHERE transaction_date >= ? AND reason.observations >= 5 AND reason.z_score >= 3
                    ORDER BY id, reason.z_score DESC, reason.days, dimension
                )
                SELECT *, count(*) OVER () AS total
                FROM matches ORDER BY z_score DESC, transaction_date DESC, id LIMIT 25
                """, (rs, row) -> new Alert(rs.getObject("id", UUID.class),
                rs.getObject("transaction_date", LocalDate.class), rs.getString("merchant"), rs.getBigDecimal("amount"),
                rs.getString("dimension"), rs.getString("label"), rs.getInt("days"), rs.getLong("observations"),
                rs.getBigDecimal("average"), rs.getBigDecimal("z_score"), rs.getLong("total")),
                userId, from.minusDays(90), through, from);
        return new Result(alerts.isEmpty() ? 0 : alerts.getFirst().total(), alerts);
    }

    record Result(long total, List<Alert> alerts) {}

    record Alert(UUID id, LocalDate date, String merchant, BigDecimal amount, String dimension, String label,
                 int days, long observations, BigDecimal average, BigDecimal zScore, long total) {}
}
