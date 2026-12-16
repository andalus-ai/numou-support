package tech.kayys.numou.support.application.port;

import io.smallrye.mutiny.Uni;

import java.util.UUID;

/** Tenant-scoped persistence boundary for operator-initiated outbox replay. */
public interface SupportOutboxReplayPort {
    Uni<Boolean> replay(UUID tenantId, UUID eventId, UUID verifiedOperatorId, String reason);
}
