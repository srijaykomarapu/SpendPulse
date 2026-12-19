package com.spendpulse.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    private static final String REFRESH_COOKIE = "spendpulse_refresh";
    private static final String SESSION_HEADER = "X-SpendPulse-Session";

    private final AuthService auth;
    private final boolean secureCookie;

    AuthController(AuthService auth, @Value("${spendpulse.auth.secure-cookie}") boolean secureCookie) {
        this.auth = auth;
        this.secureCookie = secureCookie;
    }

    @PostMapping(value = "/signup", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AuthResponse> signup(@Valid @RequestBody SignupRequest request) {
        return sessionResponse(auth.signup(request.email(), request.password()), HttpStatus.CREATED);
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return sessionResponse(auth.login(request.email(), request.password()), HttpStatus.OK);
    }

    @PostMapping("/refresh")
    ResponseEntity<AuthResponse> refresh(@RequestHeader(SESSION_HEADER) String sessionHeader,
                                         @CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        return sessionResponse(auth.refresh(token), HttpStatus.OK);
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@RequestHeader(SESSION_HEADER) String sessionHeader,
                                @CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        auth.logout(token);
        return ResponseEntity.noContent()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, refreshCookie("", Duration.ZERO).toString())
                .build();
    }

    @GetMapping("/me")
    ResponseEntity<AuthService.UserProfile> me(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(auth.profile(UUID.fromString(jwt.getSubject())));
    }

    private ResponseEntity<AuthResponse> sessionResponse(AuthService.SessionTokens tokens, HttpStatus status) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, refreshCookie(tokens.refreshToken(), JwtService.REFRESH_TTL).toString())
                .body(new AuthResponse(tokens.user(), tokens.accessToken(), JwtService.ACCESS_TTL.toSeconds()));
    }

    private ResponseCookie refreshCookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true).secure(secureCookie).sameSite("Strict")
                .path("/api/auth").maxAge(maxAge).build();
    }

    record SignupRequest(@NotBlank @Email @Size(max = 254) String email,
                         @NotBlank @Size(min = 8, max = 72) String password) {}

    record LoginRequest(@NotBlank @Email @Size(max = 254) String email,
                        @NotBlank @Size(max = 72) String password) {}

    record AuthResponse(AuthService.UserProfile user, String accessToken, long expiresIn) {}
}
