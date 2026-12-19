package com.spendpulse.subscription;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/subscriptions")
class SubscriptionController {
    private final SubscriptionService subscriptions;

    SubscriptionController(SubscriptionService subscriptions) {
        this.subscriptions = subscriptions;
    }

    @GetMapping
    SubscriptionService.Report subscriptions(@AuthenticationPrincipal Jwt jwt) {
        return subscriptions.get(UUID.fromString(jwt.getSubject()));
    }

    @PostMapping("/refresh")
    SubscriptionService.Report refresh(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam(defaultValue = "false") boolean force) {
        return subscriptions.refresh(UUID.fromString(jwt.getSubject()), force);
    }
}
