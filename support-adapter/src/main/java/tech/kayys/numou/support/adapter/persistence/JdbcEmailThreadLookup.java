package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.support.application.email.EmailRoute;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.ThreadLookup;
import tech.kayys.numou.support.domain.ticket.TicketId;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletableFuture;

/**
 * Tenant-scoped RFC 5322 Message-ID correlation. This adapter deliberately
 * does not interpret an explicit ticket token: tokens need a separately
 * verified signer/expiry/tenant contract before they can authorize a lookup.
 */
@ApplicationScoped
public class JdbcEmailThreadLookup implements ThreadLookup {
    private final SupportJdbcTransaction transaction;

    @Inject
    public JdbcEmailThreadLookup(SupportJdbcTransaction transaction) {
        this.transaction = Objects.requireNonNull(transaction, "transaction cannot be null");
    }

    @Override
    public CompletionStage<Optional<TicketId>> findTicket(
            EmailRoute route, List<String> references, String explicitTicketToken) {
        Objects.requireNonNull(route, "route cannot be null");
        if (explicitTicketToken != null && !explicitTicketToken.isBlank()) {
            return CompletableFuture.failedStage(new UnsupportedOperationException(
                    "Explicit email ticket tokens require a verified token resolver"));
        }
        List<String> normalized = normalizeReferences(references);
        if (normalized.isEmpty()) return CompletableFuture.completedFuture(Optional.empty());

        Uni<Optional<TicketId>> lookup = transaction.execute(connection -> {
            String sql = """
                    SELECT ticket_id
                    FROM support_email_thread_reference
                    WHERE tenant_id = ? AND normalized_message_id = ?
                    """;
            // RFC References are oldest-to-newest; the newest resolvable parent wins.
            for (int i = normalized.size() - 1; i >= 0; i--) {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setObject(1, route.tenantId().value());
                    statement.setString(2, normalized.get(i));
                    try (ResultSet rows = statement.executeQuery()) {
                        if (rows.next()) {
                            return Optional.of(TicketId.of(rows.getObject("ticket_id", java.util.UUID.class)));
                        }
                    }
                }
            }
            return Optional.empty();
        });
        return lookup.subscribeAsCompletionStage();
    }

    /**
     * Records an inbound or outbound Message-ID on the same connection as the
     * ticket mutation. Re-delivery to the same ticket is idempotent; a collision
     * that would rebind an ID to another ticket fails closed.
     */
    void recordMessage(Connection connection, EmailRoute route, String messageId, TicketId ticketId)
            throws SQLException {
        Objects.requireNonNull(connection, "connection cannot be null");
        Objects.requireNonNull(route, "route cannot be null");
        Objects.requireNonNull(ticketId, "ticketId cannot be null");
        if (connection.getAutoCommit()) {
            throw new SQLException("Email thread reference requires the caller's transaction connection");
        }
        String normalized = normalizeMessageId(messageId);
        String insert = """
                INSERT INTO support_email_thread_reference
                    (tenant_id, normalized_message_id, ticket_id)
                VALUES (?, ?, ?)
                ON CONFLICT (tenant_id, normalized_message_id) DO NOTHING
                """;
        try (PreparedStatement statement = connection.prepareStatement(insert)) {
            statement.setObject(1, route.tenantId().value());
            statement.setString(2, normalized);
            statement.setObject(3, ticketId.value());
            statement.executeUpdate();
        }

        String verify = """
                SELECT ticket_id FROM support_email_thread_reference
                WHERE tenant_id = ? AND normalized_message_id = ?
                """;
        try (PreparedStatement statement = connection.prepareStatement(verify)) {
            statement.setObject(1, route.tenantId().value());
            statement.setString(2, normalized);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || !ticketId.value().equals(rows.getObject("ticket_id", java.util.UUID.class))) {
                    throw new IllegalStateException("Email Message-ID is already correlated to another ticket");
                }
            }
        }
    }

    static List<String> normalizeReferences(List<String> references) {
        if (references == null || references.isEmpty()) return List.of();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String reference : references) {
            if (reference == null || reference.isBlank()) continue;
            normalized.add(normalizeMessageId(reference));
        }
        return List.copyOf(normalized);
    }

    static String normalizeMessageId(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Message-ID cannot be blank");
        }
        String normalized = value.trim();
        if (normalized.startsWith("<") && normalized.endsWith(">") && normalized.length() > 2) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        if (normalized.isBlank() || normalized.length() > 998
                || normalized.indexOf('<') >= 0 || normalized.indexOf('>') >= 0
                || normalized.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid RFC 5322 Message-ID reference");
        }
        return normalized;
    }
}
