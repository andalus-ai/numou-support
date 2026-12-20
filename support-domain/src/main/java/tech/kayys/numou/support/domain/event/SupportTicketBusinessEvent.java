package tech.kayys.numou.support.domain.event;

import tech.kayys.numou.event.domain.BusinessEvent;
import tech.kayys.numou.event.domain.valueobject.EventVersion;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Versioned public integration envelope for Support ticket lifecycle events.
 *
 * <p>The original domain payload remains data, rather than being resolved to a
 * Java class from untrusted wire content. The stable event type and schema
 * version are persisted in the outbox row and validated by the shared event
 * serializer's application-owned allow-list.</p>
 */
public record SupportTicketBusinessEvent(
        UUID eventId,
        Instant occurredAt,
        String eventType,
        int schemaVersion,
        String aggregateType,
        UUID aggregateId,
        long aggregateSequence,
        Map<String, Object> data) implements BusinessEvent {

    public SupportTicketBusinessEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (eventType == null || !java.util.Set.of(
                "support.ticket-created",
                "support.ticket-assigned",
                "support.ticket-comment-added",
                "support.ticket-status-changed").contains(eventType)) {
            throw new IllegalArgumentException("Unsupported Support ticket event type");
        }
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion must be positive");
        }
        if (!"SupportTicket".equals(aggregateType)) {
            throw new IllegalArgumentException("aggregateType must be SupportTicket");
        }
        Objects.requireNonNull(aggregateId, "aggregateId");
        if (aggregateSequence < 1) {
            throw new IllegalArgumentException("aggregateSequence must be positive");
        }
        Objects.requireNonNull(data, "data");
        data = Collections.unmodifiableMap(new LinkedHashMap<>(data));
    }

    @Override
    public EventVersion eventVersion() {
        return EventVersion.of(schemaVersion, 0);
    }
}
