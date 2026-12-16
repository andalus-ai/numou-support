package tech.kayys.numou.support.adapter.security;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tech.kayys.numou.identity.application.port.EffectivePermissionPort;
import tech.kayys.numou.support.application.api.ActorContext;
import tech.kayys.numou.support.application.port.SupportOutboxReplayAuthorizationPort;

import java.util.Objects;
import java.util.Set;

/** Evaluates replay using the shared Identity effective-permission service. */
@ApplicationScoped
public class IdentitySupportOutboxReplayAuthorizationAdapter
        implements SupportOutboxReplayAuthorizationPort {
    public static final String PERMISSION_REPLAY = "support.outbox.replay";

    private final EffectivePermissionPort permissions;

    @Inject
    public IdentitySupportOutboxReplayAuthorizationAdapter(EffectivePermissionPort permissions) {
        this.permissions = Objects.requireNonNull(permissions, "permissions");
    }

    @Override
    public Uni<Boolean> canReplay(ActorContext actor) {
        Objects.requireNonNull(actor, "actor");
        if (actor.userId() == null) {
            return Uni.createFrom().item(false);
        }
        return permissions.permissionsFor(actor.tenantId(), actor.userId())
                .map(grants -> grants != null && Set.copyOf(grants).contains(PERMISSION_REPLAY));
    }
}
