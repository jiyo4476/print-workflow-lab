package dev.yjimmy.printlab.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;

import dev.yjimmy.printlab.testsupport.TestDatabases;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.TreeSet;
import org.junit.Test;

public class MigrationTest {

    @Test
    public void migrationsApplyToEmptyDatabase() throws Exception {
        Database db = TestDatabases.fresh();
        try (Connection c = db.connect()) {
            Set<String> tables = new TreeSet<>();
            try (ResultSet rs = c.getMetaData().getTables(null, c.getSchema(), "%", new String[] {"TABLE"})) {
                while (rs.next()) {
                    tables.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
                }
            }
            assertThat(tables).contains(
                    "jobs", "job_properties", "job_steps", "documents", "document_properties",
                    "reprint_keys");
        }
    }

    /** Rows saved before V3 have no order of their own; they keep coming back by name. */
    @Test
    public void propertiesSavedBeforeTheOrderColumnComeBackByName() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        org.flywaydb.core.Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration").target("2").load().migrate();
        try (Connection c = java.sql.DriverManager.getConnection(url, "sa", "");
                java.sql.Statement s = c.createStatement()) {
            s.execute("INSERT INTO jobs (id, state, phase, document_count, created_at)"
                    + " VALUES ('j1', 'COMPLETE', 'COMPLETE', 0, TIMESTAMP WITH TIME ZONE"
                    + " '2026-01-01 00:00:00+00')");
            s.execute("INSERT INTO job_properties (job_id, prop_name, prop_value)"
                    + " VALUES ('j1', 'zip', '80202'), ('j1', 'account', '111')");
        }

        assertEquals(1, Database.migrate(url, "sa", ""));

        try (Connection c = java.sql.DriverManager.getConnection(url, "sa", "")) {
            assertThat(new JobRepository().find(c, "j1").orElseThrow().summary().properties()
                    .keySet()).containsExactly("account", "zip");
        }
    }

    @Test
    public void migrationsAreRepeatableNoOpOnSecondRun() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        assertEquals(3, Database.migrate(url, "sa", ""));
        assertEquals(0, Database.migrate(url, "sa", ""));
    }
}
