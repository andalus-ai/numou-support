package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import tech.kayys.numou.support.application.port.SupportOutboxReplayPort;

/**
 * Tenant-scoped persistence for operator-initiated dead-letter replay.
 *
 * <p>The caller must authorize the verified operator for the tenant and the
 * Support outbox replay permission before invoking this repository. This
 * adapter enforces tenant/event matching and atomically appends audit evidence
 * with the state transition. It does not grant or infer authorization.</p>
 */
@ApplicationScoped
public class JdbcSupportOutboxReplayRepository implements SupportOutboxReplayPort {
    private static final String REPLAY_SQL = """
            WITH replayed AS (
                UPDATE support_outbox_event
                SET dead_lettered_at = NULL,
                    available_at = clock_timestamp(),
                    attempts = 0,
                    replay_count = replay_count + 1,
                    last_replayed_at = clock_timestamp(),
                    claim_token = NULL,
                    claimed_until = NULL
                WHERE tenant_id = ?
                  AND event_id = ?
                  AND dead_lettered_at IS NOT NULL
                  AND published_at IS NULL
                  AND claim_token IS NULL
                RETURNING tenant_id, event_id
            )
            INSERT INTO support_outbox_replay_audit
                (replay_audit_id, tenant_id, event_id, operator_id, reason)
            SELECT ?, tenant_id, event_id, ?, ?
            FROM replayed
            RETURNING replay_audit_id
            """;

    private final DataSource dataSource;

    @Inject
    public JdbcSupportOutboxReplayRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource cannot be null");
    }

    /**
     * Requeues one dead-lettered event for a fresh attempt budget.
     *
     * @return true only when the tenant-scoped transition and audit append both occur
     */
    @Override
    public Uni<Boolean> replay(UUID tenantId, UUID eventId, UUID verifiedOperatorId, String reason) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(verifiedOperatorId, "verifiedOperatorId");
        String normalizedReason = normalizeReason(reason);
        return Uni.createFrom().item(() -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(REPLAY_SQL)) {
                statement.setObject(1, tenantId);
                statement.setObject(2, eventId);
                statement.setObject(3, UUID.randomUUID());
                statement.setObject(4, verifiedOperatorId);
                statement.setString(5, normalizedReason);
                try (var rows = statement.executeQuery()) {
                    return rows.next();
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not replay Support outbox event", e);
            }
        }).runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
    }

    private static String normalizeReason(String reason) {
        Objects.requireNonNull(reason, "reason");
        String normalized = reason.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Replay reason must not be blank");
        }
        if (normalized.length() > 1000) {
            throw new IllegalArgumentException("Replay reason must not exceed 1000 characters");
        }
        return normalized;
    }
}
