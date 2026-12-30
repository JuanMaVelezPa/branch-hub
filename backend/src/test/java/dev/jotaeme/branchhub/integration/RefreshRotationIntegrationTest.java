package dev.jotaeme.branchhub.integration;

import dev.jotaeme.branchhub.support.AbstractPostgresIntegrationTest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Login, refresh and logout through HTTP, with the real use cases and PostgreSQL.
 */
@AutoConfigureMockMvc
class RefreshRotationIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String COOKIE = "REFRESH_TOKEN";
    private static final int FOURTEEN_DAYS = 1_209_600;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MeterRegistry meterRegistry;

    private UUID userId;
    private String email;

    @BeforeEach
    void createUser() {
        userId = UUID.randomUUID();
        email = "rotation-" + userId + "@example.com";
        jdbcTemplate.update(
                "INSERT INTO iam_user (id, email, password_hash, enabled) VALUES (?, ?, ?, true)",
                userId, email, passwordEncoder.encode("secret123"));
    }

    @AfterEach
    void deleteUserWithItsSessions() {
        jdbcTemplate.update("DELETE FROM iam_user WHERE id = ?", userId);
    }

    @Test
    void shouldRotateTheRefreshCookie() throws Exception {
        double before = refreshCount("success", "none");
        Cookie first = login();

        Cookie second = refresh(first)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(cookie().httpOnly(COOKIE, true))
                .andReturn().getResponse().getCookie(COOKIE);

        assertThat(second.getValue()).isNotEqualTo(first.getValue());
        assertThat(second.getMaxAge()).isBetween(FOURTEEN_DAYS - 60, FOURTEEN_DAYS);
        assertThat(refreshCount("success", "none")).isEqualTo(before + 1);
    }

    @Test
    void shouldAcceptAReuseWithinTheMargin() throws Exception {
        double before = refreshCount("success", "grace");
        Cookie first = login();
        refresh(first).andExpect(status().isOk());

        refresh(first).andExpect(status().isOk());

        assertThat(refreshCount("success", "grace")).isEqualTo(before + 1);
    }

    @Test
    void shouldCloseOnlyThatSessionWhenATokenIsReusedLate() throws Exception {
        double before = refreshCount("failure", "reused");
        Cookie reused = login();
        Cookie newest = refresh(reused).andReturn().getResponse().getCookie(COOKIE);
        jdbcTemplate.update(
                "UPDATE iam_refresh_token SET used_at = ? WHERE used_at IS NOT NULL AND session_id IN "
                        + "(SELECT id FROM iam_refresh_session WHERE user_id = ?)",
                Timestamp.from(Instant.now().minusSeconds(11)), userId);
        Cookie otherSession = login();

        expectRejected(refresh(reused));

        // The 401 must not roll the revocation back.
        assertThat(revokedSessions("REUSE")).isOne();
        expectRejected(refresh(newest));
        refresh(otherSession).andExpect(status().isOk());
        assertThat(refreshCount("failure", "reused")).isEqualTo(before + 1);
    }

    @Test
    void shouldRevokeTheSessionOnLogout() throws Exception {
        Cookie session = login();

        mockMvc.perform(post("/api/v1/auth/logout").cookie(session))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge(COOKIE, 0));

        assertThat(revokedSessions("LOGOUT")).isOne();
        expectRejected(refresh(session));
    }

    @Test
    void shouldLogOutWithoutACookieOrWithAnUnknownToken() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout")).andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/auth/logout").cookie(new Cookie(COOKIE, "not-a-token")))
                .andExpect(status().isNoContent());
    }

    @Test
    void shouldCloseTheSessionOfADisabledAccountForGood() throws Exception {
        Cookie session = login();
        jdbcTemplate.update("UPDATE iam_user SET enabled = false WHERE id = ?", userId);

        expectRejected(refresh(session));
        assertThat(revokedSessions("USER_DISABLED")).isOne();

        jdbcTemplate.update("UPDATE iam_user SET enabled = true WHERE id = ?", userId);
        expectRejected(refresh(session));
    }

    @Test
    void shouldExplainOnlyAMissingCookie() throws Exception {
        double before = refreshCount("failure", "missing");

        mockMvc.perform(post("/api/v1/auth/refresh"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Refresh token is required"))
                .andExpect(cookie().maxAge(COOKIE, 0));
        expectRejected(refresh(new Cookie(COOKIE, "not-a-token")));

        assertThat(refreshCount("failure", "missing")).isEqualTo(before + 1);
    }

    private Cookie login() throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"secret123"}
                                """.formatted(email)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getCookie(COOKIE);
    }

    private ResultActions refresh(Cookie token) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie(COOKIE, token.getValue())));
    }

    private static void expectRejected(ResultActions response) throws Exception {
        response.andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid or expired refresh token"))
                .andExpect(cookie().maxAge(COOKIE, 0));
    }

    private Integer revokedSessions(String reason) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM iam_refresh_session WHERE user_id = ? AND revoked_reason = ?",
                Integer.class, userId, reason);
    }

    private double refreshCount(String outcome, String reason) {
        Counter counter = meterRegistry.find("app_auth_refresh_total")
                .tag("outcome", outcome).tag("reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }
}
