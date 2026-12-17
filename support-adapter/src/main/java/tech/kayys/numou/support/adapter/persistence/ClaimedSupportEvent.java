package tech.kayys.numou.support.adapter.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A committed outbox row leased to one relay worker.
 * The lease token and generation must be supplied unchanged to every completion operation.
 */
public record ClaimedSupportEvent(
        UUID eventId,
        UUID tenantId,
        String aggregateType,
        UUID aggregateId,
        long aggregateSequence,
        String eventType,
        int schemaVersion,
        String payload,
        Instant occurredAt,
        UUID claimToken,
        long leaseGeneration,
        int attempts,
        int maxAttempts) {

    public ClaimedSupportEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(aggregateType, "aggregateType");
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(claimToken, "claimToken");
        if (aggregateSequence < 1 || schemaVersion < 1 || leaseGeneration < 1 || attempts < 1
                || maxAttempts < 1 || attempts > maxAttempts) {
            throw new IllegalArgumentException("Invalid claimed outbox event metadata");
        }
    }
}
