package com.spendpulse.subscription;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class SubscriptionService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final int MAX_PAYMENT_DAYS = 50_000;

    private final SubscriptionRepository repository;
    private final SubscriptionClient detector;

    SubscriptionService(SubscriptionRepository repository, SubscriptionClient detector) {
        this.repository = repository;
        this.detector = detector;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Report get(UUID userId) {
        return report(userId, LocalDate.now(ZONE));
    }

    @Transactional
    Report refresh(UUID userId, boolean force) {
        LocalDate today = LocalDate.now(ZONE);
        repository.lockOwner(userId);
        var payments = repository.payments(userId, today.minusYears(4), today, MAX_PAYMENT_DAYS + 1);
        if (payments.size() > MAX_PAYMENT_DAYS) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "The four-year scan exceeds 50,000 merchant payment days");
        }
        String fingerprint = fingerprint(payments);
        var previous = repository.previousScan(userId).orElse(null);
        if (!force && previous != null && previous.dataThrough().equals(today) && previous.sourceDigest().equals(fingerprint)) {
            return report(userId, today);
        }
        try {
            var detected = payments.size() < 2 ? List.<SubscriptionClient.Detected>of() : detector.detect(today, payments);
            repository.replace(userId, today, fingerprint, detected);
            return report(userId, today);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The subscription detector is unavailable");
        }
    }

    public BigDecimal monthlyCost(UUID userId) {
        return repository.monthlyCost(userId, LocalDate.now(ZONE));
    }

    private Report report(UUID userId, LocalDate today) {
        var scan = repository.previousScan(userId).orElse(null);
        var active = repository.active(userId, today);
        var fixed = active.stream().filter(row -> "FIXED".equals(row.kind())).toList();
        var habitual = active.stream().filter(row -> "HABITUAL".equals(row.kind())).toList();
        LocalDate through = today.plusDays(6);
        var upcoming = active.stream()
                .filter(row -> !row.nextRenewalDate().isBefore(today) && !row.nextRenewalDate().isAfter(through)).toList();
        var hikes = fixed.stream().filter(row -> row.priceHikeDate() != null && row.previousPrice() != null).toList();
        var annualFixed = fixed.stream().map(Plan::annualizedCost).reduce(BigDecimal.ZERO, BigDecimal::add);
        var upcomingTotal = upcoming.stream().map(Plan::projectedAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Report(today, through, scan == null ? null : scan.analyzedAt(),
                annualFixed.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP),
                upcomingTotal, fixed, habitual, upcoming, hikes);
    }

    private String fingerprint(List<SubscriptionClient.Payment> payments) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var payment : payments) {
                String entry = payment.date() + "\0" + payment.amount().toPlainString() + "\0" + payment.merchant() + "\0";
                digest.update(entry.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    record Report(LocalDate asOf, LocalDate upcomingThrough, OffsetDateTime analyzedAt, BigDecimal monthlyFixedCost,
                  BigDecimal upcomingTotal, List<Plan> fixed, List<Plan> habitual, List<Plan> upcoming, List<Plan> priceHikes) {}

    record Plan(UUID id, String merchant, String kind, String cadence, int intervalDays, LocalDate lastPaymentDate,
                BigDecimal lastPaymentAmount, BigDecimal projectedAmount, LocalDate nextRenewalDate, BigDecimal annualizedCost,
                Integer observedPayments, BigDecimal previousPrice, LocalDate priceHikeDate) {}
}
