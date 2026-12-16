package tech.kayys.numou.support.application.api.handler;

import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.identity.domain.user.UserId;
import tech.kayys.numou.support.application.api.ActorContext;
import tech.kayys.numou.support.application.api.ActorType;
import tech.kayys.numou.support.application.api.SupportActorProvider;
import tech.kayys.numou.support.application.api.command.ReplaySupportOutboxEventCommand;
import tech.kayys.numou.support.application.port.SupportOutboxReplayAuthorizationPort;
import tech.kayys.numou.support.application.port.SupportOutboxReplayPort;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReplaySupportOutboxEventHandlerTest {
    @Test
    void replayUsesTenantAndOperatorFromVerifiedActor() {
        var tenant = TenantId.generate();
        var user = UserId.newId();
        var actor = new ActorContext(tenant, ActorType.MANAGER, user, null);
        var eventId = UUID.randomUUID();
        var captured = new AtomicReference<String[]>();
        SupportActorProvider actors = () -> Uni.createFrom().item(actor);
        SupportOutboxReplayAuthorizationPort authorization = verified ->
                Uni.createFrom().item(verified.equals(actor));
        SupportOutboxReplayPort replay = (tenantId, requestedEvent, operatorId, reason) -> {
            captured.set(new String[]{tenantId.toString(), requestedEvent.toString(),
                    operatorId.toString(), reason});
            return Uni.createFrom().item(true);
        };
        var handler = new ReplaySupportOutboxEventHandler(actors, authorization, replay);

        boolean result = handler.handle(new ReplaySupportOutboxEventCommand(eventId, "  operator review  "))
                .await().indefinitely();

        assertThat(result).isTrue();
        assertThat(captured.get()).containsExactly(
                tenant.value().toString(), eventId.toString(), user.value().toString(), "operator review");
    }

    @Test
    void rejectsActorWithoutExplicitReplayPermissionBeforePersistence() {
        var actor = new ActorContext(TenantId.generate(), ActorType.MANAGER, UserId.newId(), null);
        var called = new AtomicReference<>(false);
        SupportActorProvider actors = () -> Uni.createFrom().item(actor);
        SupportOutboxReplayAuthorizationPort authorization = ignored -> Uni.createFrom().item(false);
        SupportOutboxReplayPort replay = (tenant, event, operator, reason) -> {
            called.set(true);
            return Uni.createFrom().item(true);
        };
        var handler = new ReplaySupportOutboxEventHandler(actors, authorization, replay);

        assertThatThrownBy(() -> handler.handle(
                new ReplaySupportOutboxEventCommand(UUID.randomUUID(), "incident review"))
                .await().indefinitely()).isInstanceOf(SecurityException.class);
        assertThat(called.get()).isFalse();
    }

    @Test
    void rejectsActorWithoutUserIdentity() {
        var actor = new ActorContext(TenantId.generate(), ActorType.SYSTEM, null, null);
        SupportActorProvider actors = () -> Uni.createFrom().item(actor);
        SupportOutboxReplayAuthorizationPort authorization = ignored -> Uni.createFrom().item(true);
        SupportOutboxReplayPort replay = (tenant, event, operator, reason) -> Uni.createFrom().item(true);
        var handler = new ReplaySupportOutboxEventHandler(actors, authorization, replay);

        assertThatThrownBy(() -> handler.handle(
                new ReplaySupportOutboxEventCommand(UUID.randomUUID(), "incident review"))
                .await().indefinitely()).isInstanceOf(SecurityException.class);
    }
}
