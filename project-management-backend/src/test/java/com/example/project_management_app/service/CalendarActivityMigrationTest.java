package com.example.project_management_app.service;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

class CalendarActivityMigrationTest {
    @Test
    void migrationPreservesExistingNotificationsAndCreatesIndependentConstrainedHistory() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:calendar_migration;MODE=MySQL;DB_CLOSE_DELAY=-1")) {
            var statement = connection.createStatement();
            statement.execute("CREATE TABLE notifications (id BIGINT PRIMARY KEY, content VARCHAR(255))");
            statement.execute("INSERT INTO notifications VALUES (1, 'Existing notification')");
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V20261119_01__calendar_activity.sql"));
            try (var rows = statement.executeQuery("SELECT * FROM notifications")) {
                assertTrue(rows.next());
                assertEquals("Existing notification", rows.getString("content"));
                assertNull(rows.getString("calendar_event_type"));
                assertNull(rows.getString("calendar_event_title"));
                assertFalse(rows.next());
            }
            String insert = "INSERT INTO calendar_activities (actor_id, calendar_event_id, event_type, title, operation, created_at) "
                    + "VALUES (42, 99, '%s', 'Deleted event', '%s', CURRENT_TIMESTAMP)";
            statement.execute(insert.formatted("meeting", "DELETED"));
            statement.execute(insert.formatted("custom", "UPDATED"));
            assertThrows(java.sql.SQLException.class, () -> statement.execute(insert.formatted("task", "CREATED")));
            assertThrows(java.sql.SQLException.class, () -> statement.execute(insert.formatted("custom", "INVALID")));
            try (var keys = connection.getMetaData().getImportedKeys(null, null, "CALENDAR_ACTIVITIES")) {
                assertFalse(keys.next());
            }
        }
    }
}
