package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * PostgreSQL lease operations for the Support outbox.
 *
 * Claim and completion are short database transactions. Network publication is
 * deliberately outside this adapter and must happen after claim() completes.
 */
@ApplicationScoped
public class JdbcSupportOutboxLeaseRepository {
    private static final String CLAIM_SQL = """
            WITH exhausted AS (
                UPDATE support_outbox_event
                SET dead_lettered_at = clock_timestamp(),
                    dead_letter_reason = COALESCE(last_error, 'Maximum delivery attempts exhausted'),
                    claim_token = NULL,
                    claimed_until = NULL
                WHERE published_at IS NULL
                  AND dead_lettered_at IS NULL
                  AND attempts >= max_attempts
                  AND claim_token IS NOT NULL
                  AND claimed_until <= clock_timestamp()
                RETURNING event_id
            ),
            candidates AS (
                SELECT event.event_id
                FROM support_outbox_event AS event
                WHERE event.published_at IS NULL
                  AND event.dead_lettered_at IS NULL
                  AND event.available_at <= clock_timestamp()
                  AND event.attempts < event.max_attempts
                  AND (event.claim_token IS NULL OR event.claimed_until <= clock_timestamp())
                  AND NOT EXISTS (
                      SELECT 1
                      FROM support_outbox_event AS earlier
                      WHERE earlier.tenant_id = event.tenant_id
                        AND earlier.aggregate_type = event.aggregate_type
                        AND earlier.aggregate_id = event.aggregate_id
                        AND earlier.aggregate_sequence < event.aggregate_sequence
                        AND earlier.published_at IS NULL
                  )
                ORDER BY event.available_at, event.created_at, event.event_id
                LIMIT ?
                FOR UPDATE OF event SKIP LOCKED
            )
            UPDATE support_outbox_event AS event
            SET claim_token = gen_random_uuid(),
                claimed_until = clock_timestamp() + (? * INTERVAL '1 second'),
                lease_generation = event.lease_generation + 1,
                attempts = event.attempts + 1
            FROM candidates
            WHERE event.event_id = candidates.event_id
            RETURNING event.event_id, event.tenant_id, event.aggregate_type,
                event.aggregate_id, event.aggregate_sequence, event.event_type, event.schema_version,
                event.payload::text AS payload, event.occurred_at, event.claim_token,
                event.lease_generation, event.attempts, event.max_attempts
            """;

    private final DataSource dataSource;

    @Inject
    public JdbcSupportOutboxLeaseRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource cannot be null");
    }

    /**
     * Claims at most batchSize eligible events. Expired leases can be reclaimed.
     * The returned token/generation pair fences every later mutation. A later
     * event for an aggregate remains ineligible until all earlier events publish.
     */
    public Uni<List<ClaimedSupportEvent>> claim(int batchSize, int leaseDurationSeconds) {
        if (batchSize < 1 || batchSize > 500) {
            return Uni.createFrom().failure(new IllegalArgumentException("batchSize must be between 1 and 500"));
        }
        if (leaseDurationSeconds < 1 || leaseDurationSeconds > 3600) {
            return Uni.createFrom().failure(
                    new IllegalArgumentException("leaseDurationSeconds must be between 1 and 3600"));
        }
        return blocking(() -> {
            List<ClaimedSupportEvent> claimed = new ArrayList<>();
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(CLAIM_SQL)) {
                statement.setInt(1, batchSize);
                statement.setInt(2, leaseDurationSeconds);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        claimed.add(new ClaimedSupportEvent(
                                rows.getObject("event_id", UUID.class),
                                rows.getObject("tenant_id", UUID.class),
                                rows.getString("aggregate_type"),
                                rows.getObject("aggregate_id", UUID.class),
                                rows.getLong("aggregate_sequence"),
                                rows.getString("event_type"),
                                rows.getInt("schema_version"),
                                rows.getString("payload"),
                                rows.getTimestamp("occurred_at").toInstant(),
                                rows.getObject("claim_token", UUID.class),
                                rows.getLong("lease_generation"),
                                rows.getInt("attempts"),
                                rows.getInt("max_attempts")));
                    }
                }
            } catch (SQLException e) {
                throw persistenceFailure("claim support outbox events", e);
            }
            return List.copyOf(claimed);
        });
    }

    /** Acknowledges only the exact lease that was claimed. False means stale lease. */
    public Uni<Boolean> acknowledge(UUID eventId, UUID claimToken, long leaseGeneration) {
        validateLease(eventId, claimToken, leaseGeneration);
        return blocking(() -> executeLeaseUpdate("""
                UPDATE support_outbox_event
                SET published_at = clock_timestamp(), claim_token = NULL, claimed_until = NULL
                WHERE event_id = ? AND claim_token = ? AND lease_generation = ?
                  AND published_at IS NULL AND dead_lettered_at IS NULL
                  AND claimed_until > clock_timestamp()
                """, eventId, claimToken, leaseGeneration));
    }

    /**
     * Releases a failed lease. The caller computes bounded backoff and supplies
     * a future retry time; after max_attempts the event is dead-lettered instead.
     * Error text must already be sanitized by the caller.
     */
    public Uni<Boolean> fail(UUID eventId, UUID claimToken, long leaseGeneration,
                             Instant retryAt, String sanitizedError) {
        validateLease(eventId, claimToken, leaseGeneration);
        Objects.requireNonNull(retryAt, "retryAt");
        String error = bounded(sanitizedError, 2000);
        return blocking(() -> {
            String sql = """
                    UPDATE support_outbox_event
                    SET last_error = ?, last_error_at = clock_timestamp(),
                        dead_lettered_at = CASE
                            WHEN attempts >= max_attempts THEN clock_timestamp() ELSE NULL END,
                        dead_letter_reason = CASE
                            WHEN attempts >= max_attempts THEN ? ELSE NULL END,
                        available_at = CASE
                            WHEN attempts >= max_attempts THEN available_at ELSE ? END,
                        claim_token = NULL, claimed_until = NULL
                    WHERE event_id = ? AND claim_token = ? AND lease_generation = ?
                      AND published_at IS NULL AND dead_lettered_at IS NULL
                      AND claimed_until > clock_timestamp()
                    """;
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, error);
                statement.setString(2, error);
                statement.setTimestamp(3, Timestamp.from(retryAt));
                statement.setObject(4, eventId);
                statement.setObject(5, claimToken);
                statement.setLong(6, leaseGeneration);
                return statement.executeUpdate() == 1;
            } catch (SQLException e) {
                throw persistenceFailure("release failed support outbox event", e);
            }
        });
    }

    private boolean executeLeaseUpdate(String sql, UUID eventId, UUID claimToken, long generation) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, eventId);
            statement.setObject(2, claimToken);
            statement.setLong(3, generation);
            return statement.executeUpdate() == 1;
        } catch (SQLException e) {
            throw persistenceFailure("complete support outbox lease", e);
        }
    }

    private static void validateLease(UUID eventId, UUID claimToken, long generation) {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(claimToken, "claimToken");
        if (generation < 1) throw new IllegalArgumentException("leaseGeneration must be positive");
    }

    private static String bounded(String value, int maxLength) {
        if (value == null || value.isBlank()) return "Unspecified delivery failure";
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static RuntimeException persistenceFailure(String operation, SQLException cause) {
        return new IllegalStateException("Could not " + operation, cause);
    }

    private static <T> Uni<T> blocking(java.util.concurrent.Callable<T> work) {
        return Uni.createFrom().item(() -> {
            try {
                return work.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
    }
}
