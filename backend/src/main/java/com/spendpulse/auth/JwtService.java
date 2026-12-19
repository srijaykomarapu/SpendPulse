package com.spendpulse.auth;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

@Component
class JwtService {
    static final Duration ACCESS_TTL = Duration.ofMinutes(15);
    static final Duration REFRESH_TTL = Duration.ofDays(7);
    private static final String ISSUER = "spendpulse";

    private final NimbusJwtEncoder encoder;
    private final NimbusJwtDecoder decoder;

    JwtService(@Value("${spendpulse.auth.jwt-secret}") String encodedSecret) {
        byte[] secret = Base64.getDecoder().decode(encodedSecret);
        if (secret.length < 32) {
            throw new IllegalArgumentException("JWT_SECRET must contain at least 32 Base64-encoded random bytes");
        }
        SecretKey key = new SecretKeySpec(secret, "HmacSHA256");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(ISSUER)));
    }

    String accessToken(UUID userId, Instant now) {
        return encode(claims(userId, "access", now, now.plus(ACCESS_TTL)).id(UUID.randomUUID().toString()));
    }

    String refreshToken(RefreshSession.Key key, UUID tokenId, Instant now) {
        return encode(claims(key.userId(), "refresh", now, now.plus(REFRESH_TTL))
                .id(tokenId.toString()).claim("sid", key.id().toString()));
    }

    Jwt decodeAccess(String token) {
        Jwt jwt = decode(token, "access");
        uuid(jwt.getSubject());
        return jwt;
    }

    RefreshGrant decodeRefresh(String token) {
        Jwt jwt = decode(token, "refresh");
        return new RefreshGrant(new RefreshSession.Key(uuid(jwt.getSubject()), uuid(jwt.getClaimAsString("sid"))),
                uuid(jwt.getId()));
    }

    private Jwt decode(String token, String use) {
        Jwt jwt = decoder.decode(token);
        if (jwt.getExpiresAt() == null || !use.equals(jwt.getClaimAsString("token_use"))) {
            throw new BadJwtException("Invalid token claims");
        }
        return jwt;
    }

    private JwtClaimsSet.Builder claims(UUID userId, String use, Instant now, Instant expiresAt) {
        return JwtClaimsSet.builder().issuer(ISSUER).subject(userId.toString())
                .issuedAt(now).expiresAt(expiresAt).claim("token_use", use);
    }

    private String encode(JwtClaimsSet.Builder claims) {
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),
                claims.build())).getTokenValue();
    }

    private UUID uuid(String value) {
        if (value == null) {
            throw new BadJwtException("Missing token identifier");
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new BadJwtException("Invalid token identifier", exception);
        }
    }

    record RefreshGrant(RefreshSession.Key key, UUID tokenId) {}
}
