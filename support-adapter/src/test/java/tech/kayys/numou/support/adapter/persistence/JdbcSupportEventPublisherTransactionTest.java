package tech.kayys.numou.support.adapter.persistence;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.transaction.UserTransaction;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.support.domain.ticket.TicketId;
import tech.kayys.numou.support.domain.ticket.TicketPriority;
import tech.kayys.numou.support.domain.ticket.TicketType;
import tech.kayys.numou.support.domain.ticket.event.TicketCreated;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
@QuarkusTestResource(SupportPostgresTestResource.class)
class JdbcSupportEventPublisherTransactionTest {
    @Inject
    DataSource dataSource;

    @Inject
    JdbcSupportEventPublisher publisher;

    @Inject
    UserTransaction transaction;

    @Test
    void outboxAppendRollsBackWithTicketTransactionAcrossWorkerThread() throws Exception {
        UUID tenantId = UUID.randomUUID();
        TicketId ticketId = TicketId.of(UUID.randomUUID());
        Instant now = Instant.parse("2026-12-16T00:00:00Z");
        TicketCreated event = new TicketCreated(
                UUID.randomUUID(), now, ticketId, TicketType.QUESTION, TicketPriority.NORMAL);

        transaction.begin();
        try {
            insertTicket(tenantId, ticketId.value(), now);
            publisher.publish(List.of(event)).await().indefinitely();
            transaction.rollback();
        } finally {
            try {
                transaction.rollback();
            } catch (Exception ignored) {
                // The transaction may already have been rolled back above.
            }
        }

        assertEquals(0, count("support_ticket", "ticket_id", ticketId.value()));
        assertEquals(0, count("support_outbox_event", "event_id", event.eventId()));
        assertEquals(0, count("support_outbox_aggregate_sequence", "aggregate_id", ticketId.value()));
    }

    private void insertTicket(UUID tenantId, UUID ticketId, Instant now) throws Exception {
        String sql = """
                INSERT INTO support_ticket
                    (ticket_id, tenant_id, requester_kind, requester_external_reference,
                     ticket_type, priority, status, subject, description, created_at, updated_at)
                VALUES (?, ?, 'ANONYMOUS', 'test-requester', 'QUESTION', 'NORMAL', 'NEW',
                        'Transaction test', 'Rollback proof', ?, ?)
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, ticketId);
            statement.setObject(2, tenantId);
            statement.setTimestamp(3, Timestamp.from(now));
            statement.setTimestamp(4, Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    private int count(String table, String idColumn, UUID id) throws Exception {
        // Table/column names are constants at call sites, never request input.
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT count(*) FROM " + table + " WHERE " + idColumn + " = ?")) {
            statement.setObject(1, id);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }
}
