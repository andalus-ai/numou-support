package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import tech.kayys.numou.foundation.application.event.EventPublisher;
import tech.kayys.numou.foundation.domain.event.DomainEvent;
import tech.kayys.numou.support.domain.ticket.TicketId;
import tech.kayys.numou.support.domain.ticket.event.TicketAssigned;
import tech.kayys.numou.support.domain.ticket.event.TicketCommentAdded;
import tech.kayys.numou.support.domain.ticket.event.TicketCreated;
import tech.kayys.numou.support.domain.ticket.event.TicketStatusChanged;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Appends support domain events to the PostgreSQL outbox.
 * The reactive transaction remains active until the returned Uni completes; the
 * JDBC work is scheduled off the event loop and relies on Quarkus context
 * propagation to enlist the connection in the caller's JTA transaction.
 * This adapter never sends events over the network in the command transaction.
 */
@ApplicationScoped
public class JdbcSupportEventPublisher implements EventPublisher {
    private final DataSource dataSource;
    private final JsonMapper objectMapper;

    @Inject
    public JdbcSupportEventPublisher(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource cannot be null");
        this.objectMapper = JsonMapper.builder().build();
    }

    @Override
    @Transactional
    public Uni<Void> publish(List<DomainEvent> events) {
        if (events == null || events.isEmpty()) return Uni.createFrom().voidItem();
        return Uni.createFrom().item(() -> {
            append(events);
            return (Void) null;
        }).runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
    }

    private void append(List<DomainEvent> events) {
        String tenantSql = "SELECT tenant_id FROM support_ticket WHERE ticket_id = ?";
        String sequenceSql = """
                INSERT INTO support_outbox_aggregate_sequence
                    (tenant_id, aggregate_type, aggregate_id, next_sequence)
                VALUES (?, 'SupportTicket', ?, 1)
                ON CONFLICT (tenant_id, aggregate_type, aggregate_id)
                DO UPDATE SET next_sequence = support_outbox_aggregate_sequence.next_sequence + 1
                RETURNING next_sequence
                """;
        String insertSql = """
                INSERT INTO support_outbox_event
                    (event_id, tenant_id, aggregate_type, aggregate_id, aggregate_sequence,
                     event_type, schema_version, payload, occurred_at)
                VALUES (?, ?, 'SupportTicket', ?, ?, ?, 1, CAST(? AS jsonb), ?)
                ON CONFLICT (event_id) DO NOTHING
                """;
        try (Connection c = dataSource.getConnection()) {
            for (DomainEvent event : events) {
                TicketId ticketId = ticketId(event);
                UUID tenantId;
                try (PreparedStatement lookup = c.prepareStatement(tenantSql)) {
                    lookup.setObject(1, ticketId.value());
                    try (ResultSet rs = lookup.executeQuery()) {
                        if (!rs.next()) throw new IllegalStateException(
                                "Cannot append event for a ticket that is not persisted");
                        tenantId = rs.getObject("tenant_id", UUID.class);
                    }
                }

                long aggregateSequence;
                try (PreparedStatement sequence = c.prepareStatement(sequenceSql)) {
                    sequence.setObject(1, tenantId);
                    sequence.setObject(2, ticketId.value());
                    try (ResultSet rs = sequence.executeQuery()) {
                        if (!rs.next()) throw new IllegalStateException(
                                "Could not allocate Support ticket event sequence");
                        aggregateSequence = rs.getLong("next_sequence");
                    }
                }

                try (PreparedStatement insert = c.prepareStatement(insertSql)) {
                    insert.setObject(1, event.eventId());
                    insert.setObject(2, tenantId);
                    insert.setObject(3, ticketId.value());
                    insert.setLong(4, aggregateSequence);
                    insert.setString(5, event.eventType());
                    insert.setString(6, serialize(event));
                    insert.setTimestamp(7, Timestamp.from(event.occurredAt()));
                    insert.executeUpdate();
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not append support domain events to the outbox", e);
        }
    }

    private String serialize(DomainEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JacksonException e) {
            throw new IllegalStateException("Could not serialize support event " + event.eventType(), e);
        }
    }

    private static TicketId ticketId(DomainEvent event) {
        if (event instanceof TicketCreated e) return e.ticketId();
        if (event instanceof TicketAssigned e) return e.ticketId();
        if (event instanceof TicketCommentAdded e) return e.ticketId();
        if (event instanceof TicketStatusChanged e) return e.ticketId();
        throw new IllegalArgumentException("Unsupported Support domain event: " + event.getClass().getName());
    }
}
