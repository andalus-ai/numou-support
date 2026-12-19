package tech.kayys.numou.support.adapter.persistence;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.reliability.adapter.postgres.JdbcInboxCompletionAdapter;
import tech.kayys.numou.support.domain.ticket.Requester;
import tech.kayys.numou.support.domain.ticket.Ticket;
import tech.kayys.numou.support.domain.ticket.TicketId;
import tech.kayys.numou.support.domain.ticket.TicketPriority;
import tech.kayys.numou.support.domain.ticket.TicketType;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@QuarkusTestResource(SupportPostgresTestResource.class)
class SupportJdbcTransactionTest {
    @Inject
    DataSource dataSource;

    @Inject
    SupportJdbcTransaction transaction;

    @Inject
    JdbcTicketRepository tickets;

    @Inject
    JdbcSupportEventPublisher outbox;

    private final SupportInboxCompletion inboxCompletion =
            new SupportInboxCompletion(new JdbcInboxCompletionAdapter());

    @BeforeEach
    void ensureSharedInboxSchema() throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS platform_inbox (
                        entry_id UUID PRIMARY KEY,
                        event_id TEXT NOT NULL UNIQUE,
                        event_type TEXT NOT NULL,
                        received_at TIMESTAMPTZ NOT NULL,
                        handled BOOLEAN NOT NULL DEFAULT FALSE,
                        processing_token UUID,
                        locked_until TIMESTAMPTZ
                    )
                    """);
            statement.execute("ALTER TABLE platform_inbox ADD COLUMN IF NOT EXISTS processing_token UUID");
            statement.execute("ALTER TABLE platform_inbox ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ");
        }
    }

    @Test
    void ticketOutboxAndSharedInboxCompletionCommitOnOneConnection() throws Exception {
        UUID tenantId = UUID.randomUUID();
        String eventId = tenantId + ":provider-message-commit-" + UUID.randomUUID();
        UUID claimToken = seedInboxClaim(eventId);
        Ticket ticket = newTicket(tenantId);
        var events = ticket.pullDomainEvents();

        transaction.execute(connection -> {
            assertFalse(connection.getAutoCommit());
            tickets.saveNew(connection, ticket);
            outbox.appendWithinTransaction(connection, events);
            assertTrue(inboxCompletion.markHandled(connection, eventId, claimToken));
            return null;
        }).await().indefinitely();

        assertEquals(1, count("support_ticket", "ticket_id", ticket.id().value()));
        assertEquals(1, count("support_outbox_event", "aggregate_id", ticket.id().value()));
        assertEquals(1, count("support_outbox_aggregate_sequence", "aggregate_id", ticket.id().value()));
        assertTrue(inboxHandled(eventId));
    }

    @Test
    void ticketOutboxAndInboxCompletionRollbackTogether() throws Exception {
        UUID tenantId = UUID.randomUUID();
        String eventId = tenantId + ":provider-message-rollback-" + UUID.randomUUID();
        UUID claimToken = seedInboxClaim(eventId);
        Ticket ticket = newTicket(tenantId);
        var events = ticket.pullDomainEvents();

        assertThrows(RuntimeException.class, () -> transaction.execute(connection -> {
            assertFalse(connection.getAutoCommit());
            tickets.saveNew(connection, ticket);
            outbox.appendWithinTransaction(connection, events);
            assertTrue(inboxCompletion.markHandled(connection, eventId, claimToken));
            throw new IllegalStateException("force transaction rollback");
        }).await().indefinitely());

        assertEquals(0, count("support_ticket", "ticket_id", ticket.id().value()));
        assertEquals(0, count("support_outbox_event", "aggregate_id", ticket.id().value()));
        assertEquals(0, count("support_outbox_aggregate_sequence", "aggregate_id", ticket.id().value()));
        assertFalse(inboxHandled(eventId));
        assertTrue(inboxClaimStillPresent(eventId, claimToken));
    }

    private Ticket newTicket(UUID tenantId) {
        Instant now = Instant.now();
        return Ticket.create(TicketId.generate(), tech.kayys.numou.foundation.domain.tenant.TenantId.of(tenantId),
                new Requester.Anonymous("customer@example.net"), TicketType.QUESTION,
                TicketPriority.NORMAL, "Email intake transaction", "Transaction-bound persistence test", now);
    }

    private UUID seedInboxClaim(String eventId) throws Exception {
        UUID token = UUID.randomUUID();
        String sql = """
                INSERT INTO platform_inbox
                    (entry_id, event_id, event_type, received_at, handled, processing_token, locked_until)
                VALUES (?, ?, 'support.email.received', ?, false, ?, ?)
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, eventId);
            statement.setObject(3, java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC));
            statement.setObject(4, token);
            statement.setObject(5, java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(2));
            statement.executeUpdate();
        }
        return token;
    }

    private int count(String table, String column, UUID value) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT count(*) FROM " + table + " WHERE " + column + " = ?")) {
            statement.setObject(1, value);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    private boolean inboxHandled(String eventId) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT handled FROM platform_inbox WHERE event_id = ?")) {
            statement.setString(1, eventId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getBoolean(1);
            }
        }
    }

    private boolean inboxClaimStillPresent(String eventId, UUID token) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT processing_token = ? FROM platform_inbox WHERE event_id = ?")) {
            statement.setObject(1, token);
            statement.setString(2, eventId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getBoolean(1);
            }
        }
    }
}
