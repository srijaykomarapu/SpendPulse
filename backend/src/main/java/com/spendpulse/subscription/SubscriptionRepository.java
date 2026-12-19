package com.spendpulse.subscription;

import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class SubscriptionRepository {
    private final JdbcTemplate jdbc;

    SubscriptionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void lockOwner(UUID userId) {
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", UUID.class, userId);
    }

    List<SubscriptionClient.Payment> payments(UUID userId, LocalDate from, LocalDate through, int limit) {
        return jdbc.query("""
                SELECT min(merchant) AS merchant, transaction_date AS date, sum(amount) AS amount
                FROM transactions WHERE user_id = ? AND direction = 'EXPENSE' AND transaction_date BETWEEN ? AND ?
                GROUP BY normalized_merchant, transaction_date
                ORDER BY transaction_date, normalized_merchant LIMIT ?
                """, new DataClassRowMapper<>(SubscriptionClient.Payment.class), userId, from, through, limit);
    }

    Optional<Scan> previousScan(UUID userId) {
        return jdbc.query("""
                SELECT data_through, source_digest, analyzed_at FROM subscription_scans WHERE user_id = ?
                """, new DataClassRowMapper<>(Scan.class), userId).stream().findFirst();
    }

    void replace(UUID userId, LocalDate through, String digest, List<SubscriptionClient.Detected> detected) {
        jdbc.update("UPDATE subscriptions SET active = false WHERE user_id = ? AND active", userId);
        jdbc.batchUpdate("""
                INSERT INTO subscriptions
                    (user_id, merchant, normalized_merchant, kind, interval_days, last_payment_amount,
                     next_renewal_date, annualized_cost, price_hike, active, cadence, last_payment_date,
                     projected_amount, active_through, observed_payments, previous_price, price_hike_date)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, true, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, normalized_merchant, kind) DO UPDATE SET
                    merchant = EXCLUDED.merchant, interval_days = EXCLUDED.interval_days,
                    last_payment_amount = EXCLUDED.last_payment_amount, next_renewal_date = EXCLUDED.next_renewal_date,
                    annualized_cost = EXCLUDED.annualized_cost, price_hike = EXCLUDED.price_hike, active = true,
                    cadence = EXCLUDED.cadence, last_payment_date = EXCLUDED.last_payment_date,
                    projected_amount = EXCLUDED.projected_amount, active_through = EXCLUDED.active_through,
                    observed_payments = EXCLUDED.observed_payments, previous_price = EXCLUDED.previous_price,
                    price_hike_date = EXCLUDED.price_hike_date
                """, detected.stream().map(item -> new Object[] {
                userId, item.merchant(), item.normalizedMerchant(), item.kind(), item.intervalDays(),
                item.lastPaymentAmount(), item.nextRenewalDate(), item.annualizedCost(), item.priceHikeDate() != null,
                item.cadence(), item.lastPaymentDate(), item.projectedAmount(), item.activeThrough(),
                item.observedPayments(), item.previousPrice(), item.priceHikeDate()
        }).toList());
        jdbc.update("""
                INSERT INTO subscription_scans (user_id, data_through, source_digest) VALUES (?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET data_through = EXCLUDED.data_through,
                    source_digest = EXCLUDED.source_digest, analyzed_at = clock_timestamp()
                """, userId, through, digest);
    }

    List<SubscriptionService.Plan> active(UUID userId, LocalDate today) {
        return jdbc.query("""
                SELECT id, merchant, kind, cadence, interval_days, last_payment_date, last_payment_amount,
                    coalesce(projected_amount, last_payment_amount) AS projected_amount, next_renewal_date,
                    annualized_cost, observed_payments, previous_price, price_hike_date
                FROM subscriptions
                WHERE user_id = ? AND active AND coalesce(active_through, next_renewal_date) >= ?
                ORDER BY next_renewal_date, merchant, id
                """, new DataClassRowMapper<>(SubscriptionService.Plan.class), userId, today);
    }

    BigDecimal monthlyCost(UUID userId, LocalDate today) {
        return jdbc.query("""
                SELECT coalesce(round(sum(s.annualized_cost) / 12, 2), 0) AS monthly_cost
                FROM subscription_scans scan
                LEFT JOIN subscriptions s ON s.user_id = scan.user_id AND s.active AND s.kind = 'FIXED'
                    AND coalesce(s.active_through, s.next_renewal_date) >= ?
                WHERE scan.user_id = ? GROUP BY scan.user_id
                """, (rs, row) -> rs.getBigDecimal("monthly_cost"), today, userId).stream().findFirst().orElse(null);
    }

    record Scan(LocalDate dataThrough, String sourceDigest, OffsetDateTime analyzedAt) {}
}
