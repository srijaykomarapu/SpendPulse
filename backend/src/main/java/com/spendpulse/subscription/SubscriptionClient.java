package com.spendpulse.subscription;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

@Component
class SubscriptionClient {
    private final RestClient client;

    SubscriptionClient(RestClient.Builder builder, @Value("${spendpulse.capture.service-url}") String serviceUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(30));
        client = builder.baseUrl(serviceUrl).requestFactory(factory).build();
    }

    List<Detected> detect(LocalDate today, List<Payment> payments) {
        var result = client.post().uri("/detect-subscriptions").body(new Request(today, payments)).retrieve()
                .body(new ParameterizedTypeReference<List<Detected>>() {});
        if (result == null) {
            throw new RestClientException("Missing subscription detection response");
        }
        return result;
    }

    record Request(@JsonProperty("as_of") LocalDate asOf, List<Payment> payments) {}

    record Payment(String merchant, LocalDate date, BigDecimal amount) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Detected(String merchant, String normalizedMerchant, String kind, String cadence,
                    int intervalDays, LocalDate lastPaymentDate, BigDecimal lastPaymentAmount,
                    BigDecimal projectedAmount, LocalDate nextRenewalDate, LocalDate activeThrough,
                    BigDecimal annualizedCost, int observedPayments, BigDecimal previousPrice,
                    LocalDate priceHikeDate) {}
}
