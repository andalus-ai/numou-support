package tech.kayys.numou.support.application.api.handler;

import io.smallrye.mutiny.Uni;
import tech.kayys.numou.support.application.api.ActorContext;
import tech.kayys.numou.support.application.api.SupportActorProvider;
import tech.kayys.numou.support.application.api.command.ReplaySupportOutboxEventCommand;
import tech.kayys.numou.support.application.port.SupportOutboxReplayAuthorizationPort;
import tech.kayys.numou.support.application.port.SupportOutboxReplayPort;

import java.util.Objects;

/**
 * Replays a dead-letter event only for a verified Support actor with the
 * dedicated support.outbox.replay permission. Identity fields are never
 * accepted from the command.
 */
public final class ReplaySupportOutboxEventHandler {
    private final SupportActorProvider actors;
    private final SupportOutboxReplayAuthorizationPort authorization;
    private final SupportOutboxReplayPort replay;

    public ReplaySupportOutboxEventHandler(
            SupportActorProvider actors,
            SupportOutboxReplayAuthorizationPort authorization,
            SupportOutboxReplayPort replay) {
        this.actors = Objects.requireNonNull(actors, "actors");
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.replay = Objects.requireNonNull(replay, "replay");
    }

    public Uni<Boolean> handle(ReplaySupportOutboxEventCommand command) {
        Objects.requireNonNull(command, "command");
        return actors.currentActor().flatMap(actor -> authorizeAndReplay(actor, command));
    }

    private Uni<Boolean> authorizeAndReplay(ActorContext actor, ReplaySupportOutboxEventCommand command) {
        if (actor == null || actor.userId() == null) {
            return Uni.createFrom().failure(new SecurityException("A verified user actor is required"));
        }
        return authorization.canReplay(actor).flatMap(allowed -> {
            if (!Boolean.TRUE.equals(allowed)) {
                return Uni.createFrom().failure(new SecurityException("Missing permission: support.outbox.replay"));
            }
            return replay.replay(
                    actor.tenantId().value(),
                    command.eventId(),
                    actor.userId().value(),
                    command.reason());
        });
    }
}
