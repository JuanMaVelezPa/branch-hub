package dev.jotaeme.branchhub.integration;

import dev.jotaeme.branchhub.support.AbstractPostgresIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class LoginLockoutIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("security.jwt.secret", () -> "test-secret-test-secret-test-secret-123");
        registry.add("security.jwt.expiration-seconds", () -> "3600");
        registry.add("app.notifications.enabled", () -> "false");
        registry.add("app.security.bootstrap.enabled", () -> "false");
        registry.add("app.security.login.max-failed-attempts", () -> "3");
        registry.add("app.security.login.lockout-minutes", () -> "60");
    }

    @BeforeEach
    void seedAdminAndResetLockout() {
        jdbcTemplate.update("DELETE FROM iam_user_role");
        jdbcTemplate.update("DELETE FROM iam_user");
        jdbcTemplate.update("DELETE FROM iam_role");

        Instant now = Instant.now();
        Timestamp ts = Timestamp.from(now);
        UUID superRoleId = UUID.randomUUID();
        UUID appRoleId = UUID.randomUUID();
        UUID userRoleId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO iam_role (id, name, created_at) VALUES (?, ?, ?)",
                superRoleId,
                "SUPER_ADMIN",
                ts);
        jdbcTemplate.update(
                "INSERT INTO iam_role (id, name, created_at) VALUES (?, ?, ?)",
                appRoleId,
                "APP_ADMIN",
                ts);
        jdbcTemplate.update(
                "INSERT INTO iam_role (id, name, created_at) VALUES (?, ?, ?)",
                userRoleId,
                "USER",
                ts);

        UUID userId = UUID.randomUUID();
        String hash = passwordEncoder.encode("admin123");
        jdbcTemplate.update(
                "INSERT INTO iam_user (id, email, email_verified_at, password_hash, enabled, failed_login_count, "
                        + "locked_until, created_at, updated_at) VALUES (?, ?, ?, ?, true, 0, NULL, ?, ?)",
                userId,
                "admin",
                ts,
                hash,
                ts,
                ts);
        jdbcTemplate.update(
                "INSERT INTO iam_user_role (user_id, role_id, created_at) VALUES (?, ?, ?)",
                userId,
                superRoleId,
                ts);
        jdbcTemplate.update(
                "INSERT INTO iam_user_role (user_id, role_id, created_at) VALUES (?, ?, ?)",
                userId,
                appRoleId,
                ts);
    }

    @Test
    void shouldLockAccountAfterRepeatedFailedPasswordsThenAllowLoginAfterClear() throws Exception {
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"username":"admin","password":"wrong"}
                                    """))
                    .andExpect(status().isUnprocessableContent());
        }

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"admin","password":"admin123"}
                                """))
                .andExpect(status().isUnprocessableContent());

        Integer failed = jdbcTemplate.queryForObject(
                "SELECT failed_login_count FROM iam_user WHERE LOWER(email) = LOWER(?)",
                Integer.class,
                "admin");
        assertThat(failed).isEqualTo(3);

        jdbcTemplate.update(
                "UPDATE iam_user SET failed_login_count = 0, locked_until = NULL WHERE LOWER(email) = LOWER(?)",
                "admin");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"admin","password":"admin123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty());
    }
}
