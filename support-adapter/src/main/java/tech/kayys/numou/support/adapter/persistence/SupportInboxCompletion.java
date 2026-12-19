package tech.kayys.numou.support.adapter.persistence;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tech.kayys.numou.reliability.spi.port.JdbcInboxCompletionPort;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

/** Delegates inbox completion to the shared Numou Reliability SPI. */
@ApplicationScoped
public class SupportInboxCompletion {
    private final JdbcInboxCompletionPort completionPort;

    @Inject
    public SupportInboxCompletion(JdbcInboxCompletionPort completionPort) {
        this.completionPort = Objects.requireNonNull(completionPort, "completionPort cannot be null");
    }

    /**
     * Completes an inbox claim on the exact connection used by the Support
     * ticket and outbox writes. A false result must abort the caller transaction.
     */
    public boolean markHandled(Connection connection, String tenantQualifiedEventId, UUID claimToken)
            throws SQLException {
        return completionPort.markHandled(connection, tenantQualifiedEventId, claimToken);
    }
}
