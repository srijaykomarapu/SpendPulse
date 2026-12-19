package com.spendpulse.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_sessions")
class RefreshSession {
    @Embeddable
    record Key(@Column(name = "user_id") UUID userId, UUID id) {}

    @EmbeddedId
    private Key key;

    @Column(name = "token_id", nullable = false)
    private UUID tokenId;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected RefreshSession() {}

    RefreshSession(Key key, UUID tokenId, Instant expiresAt) {
        this.key = key;
        rotate(tokenId, expiresAt);
    }

    boolean accepts(UUID presentedToken, Instant now) {
        return tokenId.equals(presentedToken) && expiresAt.isAfter(now);
    }

    void rotate(UUID nextToken, Instant expiration) {
        tokenId = nextToken;
        expiresAt = expiration;
    }
}
