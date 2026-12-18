package tech.kayys.numou.support.adapter.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class JdbcSupportOutboxReplayRepositoryPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource dataSource;
    private JdbcSupportOutboxReplayRepository repository;

    @BeforeAll
    static void migrateSchema() {
        PGSimpleDataSource postgres = new PGSimpleDataSource();
        postgres.setURL(POSTGRES.getJdbcUrl());
        postgres.setUser(POSTGRES.getUsername());
        postgres.setPassword(POSTGRES.getPassword());
        dataSource = postgres;
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
    }

    @BeforeEach
    void setUp() throws Exception {
        repository = new JdbcSupportOutboxReplayRepository(dataSource);
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE support_outbox_replay_audit, support_outbox_event CASCADE");
        }
    }

    @Test
    void replayIsTenantScopedAndAtomicallyAudited() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID event = insertDeadLetter(tenant);
        UUID operator = UUID.randomUUID();

        assertFalse(repository.replay(UUID.randomUUID(), event, operator, "retry after repair")
                .await().indefinitely());
        assertTrue(repository.replay(tenant, event, operator, "retry after repair")
                .await().indefinitely());

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT e.attempts, e.replay_count, e.dead_lettered_at,
                            a.tenant_id, a.operator_id, a.reason
                     FROM support_outbox_event e
                     JOIN support_outbox_replay_audit a ON a.event_id = e.event_id
                     WHERE e.tenant_id = ? AND e.event_id = ?
                     """)) {
            statement.setObject(1, tenant);
            statement.setObject(2, event);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt("attempts"));
                assertEquals(1, rows.getInt("replay_count"));
                assertNull(rows.getTimestamp("dead_lettered_at"));
                assertEquals(tenant, rows.getObject("tenant_id", UUID.class));
                assertEquals(operator, rows.getObject("operator_id", UUID.class));
                assertEquals("retry after repair", rows.getString("reason"));
            }
        }
    }

    @Test
    void replayRequiresDeadLetteredEventAndNonBlankReason() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID event = insertPending(tenant);
        assertFalse(repository.replay(tenant, event, UUID.randomUUID(), "manual retry")
                .await().indefinitely());
        assertThrows(IllegalArgumentException.class,
                () -> repository.replay(tenant, event, UUID.randomUUID(), "  "));
    }

    @Test
    void auditRowsCannotBeUpdatedOrDeleted() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID event = insertDeadLetter(tenant);
        assertTrue(repository.replay(tenant, event, UUID.randomUUID(), "operator approved")
                .await().indefinitely());

        assertThrows(java.sql.SQLException.class, () -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE support_outbox_replay_audit SET reason = 'tampered' WHERE event_id = ?")) {
                statement.setObject(1, event);
                statement.executeUpdate();
            }
        });
        assertThrows(java.sql.SQLException.class, () -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "DELETE FROM support_outbox_replay_audit WHERE event_id = ?")) {
                statement.setObject(1, event);
                statement.executeUpdate();
            }
        });
    }

    private UUID insertDeadLetter(UUID tenant) throws Exception {
        UUID id = insertPending(tenant);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE support_outbox_event
                     SET dead_lettered_at = clock_timestamp(), dead_letter_reason = 'poison event'
                     WHERE tenant_id = ? AND event_id = ?
                     """)) {
            statement.setObject(1, tenant);
            statement.setObject(2, id);
            statement.executeUpdate();
        }
        return id;
    }

    private UUID insertPending(UUID tenant) throws Exception {
        UUID id = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO support_outbox_event
                       (event_id, tenant_id, aggregate_type, aggregate_id, aggregate_sequence,
                        event_type, schema_version, payload, occurred_at)
                     VALUES (?, ?, 'SupportTicket', ?, 1, 'support.ticket-created', 1,
                             CAST(? AS jsonb), ?)
                     """)) {
            statement.setObject(1, id);
            statement.setObject(2, tenant);
            statement.setObject(3, UUID.randomUUID());
            statement.setString(4, "{\"ticketId\":\"" + id + "\"}");
            statement.setTimestamp(5, java.sql.Timestamp.from(Instant.now()));
            statement.executeUpdate();
        }
        return id;
    }
}
