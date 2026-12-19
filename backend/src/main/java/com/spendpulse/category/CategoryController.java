package com.spendpulse.category;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/model")
class CategoryController {
    private final CategoryService category;

    CategoryController(CategoryService category) {
        this.category = category;
    }

    @PostMapping("/predict-category")
    CategoryService.Suggestion predict(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PredictionRequest input) {
        return category.suggest(owner(jwt), new CategoryService.Signal(input.merchant(), input.note(),
                input.paymentMode(), input.direction().name()));
    }

    @GetMapping
    CategoryService.Health health(@AuthenticationPrincipal Jwt jwt) {
        return category.health(owner(jwt));
    }

    @PostMapping("/retrain")
    CategoryService.RetrainResult retrain(@AuthenticationPrincipal Jwt jwt) {
        return category.retrain(owner(jwt));
    }

    private static UUID owner(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    record PredictionRequest(@NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String merchant,
                             @Size(max = 1000) String note, @Size(max = 50) String paymentMode, @NotNull Direction direction) {}
    enum Direction { EXPENSE, INCOME }
}
