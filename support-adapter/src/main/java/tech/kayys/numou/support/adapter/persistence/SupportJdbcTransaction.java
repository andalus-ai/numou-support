package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Opens one caller-visible JDBC connection inside a JTA transaction.
 *
 * <p>All JDBC effects in the callback share this exact connection. The
 * transaction manager owns commit and rollback; this class only closes the
 * logical connection handle after the callback completes.</p>
 */
@ApplicationScoped
public class SupportJdbcTransaction {
    private final DataSource dataSource;

    @Inject
    public SupportJdbcTransaction(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource cannot be null");
    }

    @Transactional
    public <T> Uni<T> execute(SqlWork<T> work) {
        Objects.requireNonNull(work, "work cannot be null");
        return Uni.createFrom().item(() -> {
            try (Connection connection = dataSource.getConnection()) {
                if (connection.getAutoCommit()) {
                    throw new IllegalStateException(
                            "Support JDBC transaction requires a JTA-enlisted connection with auto-commit disabled");
                }
                return work.execute(connection);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("Support JDBC transaction work failed", e);
            }
        }).runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
    }

    @FunctionalInterface
    public interface SqlWork<T> {
        T execute(Connection connection) throws Exception;
    }
}
