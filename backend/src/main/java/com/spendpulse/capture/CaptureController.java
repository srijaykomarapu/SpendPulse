package com.spendpulse.capture;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.spendpulse.category.CategoryService;
import com.spendpulse.transaction.TransactionDeduplication;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/capture")
class CaptureController {
    private final CaptureClient capture;
    private final CategoryService categories;
    private final MlService ml;

    CaptureController(CaptureClient capture, CategoryService categories, MlService ml) {
        this.capture = capture;
        this.categories = categories;
        this.ml = ml;
    }

    @GetMapping("/capabilities")
    Map<String, Boolean> capabilities() {
        return Map.of("liveDetection", !ml.liteMode());
    }

    @PostMapping(value = "/detect-bill", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    JsonNode detect(@RequestPart MultipartFile file, @RequestParam(defaultValue = "true") boolean preview) {
        if (ml.liteMode()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Live receipt detection is disabled.");
        }
        return capture.detect(file, preview);
    }

    @PostMapping(value = "/scan-bill", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    JsonNode scan(@AuthenticationPrincipal Jwt jwt, @RequestPart MultipartFile file) {
        JsonNode result = capture.scan(file);
        if (result instanceof ObjectNode object) {
            UUID owner = UUID.fromString(jwt.getSubject());
            JsonNode draftMerchant = result.path("draft").path("merchant").path("value");
            var canonical = categories.canonicalStore(owner, List.of(
                    text(result.path("normalized_merchant")), text(result.path("merchant")),
                    text(draftMerchant)));
            canonical.ifPresent(name -> {
                object.put("merchant", name);
                object.put("normalized_merchant", TransactionDeduplication.normalizeMerchant(name));
                JsonNode merchantField = result.path("draft").path("merchant");
                if (merchantField.isObject()) {
                    ((ObjectNode) merchantField).put("value", name);
                }
            });
        }
        return result;
    }

    private static String text(JsonNode node) {
        return node != null && node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
    }

    @PostMapping(value = "/parse-statement", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    JsonNode statement(@RequestPart MultipartFile file) {
        return capture.statement(file);
    }

    @PostMapping(value = "/parse-upi", consumes = MediaType.APPLICATION_JSON_VALUE)
    JsonNode upi(@RequestBody @Valid UpiRequest request) {
        return capture.upi(request.text());
    }

    record UpiRequest(@NotBlank @Size(max = 2048) String text) {}
}
