package com.spendpulse.category;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.spendpulse.capture.MlService;
import com.spendpulse.transaction.TransactionDeduplication;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class CategoryService {
    private final CategoryRepository repository;
    private final CategoryClient model;
    private final ApplicationEventPublisher events;
    private final boolean retrainingEnabled;

    CategoryService(CategoryRepository repository, CategoryClient model, ApplicationEventPublisher events, MlService ml) {
        this.repository = repository;
        this.model = model;
        this.events = events;
        this.retrainingEnabled = !ml.liteMode();
    }

    public Suggestion suggest(UUID owner, Signal signal) {
        return suggest(owner, List.of(signal)).getFirst();
    }

    public List<Suggestion> suggest(UUID owner, List<Signal> items) {
        if (items.isEmpty()) {
            return List.of();
        }
        var keys = items.stream().map(Signal::merchantKey).toList();
        var rules = repository.rules(owner, keys.stream().collect(Collectors.toSet()));
        var result = new ArrayList<>(Collections.nCopies(items.size(), Suggestion.UNAVAILABLE));
        var missing = new ArrayList<Integer>();
        var texts = new ArrayList<String>();
        for (int i = 0; i < items.size(); i++) {
            String rule = rules.get(keys.get(i));
            if (rule == null) {
                missing.add(i);
                texts.add(items.get(i).text());
            } else {
                result.set(i, new Suggestion(rule, 1, "MERCHANT_RULE"));
            }
        }
        if (!missing.isEmpty()) {
            try {
                UUID artifact = retrainingEnabled ? repository.activeArtifact(owner) : null;
                var guesses = model.predict(owner, artifact, texts);
                if (guesses.size() == missing.size()) {
                    for (int i = 0; i < missing.size(); i++) {
                        var guess = guesses.get(i);
                        result.set(missing.get(i), new Suggestion(guess.category(), guess.confidence(), "MODEL"));
                    }
                }
            } catch (RestClientException ignored) {
                // Manual entries and merchant overrides remain available while ML is offline.
            }
        }
        return result;
    }

    public void lockOwner(UUID owner) {
        repository.lockOwner(owner);
    }

    /** Resolves a detected store header through this user's confirmed aliases. */
    public java.util.Optional<String> canonicalStore(UUID owner, Iterable<String> candidates) {
        var keys = new java.util.LinkedHashSet<String>();
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                keys.add(TransactionDeduplication.normalizeMerchant(candidate));
            }
        }
        if (keys.isEmpty()) {
            return java.util.Optional.empty();
        }
        var aliases = repository.canonicalMerchants(owner, keys);
        return keys.stream().map(aliases::get).filter(java.util.Objects::nonNull).findFirst();
    }

    public void recordStoreAlias(UUID owner, String detectedMerchant, String correctedMerchant) {
        if (detectedMerchant == null || correctedMerchant == null) {
            return;
        }
        String alias = TransactionDeduplication.normalizeMerchant(detectedMerchant);
        String canonical = correctedMerchant.strip();
        if (!alias.isEmpty() && !canonical.isEmpty()
                && !alias.equals(TransactionDeduplication.normalizeMerchant(canonical))) {
            repository.saveStoreAlias(owner, alias, canonical);
        }
    }

    public void correct(UUID owner, UUID transactionId, Signal signal, String predicted, String before, String after) {
        if (after == null) {
            repository.removeMatchingRule(owner, signal.merchantKey(), before);
        } else if (!after.equalsIgnoreCase(before)) {
            repository.saveCorrection(owner, transactionId, signal.merchantKey(), signal.text(), predicted, after);
            if (retrainingEnabled) {
                events.publishEvent(new CorrectionSaved(owner));
            }
        }
    }

    @TransactionalEventListener
    void learnAfterCommit(CorrectionSaved event) {
        try {
            model.feedback(event.owner(), repository.feedback(event.owner()));
        } catch (RestClientException ignored) {
            // PostgreSQL retains the correction. The next correction or retrain replays the snapshot.
        }
    }

    @Transactional
    public RetrainResult retrain(UUID owner) {
        if (!retrainingEnabled) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Personal model training is disabled.");
        }
        repository.lockOwner(owner);
        var history = repository.versions(owner);
        var snapshot = repository.feedback(owner);
        if (snapshot.revision() == 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Correct a transaction category before retraining");
        }
        if (!history.isEmpty() && history.getLast().feedbackRevision() == snapshot.revision()) {
            var last = history.getLast();
            double previous = history.reversed().stream().filter(version -> version.promoted() && version.version() < last.version())
                    .findFirst().orElseThrow().macroF1();
            return new RetrainResult(last.version(), previous, last.macroF1(), last.correctionCount(), last.promoted());
        }
        try {
            var candidate = model.retrain(owner, repository.activeArtifact(owner), snapshot);
            if (history.isEmpty()) {
                repository.recordVersion(owner, 1, candidate.previousMacroF1(), 0, "baseline", true, 0);
            }
            int next = history.isEmpty() ? 2 : history.getLast().version() + 1;
            boolean promoted = candidate.promoted() && candidate.artifactKey() != null &&
                    candidate.macroF1() > candidate.previousMacroF1();
            repository.recordVersion(owner, next, candidate.macroF1(), candidate.trainedCount(),
                    promoted ? candidate.artifactKey().toString() : "rejected", promoted, snapshot.revision());
            return new RetrainResult(next, candidate.previousMacroF1(), candidate.macroF1(),
                    candidate.trainedCount(), promoted);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The category service is unavailable");
        }
    }

    public Health health(UUID owner) {
        var versions = new ArrayList<Version>();
        if (retrainingEnabled) {
            repository.versions(owner).forEach(version -> versions.add(
                    new Version(version.version(), version.macroF1(), version.correctionCount(), version.promoted())));
        }
        int activeVersion = versions.stream().filter(Version::promoted).mapToInt(Version::version).max().orElse(1);
        long corrections = repository.correctionCount(owner);
        DetectorMetrics detector = retrainingEnabled ? detectorMetrics() : null;
        try {
            var baseline = model.baseline();
            if (versions.isEmpty()) {
                versions.add(new Version(1, baseline.macroF1(), 0, true));
            }
            return new Health(activeVersion, corrections, baseline.holdoutRows(), baseline.categories(), versions,
                    true, detector, retrainingEnabled);
        } catch (RestClientException exception) {
            return new Health(activeVersion, corrections, null, List.of(), versions, false, detector, retrainingEnabled);
        }
    }

    private DetectorMetrics detectorMetrics() {
        try {
            return model.detectorMetrics();
        } catch (RestClientException exception) {
            return null;
        }
    }

    public record Signal(String merchant, String note, String paymentMode, String direction) {
        String merchantKey() {
            return TransactionDeduplication.normalizeMerchant(merchant);
        }

        String text() {
            String mode = paymentMode == null ? "" : TransactionDeduplication.normalizeMerchant(paymentMode)
                    .replaceAll("[^\\p{L}\\p{N}_]+", "_").replaceAll("^_+|_+$", "");
            return merchantKey() + (note == null ? "" : " " + note.strip())
                    + (mode.isEmpty() ? "" : " mode_" + mode)
                    + " direction_" + direction.toLowerCase(Locale.ROOT);
        }
    }

    public record Suggestion(String category, double confidence, String source) {
        public static final Suggestion UNAVAILABLE = new Suggestion(null, 0, "UNAVAILABLE");

        public String automaticCategory() {
            return confidence >= 0.65 ? category : null;
        }

        public String modelCategory() {
            return "MODEL".equals(source) ? category : null;
        }
    }

    private record CorrectionSaved(UUID owner) {}
    public record Version(int version, double macroF1, int correctionCount, boolean promoted) {}
    public record Health(int activeVersion, long correctionCount, Integer holdoutRows, List<String> categories,
                          List<Version> versions, boolean available, DetectorMetrics detector, boolean retrainingEnabled) {}
    public record DetectorMetrics(String dataset, String base, String split, Integer images,
                                  double map50, @JsonProperty("map50_95") double map50To95, double precision, double recall) {}
    public record RetrainResult(int candidateVersion, double previousMacroF1, double macroF1, int trainedCount,
                                boolean promoted) {}
}
