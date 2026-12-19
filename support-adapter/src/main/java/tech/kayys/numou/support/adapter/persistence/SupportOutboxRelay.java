package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;
import tech.kayys.numou.event.domain.EventEnvelope;
import tech.kayys.numou.event.domain.identifier.EventId;
import tech.kayys.numou.event.domain.valueobject.EventMetadata;
import tech.kayys.numou.event.spi.port.EventPublisherPort;
import tech.kayys.numou.support.domain.event.SupportTicketBusinessEvent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Delivers Support outbox rows through Numou's shared EventPublisherPort.
 *
 * <p>The worker claims one row at a time so an aggregate's next sequence is
 * not leased while the previous event is still being published. The shared
 * publisher is optional at composition time; delivery stays disabled unless
 * an application explicitly enables it and provides exactly one publisher.</p>
 */
@ApplicationScoped
public class SupportOutboxRelay {
    private static final Logger LOG = Logger.getLogger(SupportOutboxRelay.class);

    private final JdbcSupportOutboxLeaseRepository leases;
    private final Instance<EventPublisherPort> publishers;
    private final ObjectMapper mapper;
    private final SupportOutboxRetryPolicy retryPolicy =
            new SupportOutboxRetryPolicy(Duration.ofSeconds(1), Duration.ofMinutes(5));

    @ConfigProperty(name = "numou.support.outbox.relay.enabled", defaultValue = "false")
    boolean enabled;

    @ConfigProperty(name = "numou.support.outbox.relay.batch-size", defaultValue = "25")
    int batchSize;

    @ConfigProperty(name = "numou.support.outbox.relay.lease-seconds", defaultValue = "60")
    int leaseSeconds;

    @Inject
    public SupportOutboxRelay(
            JdbcSupportOutboxLeaseRepository leases,
            Instance<EventPublisherPort> publishers,
            ObjectMapper mapper) {
        this.leases = leases;
        this.publishers = publishers;
        this.mapper = mapper;
    }

    /** Runs one bounded pass; the scheduler uses SKIP to prevent overlapping ticks. */
    public Uni<Integer> runOnce() {
        if (!enabled) return Uni.createFrom().item(0);
        if (batchSize < 1 || batchSize > 500) {
            return Uni.createFrom().failure(new IllegalStateException(
                    "numou.support.outbox.relay.batch-size must be between 1 and 500"));
        }
        if (leaseSeconds < 1 || leaseSeconds > 3600) {
            return Uni.createFrom().failure(new IllegalStateException(
                    "numou.support.outbox.relay.lease-seconds must be between 1 and 3600"));
        }
        if (publishers.isUnsatisfied() || publishers.isAmbiguous()) {
            return Uni.createFrom().failure(new IllegalStateException(
                    "Enabled Support outbox relay requires exactly one shared EventPublisherPort"));
        }
        return drain(0);
    }

    private Uni<Integer> drain(int processed) {
        if (processed >= batchSize) return Uni.createFrom().item(processed);
        return leases.claim(1, leaseSeconds).flatMap(claims -> {
            if (claims.isEmpty()) return Uni.createFrom().item(processed);
            ClaimedSupportEvent claim = claims.getFirst();
            return publish(claim)
                    .onFailure().recoverWithUni(failure -> recordFailure(claim, failure))
                    .flatMap(ignored -> drain(processed + 1));
        });
    }

    private Uni<Void> publish(ClaimedSupportEvent claim) {
        final SupportTicketBusinessEvent payload;
        try {
            JsonNode json = mapper.readTree(claim.payload());
            if (json == null || !json.isObject()) {
                throw new IllegalArgumentException("Support outbox payload must be a JSON object");
            }
            Map<?, ?> decoded = mapper.treeToValue(json, Map.class);
            Map<String, Object> data = new LinkedHashMap<>();
            decoded.forEach((key, value) -> {
                if (!(key instanceof String)) {
                    throw new IllegalArgumentException("Support event payload keys must be strings");
                }
                data.put((String) key, value);
            });
            payload = new SupportTicketBusinessEvent(
                    claim.eventId(), claim.occurredAt(), claim.eventType(), claim.schemaVersion(),
                    claim.aggregateType(), claim.aggregateId(), claim.aggregateSequence(), data);
        } catch (Exception e) {
            return Uni.createFrom().failure(e);
        }

        EventMetadata metadata = new EventMetadata(
                EventId.of(claim.eventId()),
                null,
                null,
                claim.tenantId(),
                null,
                null,
                claim.occurredAt().toString(),
                null);
        EventEnvelope<SupportTicketBusinessEvent> envelope = EventEnvelope.of(metadata, payload);

        return publishers.get().publish(envelope)
                .chain(() -> leases.acknowledge(
                        claim.eventId(), claim.claimToken(), claim.leaseGeneration()))
                .flatMap(acknowledged -> acknowledged
                        ? Uni.createFrom().voidItem()
                        : Uni.createFrom().failure(new IllegalStateException(
                                "Support outbox lease expired or was superseded before acknowledgement")));
    }

    private Uni<Void> recordFailure(ClaimedSupportEvent claim, Throwable failure) {
        String diagnostic = failure.getClass().getSimpleName();
        if (failure.getMessage() != null && !failure.getMessage().isBlank()) {
            diagnostic += ": " + failure.getMessage();
        }
        if (diagnostic.length() > 2000) diagnostic = diagnostic.substring(0, 2000);
        Instant retryAt = Instant.now().plus(retryPolicy.nextDelay(claim.attempts()));
        return leases.fail(claim.eventId(), claim.claimToken(), claim.leaseGeneration(),
                        retryAt, diagnostic)
                .replaceWithVoid();
    }

    /** Exposed for health/operations logging without changing delivery state. */
    public boolean isEnabled() {
        return enabled;
    }

    public void logFailure(Throwable failure) {
        LOG.error("Support outbox relay pass failed", failure);
    }
}
