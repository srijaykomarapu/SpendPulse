package com.spendpulse.analytics;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

@RestController
@RequestMapping("/api/analytics")
class AnalyticsController {
    private final MonthlyAnalytics analytics;
    private final WheelAnalytics wheel;

    AnalyticsController(MonthlyAnalytics analytics, WheelAnalytics wheel) {
        this.analytics = analytics;
        this.wheel = wheel;
    }

    @GetMapping("/monthly")
    MonthlyAnalytics.Report monthly(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM") YearMonth month) {
        return analytics.report(UUID.fromString(jwt.getSubject()), month);
    }

    @GetMapping("/anomalies")
    SpendingAnomalies.Result anomalies(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM") YearMonth month) {
        return analytics.anomalies(UUID.fromString(jwt.getSubject()), month);
    }

    @GetMapping("/wheel")
    WheelAnalytics.Wheel wheel(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM") YearMonth month,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return wheel.wheel(UUID.fromString(jwt.getSubject()), month, from, to);
    }

    @GetMapping("/categories")
    java.util.List<WheelAnalytics.CategorySummary> categories(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM") YearMonth month,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return wheel.categories(UUID.fromString(jwt.getSubject()), month, from, to);
    }

    @GetMapping("/categories/{category}")
    WheelAnalytics.CategoryDetail categoryDetail(@AuthenticationPrincipal Jwt jwt,
            @org.springframework.web.bind.annotation.PathVariable String category,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM") YearMonth month,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return wheel.categoryDetail(UUID.fromString(jwt.getSubject()), category, month, from, to);
    }

    @GetMapping("/wheel/detail")
    WheelAnalytics.WheelDetail wheelDetail(@AuthenticationPrincipal Jwt jwt,
            @RequestParam @NotBlank @Size(max = 100) String category,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM") YearMonth month,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return wheel.wheelDetail(UUID.fromString(jwt.getSubject()), category, month, from, to);
    }

    @GetMapping("/drilldown")
    WheelAnalytics.Drilldown drilldown(@AuthenticationPrincipal Jwt jwt,
            @RequestParam @NotBlank @Size(max = 100) String category,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM") YearMonth month,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return wheel.drilldown(UUID.fromString(jwt.getSubject()), category, month, from, to);
    }
}
