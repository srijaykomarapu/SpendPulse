package com.spendpulse.auth;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

@Service
class AuthService {
    private final UserAccountRepository users;
    private final RefreshSessionRepository sessions;
    private final PasswordEncoder passwords;
    private final JwtService tokens;
    private final String dummyHash;

    AuthService(UserAccountRepository users, RefreshSessionRepository sessions,
                PasswordEncoder passwords, JwtService tokens) {
        this.users = users;
        this.sessions = sessions;
        this.passwords = passwords;
        this.tokens = tokens;
        dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    SessionTokens signup(String email, String password) {
        validatePasswordLength(password);
        String normalizedEmail = normalizeEmail(email);
        UUID userId = UUID.randomUUID();
        if (users.insert(userId, normalizedEmail, passwords.encode(password)) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account already uses this email");
        }
        return startSession(new UserProfile(userId, normalizedEmail));
    }

    @Transactional
    SessionTokens login(String email, String password) {
        validatePasswordLength(password);
        UserAccount account = users.findByEmail(normalizeEmail(email)).orElse(null);
        boolean matches = passwords.matches(password, account == null ? dummyHash : account.passwordHash());
        if (account == null || !matches) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        return startSession(new UserProfile(account.id(), account.email()));
    }

    @Transactional
    SessionTokens refresh(String token) {
        JwtService.RefreshGrant grant = refreshGrant(token);
        RefreshSession session = sessions.findByKey(grant.key()).orElseThrow(AuthService::invalidRefresh);
        Instant currentTime = Instant.now();
        if (!session.accepts(grant.tokenId(), currentTime)) {
            throw invalidRefresh();
        }
        Instant now = currentTime.truncatedTo(ChronoUnit.SECONDS);
        UserProfile user = profile(grant.key().userId());
        UUID nextTokenId = UUID.randomUUID();
        session.rotate(nextTokenId, now.plus(JwtService.REFRESH_TTL));
        return issue(user, grant.key(), nextTokenId, now);
    }

    @Transactional
    void logout(String token) {
        if (token == null) {
            return;
        }
        JwtService.RefreshGrant grant;
        try {
            grant = tokens.decodeRefresh(token);
        } catch (JwtException exception) {
            return;
        }
        // A refresh in another tab may have just rotated the token for this session.
        sessions.findByKey(grant.key()).ifPresent(sessions::delete);
    }

    @Transactional(readOnly = true)
    UserProfile profile(UUID userId) {
        return users.findById(userId)
                .map(account -> new UserProfile(account.id(), account.email()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account unavailable"));
    }

    private SessionTokens startSession(UserProfile user) {
        Instant now = timestamp();
        RefreshSession.Key key = new RefreshSession.Key(user.id(), UUID.randomUUID());
        UUID tokenId = UUID.randomUUID();
        sessions.save(new RefreshSession(key, tokenId, now.plus(JwtService.REFRESH_TTL)));
        return issue(user, key, tokenId, now);
    }

    private SessionTokens issue(UserProfile user, RefreshSession.Key key, UUID tokenId, Instant now) {
        return new SessionTokens(user, tokens.accessToken(user.id(), now), tokens.refreshToken(key, tokenId, now));
    }

    private JwtService.RefreshGrant refreshGrant(String token) {
        if (token == null || token.isBlank()) {
            throw invalidRefresh();
        }
        try {
            return tokens.decodeRefresh(token);
        } catch (JwtException exception) {
            throw invalidRefresh();
        }
    }

    private static ResponseStatusException invalidRefresh() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh session is invalid or expired");
    }

    private static void validatePasswordLength(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password must be at most 72 UTF-8 bytes");
        }
    }

    private static String normalizeEmail(String email) {
        String normalized = email.toLowerCase(Locale.ROOT);
        if (normalized.length() > 254) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email must be at most 254 characters");
        }
        return normalized;
    }

    private static Instant timestamp() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS);
    }

    record UserProfile(UUID id, String email) {}

    record SessionTokens(UserProfile user, String accessToken, String refreshToken) {}
}
