package dev.jotaeme.branchhub.integration;

import dev.jotaeme.branchhub.support.AbstractPostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves that Flyway, not Hibernate, built the schema the other context tests run on.
 */
class FlywayMigrationIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldApplyEveryMigrationExactlyOnce() {
        List<Map<String, Object>> versioned = jdbcTemplate.queryForList(
                "SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL "
                        + "ORDER BY installed_rank");

        assertThat(versioned).extracting(row -> row.get("version")).containsExactly("1", "2");
        assertThat(versioned).allSatisfy(row -> assertThat(row).containsEntry("success", true));
    }

    @Test
    void shouldCreateEveryApplicationTable() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = current_schema() AND table_type = 'BASE TABLE'",
                String.class);

        assertThat(tables).contains(
                "branch",
                "outbox_event",
                "processed_event",
                "iam_role",
                "iam_user",
                "iam_user_role",
                "iam_audit_log",
                "iam_refresh_session",
                "iam_refresh_token");
    }
}
