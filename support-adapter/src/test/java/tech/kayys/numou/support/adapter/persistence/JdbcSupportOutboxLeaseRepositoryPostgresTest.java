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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class JdbcSupportOutboxLeaseRepositoryPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource dataSource;
    private JdbcSupportOutboxLeaseRepository repository;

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
        repository = new JdbcSupportOutboxLeaseRepository(dataSource);
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE support_outbox_event, support_outbox_aggregate_sequence, support_ticket_comment, support_ticket CASCADE");
        }
    }

    @Test
    void concurrentClaimersNeverReceiveTheSameEvent() throws Exception {
        for (int i = 0; i < 20; i++) insertEvent();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> repository.claim(20, 30).await().indefinitely());
            var second = executor.submit(() -> repository.claim(20, 30).await().indefinitely());
            List<ClaimedSupportEvent> a = first.get(10, TimeUnit.SECONDS);
            List<ClaimedSupportEvent> b = second.get(10, TimeUnit.SECONDS);
            List<UUID> ids = new ArrayList<>();
            a.forEach(event -> ids.add(event.eventId()));
            b.forEach(event -> ids.add(event.eventId()));
            assertEquals(20, ids.size());
            assertEquals(20, ids.stream().distinct().count());
        }
    }

    @Test
    void laterEventCannotBeClaimedUntilEarlierEventIsPublished() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        UUID firstId = insertEvent(tenantId, aggregateId, 1);
        UUID secondId = insertEvent(tenantId, aggregateId, 2);

        List<ClaimedSupportEvent> firstClaim = repository.claim(10, 30).await().indefinitely();
        assertEquals(1, firstClaim.size());
        assertEquals(firstId, firstClaim.getFirst().eventId());

        ClaimedSupportEvent first = firstClaim.getFirst();
        assertTrue(repository.acknowledge(first.eventId(), first.claimToken(), first.leaseGeneration())
                .await().indefinitely());

        List<ClaimedSupportEvent> secondClaim = repository.claim(10, 30).await().indefinitely();
        assertEquals(1, secondClaim.size());
        assertEquals(secondId, secondClaim.getFirst().eventId());
    }

    @Test
    void deadLetteredEarlierEventBlocksLaterEventsUntilReplay() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        UUID firstId = insertEvent(tenantId, aggregateId, 1);
        insertEvent(tenantId, aggregateId, 2);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE support_outbox_event
                     SET dead_lettered_at = clock_timestamp(), dead_letter_reason = 'poison event'
                     WHERE event_id = ?
                     """)) {
            statement.setObject(1, firstId);
            statement.executeUpdate();
        }

        assertTrue(repository.claim(10, 30).await().indefinitely().isEmpty());
    }

    @Test
    void staleLeaseCannotAcknowledgeAfterReclaim() throws Exception {
        UUID eventId = insertEvent();
        ClaimedSupportEvent first = repository.claim(1, 30).await().indefinitely().getFirst();
        expireLease(eventId);
        ClaimedSupportEvent second = repository.claim(1, 30).await().indefinitely().getFirst();

        assertTrue(second.leaseGeneration() > first.leaseGeneration());
        assertNotEquals(first.claimToken(), second.claimToken());
        assertFalse(repository.acknowledge(first.eventId(), first.claimToken(), first.leaseGeneration())
                .await().indefinitely());
        assertTrue(repository.acknowledge(second.eventId(), second.claimToken(), second.leaseGeneration())
                .await().indefinitely());
    }

    @Test
    void failedLastAttemptMovesEventToDeadLetter() throws Exception {
        UUID eventId = insertEvent();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE support_outbox_event SET max_attempts = 1 WHERE event_id = ?")) {
            statement.setObject(1, eventId);
            statement.executeUpdate();
        }
        ClaimedSupportEvent claimed = repository.claim(1, 30).await().indefinitely().getFirst();

        assertTrue(repository.fail(eventId, claimed.claimToken(), claimed.leaseGeneration(),
                Instant.now().plusSeconds(60), "broker unavailable").await().indefinitely());

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT dead_lettered_at, claim_token, dead_letter_reason FROM support_outbox_event WHERE event_id = ?")) {
            statement.setObject(1, eventId);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertNotNull(rows.getTimestamp("dead_lettered_at"));
                assertNull(rows.getObject("claim_token"));
                assertEquals("broker unavailable", rows.getString("dead_letter_reason"));
            }
        }
    }

    @Test
    void expiredLeaseAtAttemptLimitIsDeadLetteredInsteadOfStranded() throws Exception {
        UUID eventId = insertEvent();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE support_outbox_event SET max_attempts = 1 WHERE event_id = ?")) {
            statement.setObject(1, eventId);
            statement.executeUpdate();
        }
        repository.claim(1, 30).await().indefinitely().getFirst();
        expireLease(eventId);

        assertTrue(repository.claim(1, 30).await().indefinitely().isEmpty());
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT dead_lettered_at, claim_token FROM support_outbox_event WHERE event_id = ?")) {
            statement.setObject(1, eventId);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertNotNull(rows.getTimestamp("dead_lettered_at"));
                assertNull(rows.getObject("claim_token"));
            }
        }
    }

    private UUID insertEvent() throws Exception {
        return insertEvent(UUID.randomUUID(), UUID.randomUUID(), 1);
    }

    private UUID insertEvent(UUID tenantId, UUID aggregateId, long sequence) throws Exception {
        UUID id = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO support_outbox_event
                       (event_id, tenant_id, aggregate_type, aggregate_id, aggregate_sequence,
                        event_type, schema_version, payload, occurred_at)
                     VALUES (?, ?, 'SupportTicket', ?, ?, 'support.ticket-created', 1,
                             CAST(? AS jsonb), ?)
                     """)) {
            statement.setObject(1, id);
            statement.setObject(2, tenantId);
            statement.setObject(3, aggregateId);
            statement.setLong(4, sequence);
            statement.setString(5, "{\"ticketId\":\"" + id + "\"}");
            statement.setTimestamp(6, java.sql.Timestamp.from(Instant.now()));
            statement.executeUpdate();
        }
        return id;
    }

    private void expireLease(UUID eventId) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE support_outbox_event SET claimed_until = clock_timestamp() - INTERVAL '1 second' WHERE event_id = ?")) {
            statement.setObject(1, eventId);
            statement.executeUpdate();
        }
    }
}
