package com.spendpulse.category;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Component
class CategoryClient {
    private final RestClient client;

    CategoryClient(RestClient.Builder builder, @Value("${spendpulse.capture.service-url}") String serviceUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(12));
        client = builder.baseUrl(serviceUrl).requestFactory(factory).build();
    }

    List<ModelPrediction> predict(UUID userId, UUID artifact, List<String> texts) {
        return client.post().uri("/predict-categories").body(new Batch(userId, artifact, texts))
                .retrieve().body(Predictions.class).items();
    }

    Baseline baseline() {
        return client.get().uri("/category-baseline").retrieve().body(Baseline.class);
    }

    CategoryService.DetectorMetrics detectorMetrics() {
        return client.get().uri("/detector-metrics").retrieve().body(CategoryService.DetectorMetrics.class);
    }

    void feedback(UUID userId, CategoryRepository.Snapshot snapshot) {
        client.post().uri("/feedback").body(request(userId, null, snapshot)).retrieve().toBodilessEntity();
    }

    Validation retrain(UUID userId, UUID artifact, CategoryRepository.Snapshot snapshot) {
        return client.post().uri("/retrain").body(request(userId, artifact, snapshot)).retrieve().body(Validation.class);
    }

    private Feedback request(UUID userId, UUID artifact, CategoryRepository.Snapshot snapshot) {
        var corrections = snapshot.corrections().stream()
                .map(item -> new TrainingExample(item.id(), item.text(), item.category())).toList();
        return new Feedback(userId, artifact, snapshot.revision(), corrections);
    }

    record ModelPrediction(String category, double confidence) {}
    record Predictions(List<ModelPrediction> items) {}
    record Baseline(@JsonProperty("macro_f1") double macroF1, @JsonProperty("holdout_rows") int holdoutRows,
                    List<String> categories) {}
    record Validation(@JsonProperty("previous_macro_f1") double previousMacroF1,
                      @JsonProperty("macro_f1") double macroF1, @JsonProperty("trained_count") int trainedCount,
                      boolean promoted, @JsonProperty("artifact_key") UUID artifactKey) {}
    record Batch(@JsonProperty("user_id") UUID userId, @JsonProperty("artifact_key") UUID artifactKey, List<String> texts) {}
    record TrainingExample(UUID id, String text, String category) {}
    record Feedback(@JsonProperty("user_id") UUID userId, @JsonProperty("artifact_key") UUID artifactKey,
                    long revision, List<TrainingExample> corrections) {}
}
