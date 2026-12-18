package io.github.amansingh01.toolgate.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Admin;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Audit;
import io.github.amansingh01.toolgate.config.ToolgateProperties.AuditWriteMode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.PinMode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Pinning;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Secrets;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** The batching audit writer on its own: nothing lost, bad rows isolated, and it fails closed. */
class AuditWriterTest {

    static DataSource database;

    @BeforeAll
    static void migrate() {
        var postgres = PostgresContainer.INSTANCE;
        database = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(database).load().migrate();
    }

    @Test
    void everyRowQueuedFromManyThreadsIsStoredByFlush() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuditWriter writer = writer(database, Duration.ofSeconds(5), registry);
        String session = "batch-" + UUID.randomUUID();
        int rows = 2_000;
        try (ExecutorService pool = Executors.newFixedThreadPool(32)) {
            List<Future<Long>> queued = new ArrayList<>();
            for (int i = 0; i < rows; i++) {
                queued.add(pool.submit(() -> writer.enqueue(row(session, Instant.now()))));
            }
            for (Future<Long> f : queued) {
                f.get();
            }
        }
        assertThat(writer.flush(Duration.ofSeconds(10))).isTrue();
        assertThat(count(session)).isEqualTo(rows);
        assertThat(registry.get("toolgate.audit.batch.size").summary().max())
                .as("rows went in batches, not one at a time").isGreaterThan(1);
        writer.stop();
    }

    @Test
    void aRowTheDatabaseRejectsDoesNotTakeItsBatchWithIt() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuditWriter writer = writer(database, Duration.ofSeconds(5), registry);
        String session = "bad-row-" + UUID.randomUUID();
        writer.enqueue(row(session, Instant.now()));
        writer.enqueue(row(session, null)); // occurred_at is NOT NULL
        writer.enqueue(row(session, Instant.now()));
        assertThat(writer.flush(Duration.ofSeconds(10))).isTrue();
        assertThat(count(session)).isEqualTo(2);
        assertThat(registry.get("toolgate.audit.rows.dropped").counter().count()).isEqualTo(1);
        writer.stop();
    }

    @Test
    void refusesNewRowsOnceTheDatabaseIsTooFarBehind() throws Exception {
        DataSource unreachable = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/toolgate?connectTimeout=1", "x", "x");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuditWriter writer = writer(unreachable, Duration.ofMillis(200), registry);
        writer.enqueue(row("down", Instant.now()));
        Thread.sleep(400);
        assertThatThrownBy(() -> writer.enqueue(row("down", Instant.now())))
                .isInstanceOf(AuditUnavailableException.class)
                .hasMessageContaining("behind");
        assertThat(writer.flush(Duration.ofMillis(100))).isFalse();
        assertThat(registry.get("toolgate.audit.refused").counter().count()).isEqualTo(1);
        writer.stop();
    }

    private static AuditWriter writer(DataSource dataSource, Duration maxLag, SimpleMeterRegistry registry) {
        Audit audit = new Audit(true, 4096, AuditWriteMode.BATCHED, 200, 10_000, maxLag, Duration.ofSeconds(1));
        ToolgateProperties properties = new ToolgateProperties(Map.of(), new Pinning(PinMode.TRUST_ON_FIRST_USE), audit,
                new Admin("k", null, null), new Secrets(PostgresContainer.TEST_MASTER_KEY, null), null, null);
        return new AuditWriter(new JdbcTemplate(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), properties, registry);
    }

    private static AuditRow row(String session, Instant at) {
        return new AuditRow(at, session, "notes", "tools/call", "1", "search_notes", AuditDecision.CALL_ALLOWED,
                "test", "{}", 200, 1L, session);
    }

    private static int count(String session) {
        return new JdbcTemplate(database).queryForObject(
                "select count(*) from audit_event where session_id = ?", Integer.class, session);
    }
}
