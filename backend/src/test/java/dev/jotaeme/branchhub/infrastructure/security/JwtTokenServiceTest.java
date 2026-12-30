package dev.jotaeme.branchhub.infrastructure.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.WeakKeyException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JwtTokenServiceTest {

    @Test
    void shouldIssueAndParseToken() {
        JwtTokenService service = new JwtTokenService(new JwtProperties(
                "test-secret-test-secret-test-secret-123",
                3600,
                7200,
                2592000,
                10,
                "REFRESH_TOKEN"));

        String token = service.issueAccessToken("admin", List.of("APP_ADMIN"));

        assertEquals("admin", service.extractSubjectFromAccessToken(token));
    }

    @Test
    void shouldFailWithInvalidToken() {
        JwtTokenService service = new JwtTokenService(new JwtProperties(
                "test-secret-test-secret-test-secret-123",
                3600,
                7200,
                2592000,
                10,
                "REFRESH_TOKEN"));

        assertThrows(RuntimeException.class, () -> service.extractSubjectFromAccessToken("invalid-token"));
    }

    @Test
    void shouldFailWhenTokenIsExpired() throws InterruptedException {
        JwtTokenService service = new JwtTokenService(new JwtProperties(
                "test-secret-test-secret-test-secret-123",
                1,
                2,
                2592000,
                10,
                "REFRESH_TOKEN"));
        String token = service.issueAccessToken("admin", List.of("APP_ADMIN"));

        Thread.sleep(1200);

        assertThrows(RuntimeException.class, () -> service.extractSubjectFromAccessToken(token));
    }

    /** Releases before v1.4.0 signed refresh tokens with this same key, and they last 14 days. */
    @Test
    void shouldRejectAnOldRefreshJwtUsedAsAccessToken() {
        JwtTokenService service = new JwtTokenService(new JwtProperties(
                "test-secret-test-secret-test-secret-123",
                3600,
                7200,
                2592000,
                10,
                "REFRESH_TOKEN"));
        String refreshToken = Jwts.builder()
                .subject("admin")
                .claim("token_type", "refresh")
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(Keys.hmacShaKeyFor("test-secret-test-secret-test-secret-123".getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertThrows(RuntimeException.class, () -> service.extractSubjectFromAccessToken(refreshToken));
    }

    @Test
    void shouldFailWithWeakSecret() {
        assertThrows(WeakKeyException.class, () -> new JwtTokenService(new JwtProperties("short-secret", 3600, 7200, 2592000, 10, "REFRESH_TOKEN")));
    }
}
