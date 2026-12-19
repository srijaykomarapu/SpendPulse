package com.spendpulse.analytics;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.spendpulse.transaction.TransactionDeduplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static java.math.BigDecimal.ZERO;

@Service
class WheelAnalytics {
    static final List<String> FIXED_CATEGORIES = List.of(
            "Groceries", "Food & Dining", "Subscriptions", "Medicine & Health", "Transport",
            "Utilities", "Shopping", "Entertainment", "Other");

    private final AnalyticsRepository repository;
    private final SpendingAnomalies anomalies;

    WheelAnalytics(AnalyticsRepository repository, SpendingAnomalies anomalies) {
        this.repository = repository;
        this.anomalies = anomalies;
    }

    private static final List<String> PALETTE = List.of(
            "#6d5df0", "#f59e0b", "#10b981", "#ef4444", "#3b82f6", "#ec4899", "#14b8a6", "#f97316", "#8b5cf6");

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Wheel wheel(UUID userId, YearMonth month, LocalDate from, LocalDate to) {
        Period period = period(month, from, to);
        Map<String, BigDecimal> totals = new HashMap<>();
        Map<String, Long> counts = new HashMap<>();
        BigDecimal total = ZERO;
        for (var row : repository.categorySpend(userId, period.from(), period.through())) {
            String bucket = bucketOf(row.category());
            totals.merge(bucket, row.totalAmount(), BigDecimal::add);
            counts.merge(bucket, row.transactionCount(), Long::sum);
            total = total.add(row.totalAmount());
        }
        Map<String, BigDecimal> previous = new HashMap<>();
        BigDecimal previousTotal = ZERO;
        for (var row : repository.categorySpend(userId, period.previousFrom(), period.previousThrough())) {
            previous.merge(bucketOf(row.category()), row.totalAmount(), BigDecimal::add);
            previousTotal = previousTotal.add(row.totalAmount());
        }
        Map<String, Long> itemCounts = repository.merchantItemCounts(userId, period.from(), period.through()).stream()
                .collect(Collectors.toMap(row -> row.bucket() + "|" + row.normalizedMerchant(),
                        AnalyticsRepository.ItemCountRow::itemCount, Long::sum));
        // Merge raw-category merchant rows into fixed buckets, keeping the top 5 per bucket.
        Map<String, Map<String, Child>> mergedChildren = new HashMap<>();
        for (var child : repository.topMerchantsByCategory(userId, period.from(), period.through())) {
            String bucket = bucketOf(child.category());
            String key = TransactionDeduplication.normalizeMerchant(child.name());
            mergedChildren.computeIfAbsent(bucket, ignored -> new HashMap<>())
                    .merge(key, new Child(bucket + "/" + key, bucket, child.name(), child.totalAmount(),
                            child.totalAmount(), ZERO, ZERO, 0), (a, b) -> new Child(a.id(), bucket, a.name(),
                            a.amount().add(b.amount()), a.totalAmount().add(b.totalAmount()), ZERO, ZERO, 0));
        }
        final BigDecimal grandTotal = total;
        List<CategorySlice> slices = new ArrayList<>();
        for (String bucket : FIXED_CATEGORIES) {
            BigDecimal amount = totals.getOrDefault(bucket, ZERO);
            if (amount.signum() == 0) {
                continue;
            }
            var kids = mergedChildren.getOrDefault(bucket, Map.of()).values().stream()
                    .sorted((a, b) -> b.amount().compareTo(a.amount())).limit(5)
                    .map(child -> new Child(child.id(), bucket, child.name(), child.amount(), child.totalAmount(),
                            percent(child.totalAmount(), grandTotal), percent(child.totalAmount(), amount),
                            itemCounts.getOrDefault(bucket + "|"
                                    + TransactionDeduplication.normalizeMerchant(child.name()), 0L)))
                    .toList();
            slices.add(new CategorySlice(bucket, bucket, bucket, amount, amount, percent(amount, total),
                    percent(amount, total), PALETTE.get(FIXED_CATEGORIES.indexOf(bucket)),
                    counts.getOrDefault(bucket, 0L), mom(amount, previous.get(bucket)), kids));
        }
        slices.sort((a, b) -> b.amount().compareTo(a.amount()));
        return new Wheel(period.from(), period.through(), total, mom(total, previousTotal), "₹", slices);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    WheelDetail wheelDetail(UUID userId, String category, YearMonth month, LocalDate from, LocalDate to) {
        CategoryDetail detail = categoryDetail(userId, category, month, from, to);
        Period period = period(month, from, to);
        BigDecimal grandTotal = repository.categorySpend(userId, period.from(), period.through()).stream()
                .map(AnalyticsRepository.CategorySpend::totalAmount).reduce(ZERO, BigDecimal::add);
        var topMerchants = detail.topMerchants().stream()
                .map(row -> new TopMerchant(row.merchant(), row.merchant(), row.totalAmount(), row.totalAmount(),
                        row.percentOfCategory(), row.percentOfCategory())).toList();
        Map<String, LineItemAgg> items = new java.util.LinkedHashMap<>();
        for (var txn : detail.transactions()) {
            for (var item : txn.items()) {
                String key = item.itemName().toLowerCase(Locale.ROOT);
                BigDecimal qty = item.quantity() == null ? BigDecimal.ONE : item.quantity();
                items.merge(key, new LineItemAgg(item.itemName(), item.itemName(), qty, item.unitPrice(),
                        item.unitPrice(), item.totalPrice(), item.totalPrice(), txn.merchant(), 1),
                        (a, b) -> new LineItemAgg(a.name(), a.itemName(), a.quantity().add(b.quantity()),
                                a.unitPrice(), weightedUnitPrice(a, b), a.totalPrice().add(b.totalPrice()),
                                a.totalSpend().add(b.totalSpend()), a.merchant(), a.purchaseCount() + 1));
            }
        }
        var lineItems = items.values().stream()
                .sorted((a, b) -> b.totalSpend().compareTo(a.totalSpend())).limit(20).toList();
        return new WheelDetail(detail.category(), detail.category(), detail.totalAmount(),
                percent(detail.totalAmount(), grandTotal), detail.momDeltaPct(), detail.previousTotalAmount(),
                detail.transactionCount(), topMerchants, lineItems, detail.biggestBill(),
                detail.anomalies().isEmpty() ? "Normal" : "Alert", detail.anomalyCount(), detail.transactions());
    }

    private static BigDecimal weightedUnitPrice(LineItemAgg a, LineItemAgg b) {
        BigDecimal qty = a.quantity().add(b.quantity());
        if (qty.signum() == 0) {
            return a.unitPrice();
        }
        BigDecimal weighted = BigDecimal.ZERO;
        if (a.unitPrice() != null) weighted = weighted.add(a.unitPrice().multiply(a.quantity()));
        if (b.unitPrice() != null) weighted = weighted.add(b.unitPrice().multiply(b.quantity()));
        return weighted.divide(qty, 2, RoundingMode.HALF_UP);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Drilldown drilldown(UUID userId, String category, YearMonth month, LocalDate from, LocalDate to) {
        String clean = category.strip();
        Period period = period(month, from, to);
        var current = repository.categorySpend(userId, period.from(), period.through()).stream()
                .filter(row -> row.category().equalsIgnoreCase(clean)).findFirst().orElse(null);
        var previousRow = repository.categorySpend(userId, period.previousFrom(), period.previousThrough()).stream()
                .filter(row -> row.category().equalsIgnoreCase(clean)).findFirst().orElse(null);
        BigDecimal total = current == null ? ZERO : current.totalAmount();
        BigDecimal previousTotal = previousRow == null ? ZERO : previousRow.totalAmount();
        var merchants = repository.merchantsInCategory(userId, clean, period.from(), period.through()).stream()
                .map(row -> new MerchantSlice(row.merchant(), row.totalAmount(), row.transactionCount(),
                        percent(row.totalAmount(), total))).toList();
        var items = repository.itemsInCategory(userId, clean, period.from(), period.through());
        var dailyByDate = repository.dailyInCategory(userId, clean, period.from(), period.through()).stream()
                .collect(Collectors.toMap(AnalyticsRepository.DaySpend::date,
                        AnalyticsRepository.DaySpend::totalAmount));
        var trend = new ArrayList<DaySpend>();
        for (LocalDate day = period.from(); !day.isAfter(period.through()); day = day.plusDays(1)) {
            trend.add(new DaySpend(day, dailyByDate.getOrDefault(day, ZERO)));
        }
        Set<String> merchantKeys = merchants.stream()
                .map(row -> TransactionDeduplication.normalizeMerchant(row.merchant())).collect(Collectors.toSet());
        var flagged = anomalies.find(userId, period.from(), period.through()).alerts().stream()
                .filter(alert -> ("Category".equals(alert.dimension()) && alert.label() != null
                        && alert.label().equalsIgnoreCase(clean))
                        || merchantKeys.contains(TransactionDeduplication.normalizeMerchant(alert.merchant())))
                .toList();
        return new Drilldown(clean, period.from(), period.through(), total,
                current == null ? 0 : current.transactionCount(), mom(total, previousTotal), previousTotal,
                merchants, items, trend,
                repository.biggestBill(userId, clean, period.from(), period.through()).orElse(null),
                flagged, flagged.size());
    }

    /** Maps a free-form stored category onto a fixed explorer bucket. Keep in sync with AnalyticsRepository.BUCKET_CASE. */
    static String bucketOf(String rawCategory) {
        String value = rawCategory == null ? "" : rawCategory.toLowerCase(Locale.ROOT);
        if (value.contains("grocer")) return "Groceries";
        if (value.contains("medplus") || value.contains("pharmac") || value.contains("medicine")
                || value.contains("health") || value.contains("medical")) return "Medicine & Health";
        if (value.contains("subscription")) return "Subscriptions";
        if (value.contains("transport") || value.contains("travel") || value.contains("fuel")) return "Transport";
        if (value.contains("utilit") || value.contains("electric") || value.contains("household")
                || value.contains("rent") || value.contains("broadband") || value.contains("wifi")
                || value.contains("internet")) return "Utilities";
        if (value.contains("food") || value.contains("dining") || value.contains("restaurant")
                || value.contains("cafe")) return "Food & Dining";
        if (value.contains("entertainment") || value.contains("movie") || value.contains("gaming")
                || value.contains("culture")) return "Entertainment";
        if (value.contains("shopping") || value.contains("apparel") || value.contains("beauty")
                || value.contains("retail")) return "Shopping";
        return "Other";
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    List<CategorySummary> categories(UUID userId, YearMonth month, LocalDate from, LocalDate to) {
        Period period = period(month, from, to);
        Map<String, BigDecimal> currentTotals = new HashMap<>();
        Map<String, Long> currentCounts = new HashMap<>();
        BigDecimal total = ZERO;
        for (var row : repository.categorySpend(userId, period.from(), period.through())) {
            String bucket = bucketOf(row.category());
            currentTotals.merge(bucket, row.totalAmount(), BigDecimal::add);
            currentCounts.merge(bucket, row.transactionCount(), Long::sum);
            total = total.add(row.totalAmount());
        }
        Map<String, BigDecimal> previousTotals = new HashMap<>();
        for (var row : repository.categorySpend(userId, period.previousFrom(), period.previousThrough())) {
            previousTotals.merge(bucketOf(row.category()), row.totalAmount(), BigDecimal::add);
        }
        List<CategorySummary> result = new ArrayList<>();
        for (String bucket : FIXED_CATEGORIES) {
            BigDecimal amount = currentTotals.getOrDefault(bucket, ZERO);
            result.add(new CategorySummary(bucket, amount, currentCounts.getOrDefault(bucket, 0L),
                    percent(amount, total), mom(amount, previousTotals.get(bucket))));
        }
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    CategoryDetail categoryDetail(UUID userId, String requested, YearMonth month, LocalDate from, LocalDate to) {
        String canonical = FIXED_CATEGORIES.stream()
                .filter(name -> name.equalsIgnoreCase(requested.strip())).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown category"));
        Period period = period(month, from, to);
        var rows = repository.bucketTransactions(userId, canonical, period.from(), period.through());
        Map<UUID, TxnDetail> byId = new java.util.LinkedHashMap<>();
        for (var row : rows) {
            TxnDetail txn = byId.computeIfAbsent(row.id(), ignored -> new TxnDetail(row.id(), row.date(),
                    row.merchant(), row.amount(), row.category(), row.note(), row.paymentMode(), row.source(),
                    new ArrayList<>()));
            if (row.itemId() != null) {
                txn.items().add(new ItemDetail(row.itemId(), row.itemName(), row.quantity(), row.unitPrice(),
                        row.totalPrice(), row.itemCategory(), row.ocrConfidence()));
            }
        }
        var transactions = List.copyOf(byId.values());
        BigDecimal total = transactions.stream().map(TxnDetail::amount).reduce(ZERO, BigDecimal::add);
        BigDecimal previousTotal = repository.categorySpend(userId, period.previousFrom(), period.previousThrough())
                .stream().filter(row -> bucketOf(row.category()).equals(canonical))
                .map(AnalyticsRepository.CategorySpend::totalAmount).reduce(ZERO, BigDecimal::add);

        Map<String, List<TxnDetail>> byMerchant = transactions.stream()
                .collect(Collectors.groupingBy(txn -> TransactionDeduplication.normalizeMerchant(txn.merchant())));
        var topMerchants = byMerchant.values().stream().map(group -> {
            String merchant = group.stream().map(TxnDetail::merchant).min(String::compareTo).orElseThrow();
            BigDecimal amount = group.stream().map(TxnDetail::amount).reduce(ZERO, BigDecimal::add);
            return new MerchantSlice(merchant, amount, group.size(), percent(amount, total));
        }).sorted((a, b) -> b.totalAmount().compareTo(a.totalAmount())).limit(10).toList();

        var biggest = transactions.stream().max(java.util.Comparator.comparing(TxnDetail::amount)).orElse(null);
        Set<String> merchantKeys = byMerchant.keySet();
        var flagged = anomalies.find(userId, period.from(), period.through()).alerts().stream()
                .filter(alert -> ("Category".equals(alert.dimension()) && alert.label() != null
                        && bucketOf(alert.label()).equals(canonical))
                        || merchantKeys.contains(TransactionDeduplication.normalizeMerchant(alert.merchant())))
                .toList();
        return new CategoryDetail(canonical, period.from(), period.through(), total, transactions.size(),
                mom(total, previousTotal), previousTotal, transactions, topMerchants,
                biggest == null ? null : new BiggestBill(biggest.id(), biggest.date(), biggest.merchant(),
                        biggest.amount(), biggest.items().size()),
                flagged.size(), flagged);
    }

    private Period period(YearMonth month, LocalDate from, LocalDate to) {
        if (month != null && (from != null || to != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use either month or a from/to range, not both");
        }
        LocalDate today = LocalDate.now(MonthlyAnalytics.REPORT_ZONE);
        if (month != null) {
            YearMonth currentMonth = YearMonth.from(today);
            if (month.getYear() < 1 || month.isAfter(currentMonth)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select the current month or an earlier month");
            }
            LocalDate start = month.atDay(1);
            LocalDate through = currentMonth.equals(month) ? today : month.atEndOfMonth();
            YearMonth previousMonth = month.minusMonths(1);
            return new Period(start, through, previousMonth.atDay(1), previousMonth.atEndOfMonth());
        }
        if (from != null || to != null) {
            if (from == null || to == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide both from and to dates");
            }
            if (from.isAfter(to)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Start date must be on or before the end date");
            }
            long days = to.toEpochDay() - from.toEpochDay() + 1;
            if (days > 366) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a range of at most 366 days");
            }
            LocalDate previousThrough = from.minusDays(1);
            return new Period(from, to, previousThrough.minusDays(days - 1), previousThrough);
        }
        YearMonth currentMonth = YearMonth.from(today);
        return period(currentMonth, null, null);
    }

    private static BigDecimal percent(BigDecimal amount, BigDecimal base) {
        return base == null || base.signum() == 0 ? ZERO
                : amount.movePointRight(2).divide(base, 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal mom(BigDecimal current, BigDecimal previous) {
        if (current == null || previous == null || previous.signum() == 0) {
            return null;
        }
        return current.subtract(previous).movePointRight(2).divide(previous, 2, RoundingMode.HALF_UP);
    }

    private record Period(LocalDate from, LocalDate through, LocalDate previousFrom, LocalDate previousThrough) {}

    record Wheel(LocalDate from, LocalDate through, BigDecimal totalAmount, BigDecimal momDeltaPct,
                 String currency, List<CategorySlice> categories) {}

    record CategorySlice(String id, String name, String category, BigDecimal amount, BigDecimal totalAmount,
                         BigDecimal percentage, BigDecimal percentShare,
                         @JsonProperty("color_hex") String colorHex, long transactionCount,
                         BigDecimal momDeltaPct, List<Child> children) {}

    record Child(String id, String parentCategory, String name, BigDecimal amount, BigDecimal totalAmount,
                 @JsonProperty("percentage_of_total") BigDecimal percentageOfTotal, BigDecimal percentOfCategory,
                 @JsonProperty("line_item_count") long lineItemCount) {}

    record TopMerchant(String merchant, String name, BigDecimal amount, BigDecimal totalAmount,
                       BigDecimal percentage, BigDecimal percentOfCategory) {}

    record LineItemAgg(String name, String itemName, BigDecimal quantity, BigDecimal unitPrice,
                       BigDecimal avgUnitPrice, BigDecimal totalPrice, BigDecimal totalSpend, String merchant,
                       long purchaseCount) {}

    record WheelDetail(String id, String category, BigDecimal totalAmount, BigDecimal percentShare,
                       BigDecimal momDeltaPct, BigDecimal previousTotalAmount, long transactionCount,
                       List<TopMerchant> topMerchants, List<LineItemAgg> lineItems, BiggestBill largestBill,
                       String anomalyStatus, long anomalyCount, List<TxnDetail> transactions) {}

    record MerchantSlice(String merchant, BigDecimal totalAmount, long transactionCount, BigDecimal percentOfCategory) {}

    record DaySpend(LocalDate date, BigDecimal totalAmount) {}

    record Drilldown(String category, LocalDate from, LocalDate through, BigDecimal totalAmount, long transactionCount,
                     BigDecimal momDeltaPct, BigDecimal previousTotalAmount, List<MerchantSlice> topMerchants,
                     List<AnalyticsRepository.ItemSpend> topItems, List<DaySpend> dailyTrend,
                     AnalyticsRepository.BiggestBill biggestBill, List<SpendingAnomalies.Alert> anomalies,
                     long anomalyTotal) {}

    record CategorySummary(String category, BigDecimal totalAmount, long transactionCount, BigDecimal percentShare,
                           BigDecimal momDeltaPct) {}

    record ItemDetail(long id, String itemName, BigDecimal quantity, BigDecimal unitPrice, BigDecimal totalPrice,
                      String category, BigDecimal ocrConfidence) {}

    record TxnDetail(UUID id, LocalDate date, String merchant, BigDecimal amount, String category, String note,
                     String paymentMode, String source, List<ItemDetail> items) {}

    record BiggestBill(UUID id, LocalDate date, String merchant, BigDecimal amount, long itemCount) {}

    record CategoryDetail(String category, LocalDate from, LocalDate through, BigDecimal totalAmount,
                          long transactionCount, BigDecimal momDeltaPct, BigDecimal previousTotalAmount,
                          List<TxnDetail> transactions, List<MerchantSlice> topMerchants, BiggestBill biggestBill,
                          long anomalyCount, List<SpendingAnomalies.Alert> anomalies) {}
}
