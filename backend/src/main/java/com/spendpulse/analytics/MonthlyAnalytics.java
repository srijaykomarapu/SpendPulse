package com.spendpulse.analytics;

import com.spendpulse.subscription.SubscriptionService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static java.math.BigDecimal.ZERO;

@Service
class MonthlyAnalytics {
    static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Kolkata");

    private final AnalyticsRepository repository;
    private final SpendingAnomalies anomalies;
    private final SubscriptionService subscriptions;

    MonthlyAnalytics(AnalyticsRepository repository, SpendingAnomalies anomalies, SubscriptionService subscriptions) {
        this.repository = repository;
        this.anomalies = anomalies;
        this.subscriptions = subscriptions;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Report report(UUID userId, YearMonth requestedMonth) {
        Period period = period(requestedMonth);
        YearMonth month = period.month();
        boolean inProgress = period.inProgress();
        LocalDate first = month.atDay(1);
        LocalDate through = period.through();
        var daily = repository.daily(userId, first, through);
        BigDecimal spend = daily.stream().map(AnalyticsRepository.DailyTotal::spend).reduce(ZERO, BigDecimal::add);
        BigDecimal income = daily.stream().map(AnalyticsRepository.DailyTotal::income).reduce(ZERO, BigDecimal::add);
        int remainingDays = month.lengthOfMonth() - through.getDayOfMonth();
        BigDecimal safeToSpend = inProgress
                ? income.subtract(spend).max(ZERO).divide(BigDecimal.valueOf(remainingDays + 1), 2, RoundingMode.DOWN)
                : null;
        BigDecimal ratio = spend.signum() == 0 ? null : income.divide(spend, 4, RoundingMode.HALF_UP);
        BigDecimal projected = extrapolate(spend, month.lengthOfMonth(), through.getDayOfMonth());
        var totals = repository.categoryTotals(userId, month.minusMonths(1).atDay(1), first, through);
        return new Report(month.toString(), through, inProgress, spend, income, ratio, safeToSpend, projected,
                repository.topMerchants(userId, first, through), pareto(totals, spend), drift(totals, spend),
                burnRate(month, through, daily, spend, inProgress), anomalies.find(userId, first, through),
                subscriptions.monthlyCost(userId));
    }

    SpendingAnomalies.Result anomalies(UUID userId, YearMonth requestedMonth) {
        Period period = period(requestedMonth);
        return anomalies.find(userId, period.month().atDay(1), period.through());
    }

    private Period period(YearMonth requestedMonth) {
        LocalDate today = LocalDate.now(REPORT_ZONE);
        YearMonth currentMonth = YearMonth.from(today);
        YearMonth month = requestedMonth == null ? currentMonth : requestedMonth;
        if (month.getYear() < 1 || month.isAfter(currentMonth)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select the current month or an earlier month");
        }
        boolean inProgress = currentMonth.equals(month);
        return new Period(month, inProgress ? today : month.atEndOfMonth(), inProgress);
    }

    private List<ParetoCategory> pareto(List<AnalyticsRepository.CategoryTotal> totals, BigDecimal spend) {
        var points = new ArrayList<ParetoCategory>();
        BigDecimal running = ZERO;
        for (var category : totals) {
            if (category.current().signum() > 0) {
                running = running.add(category.current());
                points.add(new ParetoCategory(category.category(), category.current(),
                        percent(category.current(), spend), percent(running, spend)));
            }
        }
        return points;
    }

    private List<CategoryDrift> drift(List<AnalyticsRepository.CategoryTotal> totals, BigDecimal spend) {
        BigDecimal previousSpend = totals.stream().map(AnalyticsRepository.CategoryTotal::previous)
                .reduce(ZERO, BigDecimal::add);
        return totals.stream().map(category -> new CategoryDrift(category.category(), category.current(),
                category.previous(), category.current().subtract(category.previous()),
                percent(category.current(), spend).subtract(percent(category.previous(), previousSpend)))).toList();
    }

    private List<BurnDay> burnRate(YearMonth month, LocalDate through, List<AnalyticsRepository.DailyTotal> totals,
                                  BigDecimal spend, boolean inProgress) {
        var byDate = totals.stream().collect(Collectors.toMap(AnalyticsRepository.DailyTotal::date, Function.identity()));
        var days = new ArrayList<BurnDay>();
        BigDecimal cumulative = ZERO;
        for (int day = 1; day <= month.lengthOfMonth(); day++) {
            LocalDate date = month.atDay(day);
            var total = byDate.get(date);
            if (total != null) {
                cumulative = cumulative.add(total.spend());
            }
            BigDecimal actual = date.isAfter(through) ? null : cumulative;
            BigDecimal projected = inProgress && !date.isBefore(through)
                    ? extrapolate(spend, day, through.getDayOfMonth()) : null;
            days.add(new BurnDay(day, actual, projected));
        }
        return days;
    }

    private static BigDecimal percent(BigDecimal amount, BigDecimal total) {
        return total.signum() == 0 ? ZERO
                : amount.movePointRight(2).divide(total, 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal extrapolate(BigDecimal spend, int day, int elapsedDays) {
        return spend.multiply(BigDecimal.valueOf(day)).divide(BigDecimal.valueOf(elapsedDays), 2, RoundingMode.HALF_UP);
    }

    record Report(String month, LocalDate dataThrough, boolean inProgress, BigDecimal monthlySpend,
                  BigDecimal monthlyIncome, BigDecimal incomeToExpenseRatio, BigDecimal safeToSpend,
                  BigDecimal projectedSpend, List<AnalyticsRepository.MerchantTotal> topMerchants,
                  List<ParetoCategory> pareto, List<CategoryDrift> categoryDrift, List<BurnDay> burnRate,
                  SpendingAnomalies.Result anomalies, BigDecimal monthlySubscriptionCost) {}

    private record Period(YearMonth month, LocalDate through, boolean inProgress) {}

    record ParetoCategory(String category, BigDecimal amount, BigDecimal sharePercent, BigDecimal cumulativePercent) {}

    record CategoryDrift(String category, BigDecimal current, BigDecimal previous, BigDecimal amountChange,
                         BigDecimal sharePointChange) {}

    record BurnDay(int day, BigDecimal actual, BigDecimal projected) {}
}
