package com.example.project_management_app.service;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.sql.DriverManager;
import static org.junit.jupiter.api.Assertions.*;

class TeamInvitationMigrationTest {
    @Test
    void migrationCreatesUniqueTeamRecipientInvitationsWithForeignKeys() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:team_invitation_migration;MODE=MySQL;DB_CLOSE_DELAY=-1")) {
            var statement = connection.createStatement();
            statement.execute("CREATE TABLE teams (id BIGINT PRIMARY KEY)");
            statement.execute("CREATE TABLE users (id BIGINT PRIMARY KEY)");
            statement.execute("INSERT INTO teams VALUES (1), (2)");
            statement.execute("INSERT INTO users VALUES (1), (2)");
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V20261210_01__team_invitations.sql"));
            String insert = "INSERT INTO team_invitations (team_id, recipient_id, token_hash, expires_at) "
                    + "VALUES (%d, %d, 'token-hash', CURRENT_TIMESTAMP)";
            statement.execute(insert.formatted(1, 1));
            statement.execute(insert.formatted(2, 1));
            statement.execute("UPDATE team_invitations SET accepted = TRUE WHERE team_id = 1");
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V20261210_02__invitation_acceptance_time.sql"));
            try (var rows = statement.executeQuery("SELECT accepted_at FROM team_invitations WHERE accepted = TRUE")) {
                assertTrue(rows.next());
                assertNull(rows.getTimestamp("accepted_at"));
            }
            assertThrows(java.sql.SQLException.class, () -> statement.execute(insert.formatted(1, 1)));
            assertThrows(java.sql.SQLException.class, () -> statement.execute(insert.formatted(99, 1)));
            assertThrows(java.sql.SQLException.class, () -> statement.execute(insert.formatted(1, 99)));
            try (var rows = statement.executeQuery("SELECT accepted FROM team_invitations WHERE team_id = 2")) {
                assertTrue(rows.next());
                assertFalse(rows.getBoolean("accepted"));
            }
        }
    }
}
