package tech.kayys.numou.support.adapter.persistence;

import io.quarkus.scheduler.Scheduled;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/** Quarkus-managed lifecycle for the opt-in Support outbox relay. */
@ApplicationScoped
public class SupportOutboxRelayScheduler {
    private final SupportOutboxRelay relay;

    @Inject
    public SupportOutboxRelayScheduler(SupportOutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(every = "{numou.support.outbox.relay.interval:1s}",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            identity = "support-outbox-relay")
    Uni<Void> tick() {
        return relay.runOnce()
                .onFailure().invoke(relay::logFailure)
                .onFailure().recoverWithItem(0)
                .replaceWithVoid();
    }
}
