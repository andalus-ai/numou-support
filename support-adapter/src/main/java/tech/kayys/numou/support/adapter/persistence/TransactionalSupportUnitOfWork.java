package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import tech.kayys.numou.foundation.application.transaction.UnitOfWork;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Enlists ticket writes and outbox inserts in one JTA transaction.
 * Quarkus keeps the transaction open until the returned Uni terminates.
 */
@ApplicationScoped
public class TransactionalSupportUnitOfWork implements UnitOfWork {
    @Override
    @Transactional
    public <R> Uni<R> execute(Supplier<Uni<R>> work) {
        Objects.requireNonNull(work, "work cannot be null");
        return Uni.createFrom().deferred(work);
    }
}
