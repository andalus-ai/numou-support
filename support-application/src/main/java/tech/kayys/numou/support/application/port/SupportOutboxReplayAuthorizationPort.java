package tech.kayys.numou.support.application.port;

import io.smallrye.mutiny.Uni;
import tech.kayys.numou.support.application.api.ActorContext;

/** Checks the dedicated replay permission against the verified actor's effective tenant grants. */
public interface SupportOutboxReplayAuthorizationPort {
    Uni<Boolean> canReplay(ActorContext actor);
}
