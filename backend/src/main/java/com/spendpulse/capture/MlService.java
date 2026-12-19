package com.spendpulse.capture;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class MlService {
    private final String url;
    private final String token;
    private final boolean liteMode;

    MlService(@Value("${spendpulse.capture.service-url}") String url,
              @Value("${spendpulse.capture.service-token}") String token,
              @Value("${spendpulse.capture.lite-mode}") boolean liteMode) {
        this.url = url;
        this.token = token.strip();
        this.liteMode = liteMode;
    }

    public boolean liteMode() {
        return liteMode;
    }

    public RestClient client(RestClient.Builder builder, Duration connectTimeout, Duration readTimeout) {
        var factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                if (!token.isEmpty()) {
                    // Never forward the service credential to a redirect destination.
                    connection.setInstanceFollowRedirects(false);
                }
            }
        };
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        builder.baseUrl(url).requestFactory(factory);
        if (!token.isEmpty()) {
            builder.defaultHeader("X-SpendPulse-ML-Token", token);
        }
        return builder.build();
    }
}
