package dev.jotaeme.branchhub.integration;

import dev.jotaeme.branchhub.application.security.model.IssuedRefreshToken;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal.Reason;
import dev.jotaeme.branchhub.application.security.port.RefreshSessionPort;
import dev.jotaeme.branchhub.support.AbstractPostgresIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Covers each renewal rule against PostgreSQL. Time is simulated by moving the stored timestamps.
 */
class RefreshSessionPersistenceIntegrationTest extends AbstractPostgresIntegrationTest {

    /** Hashes in SQL, so the stored format is checked by something other than the adapter. */
    private static final String HASH = "encode(sha256(convert_to(?, 'UTF8')), 'hex')";

    @Autowired
    private RefreshSessionPort refreshSessions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private UUID userId;

    @BeforeEach
    void createUser() {
        userId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO iam_user (id, email, password_hash, enabled) VALUES (?, ?, 'unused', true)",
                userId, "refresh-" + userId + "@example.com");
    }

    @AfterEach
    void deleteUserWithItsSessions() {
        jdbcTemplate.update("DELETE FROM iam_user WHERE id = ?", userId);
    }

    @Test
    void shouldReturnADifferentTokenOnFirstUse() {
        String first = open();

        RefreshRenewal renewal = refreshSessions.renew(first);

        assertThat(renewal.reason()).isEqualTo(Reason.NONE);
        assertThat(renewal.isAccepted()).isTrue();
        assertThat(renewal.account().id()).isEqualTo(userId);
        assertThat(renewal.refreshToken().value()).isNotEqualTo(first);
        assertThat(refreshSessions.renew(renewal.refreshToken().value()).reason()).isEqualTo(Reason.NONE);
    }

    @Test
    void shouldStoreOnlyTheHashOfTheToken() {
        String token = open();

        List<String> stored = jdbcTemplate.queryForList(
                "SELECT t.token_hash FROM iam_refresh_token t JOIN iam_refresh_session s ON s.id = t.session_id "
                        + "WHERE s.user_id = ?",
                String.class, userId);

        assertThat(stored).singleElement().asString().matches("[0-9a-f]{64}").isNotEqualTo(token);
    }

    @Test
    void shouldRejectAnUnknownToken() {
        RefreshRenewal renewal = refreshSessions.renew("not-a-token");

        assertThat(renewal.reason()).isEqualTo(Reason.UNKNOWN);
        assertThat(renewal.isAccepted()).isFalse();
    }

    @Test
    void shouldRejectARevokedSession() {
        String token = open();
        refreshSessions.revoke(token);

        assertThat(refreshSessions.renew(token).reason()).isEqualTo(Reason.REVOKED);
        assertThat(revokedReasonOf(token)).isEqualTo("LOGOUT");
    }

    @Test
    void shouldIgnoreRevokingAnUnknownToken() {
        String token = open();

        refreshSessions.revoke("not-a-token");

        assertThat(refreshSessions.renew(token).isAccepted()).isTrue();
    }

    @Test
    void shouldRejectAnExpiredToken() {
        String token = open();
        jdbcTemplate.update("UPDATE iam_refresh_token SET expires_at = ? WHERE session_id = ?",
                ago(Duration.ofSeconds(1)), sessionOf(token));

        assertThat(refreshSessions.renew(token).reason()).isEqualTo(Reason.EXPIRED);
        assertThat(revokedReasonOf(token)).isNull();
    }

    @Test
    void shouldRejectAnExpiredSessionEvenIfTheTokenIsStillValid() {
        String token = open();
        expireSession(token);

        assertThat(refreshSessions.renew(token).reason()).isEqualTo(Reason.EXPIRED);
    }

    @Test
    void shouldRevokeTheSessionOfADisabledAccountForGood() {
        String token = open();
        jdbcTemplate.update("UPDATE iam_user SET enabled = false WHERE id = ?", userId);

        assertThat(refreshSessions.renew(token).reason()).isEqualTo(Reason.DISABLED);
        assertThat(revokedReasonOf(token)).isEqualTo("USER_DISABLED");

        jdbcTemplate.update("UPDATE iam_user SET enabled = true WHERE id = ?", userId);
        assertThat(refreshSessions.renew(token).reason()).isEqualTo(Reason.REVOKED);
    }

    @Test
    void shouldRenewALockedAccount() {
        String token = open();
        jdbcTemplate.update("UPDATE iam_user SET locked_until = ? WHERE id = ?",
                Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS)), userId);

        assertThat(refreshSessions.renew(token).isAccepted()).isTrue();
    }

    @Test
    void shouldRevokeOnlyThatSessionWhenATokenIsReusedAfterTheMargin() {
        String reused = open();
        String otherSession = open();
        String newest = refreshSessions.renew(reused).refreshToken().value();
        moveUse(reused, Duration.ofSeconds(11));

        assertThat(refreshSessions.renew(reused).reason()).isEqualTo(Reason.REUSED);

        assertThat(revokedReasonOf(reused)).isEqualTo("REUSE");
        assertThat(refreshSessions.renew(newest).reason()).isEqualTo(Reason.REVOKED);
        assertThat(refreshSessions.renew(otherSession).isAccepted()).isTrue();
    }

    @Test
    void shouldAcceptAReuseWithinTheMarginWithoutExtendingIt() {
        String token = open();
        refreshSessions.renew(token);
        moveUse(token, Duration.ofSeconds(5));
        Timestamp usedAt = usedAtOf(token);

        RefreshRenewal renewal = refreshSessions.renew(token);

        assertThat(renewal.reason()).isEqualTo(Reason.GRACE);
        assertThat(refreshSessions.renew(renewal.refreshToken().value()).reason()).isEqualTo(Reason.NONE);
        assertThat(usedAtOf(token)).isEqualTo(usedAt);
    }

    @Test
    void shouldAcceptTwoRenewalsOfTheSameTokenAtTheSameTime() throws Exception {
        String token = open();
        UUID sessionId = sessionOf(token);

        try (var executor = Executors.newFixedThreadPool(2)) {
            // Holding the row makes both renewals queue on it, so they really overlap.
            List<Future<RefreshRenewal>> renewals = new TransactionTemplate(transactionManager).execute(status -> {
                jdbcTemplate.queryForList(
                        "SELECT id FROM iam_refresh_session WHERE id = ? FOR UPDATE", sessionId);
                var submitted = List.of(
                        executor.submit(() -> refreshSessions.renew(token)),
                        executor.submit(() -> refreshSessions.renew(token)));
                awaitTwoBlockedQueries();
                return submitted;
            });

            assertThat(List.of(
                    renewals.get(0).get(10, TimeUnit.SECONDS).reason(),
                    renewals.get(1).get(10, TimeUnit.SECONDS).reason()))
                    .containsExactlyInAnyOrder(Reason.NONE, Reason.GRACE);
        }
    }

    @Test
    void shouldNotLetATokenOutliveItsSession() {
        IssuedRefreshToken first = refreshSessions.open(userId);
        assertThat(first.expiresAt()).isCloseTo(Instant.now().plus(14, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
        Instant sessionEnd = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS);
        jdbcTemplate.update("UPDATE iam_refresh_session SET expires_at = ? WHERE id = ?",
                Timestamp.from(sessionEnd), sessionOf(first.value()));

        RefreshRenewal renewal = refreshSessions.renew(first.value());

        assertThat(renewal.refreshToken().expiresAt()).isEqualTo(sessionEnd);
    }

    @Test
    void shouldDeleteExpiredSessionsWithTheirTokensOnTheNextLogin() {
        String expired = open();
        UUID expiredSession = sessionOf(expired);
        expireSession(expired);

        String current = open();

        assertThat(count("SELECT count(*) FROM iam_refresh_session WHERE id = ?", expiredSession)).isZero();
        assertThat(count("SELECT count(*) FROM iam_refresh_token WHERE session_id = ?", expiredSession)).isZero();
        assertThat(refreshSessions.renew(expired).reason()).isEqualTo(Reason.UNKNOWN);
        assertThat(refreshSessions.renew(current).isAccepted()).isTrue();
    }

    @Test
    void shouldLimitTheSessionToThirtyDays() {
        UUID sessionId = sessionOf(open());

        assertThat(count("SELECT count(*) FROM iam_refresh_session "
                + "WHERE id = ? AND expires_at = created_at + interval '720 hours'", sessionId)).isOne();
    }

    private String open() {
        return refreshSessions.open(userId).value();
    }

    private void expireSession(String token) {
        jdbcTemplate.update("UPDATE iam_refresh_session SET expires_at = ? WHERE id = ?",
                ago(Duration.ofSeconds(1)), sessionOf(token));
    }

    private void moveUse(String token, Duration age) {
        jdbcTemplate.update("UPDATE iam_refresh_token SET used_at = ? WHERE token_hash = " + HASH, ago(age), token);
    }

    private Timestamp usedAtOf(String token) {
        return jdbcTemplate.queryForObject(
                "SELECT used_at FROM iam_refresh_token WHERE token_hash = " + HASH, Timestamp.class, token);
    }

    private UUID sessionOf(String token) {
        return jdbcTemplate.queryForObject(
                "SELECT session_id FROM iam_refresh_token WHERE token_hash = " + HASH, UUID.class, token);
    }

    private String revokedReasonOf(String token) {
        return jdbcTemplate.queryForObject(
                "SELECT revoked_reason FROM iam_refresh_session WHERE id = ?", String.class, sessionOf(token));
    }

    private int count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Integer.class, args);
    }

    private void awaitTwoBlockedQueries() {
        Instant deadline = Instant.now().plusSeconds(10);
        while (count("SELECT count(DISTINCT pid) FROM pg_locks WHERE NOT granted") < 2) {
            assertThat(Instant.now()).as("both renewals should wait for the session row").isBefore(deadline);
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }
    }

    private static Timestamp ago(Duration duration) {
        return Timestamp.from(Instant.now().minus(duration));
    }
}
