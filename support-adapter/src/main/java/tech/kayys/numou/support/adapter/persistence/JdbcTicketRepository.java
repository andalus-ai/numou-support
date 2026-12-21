package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tech.kayys.numou.ecosystem.domain.identifier.ParticipantId;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.identity.domain.user.UserId;
import tech.kayys.numou.support.application.port.TicketConcurrencyException;
import tech.kayys.numou.support.application.port.TicketRepository;
import tech.kayys.numou.support.domain.ticket.*;

import javax.sql.DataSource;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL adapter. Every read and write includes the tenant predicate. */
@ApplicationScoped
public class JdbcTicketRepository implements TicketRepository {
    private final DataSource dataSource;

    @Inject
    public JdbcTicketRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource cannot be null");
    }

    @Override
    public Uni<Ticket> saveNew(Ticket ticket) {
        Objects.requireNonNull(ticket, "ticket cannot be null");
        return blocking(() -> {
            try (Connection connection = dataSource.getConnection()) {
                return saveNew(connection, ticket);
            } catch (SQLException e) {
                throw persistenceFailure("insert ticket", e);
            }
        });
    }

    /**
     * Inserts a ticket using a connection owned by the caller's transaction.
     * Package-private so only adapter-level transaction coordinators can use it.
     */
    Ticket saveNew(Connection connection, Ticket ticket) throws SQLException {
        Objects.requireNonNull(connection, "connection cannot be null");
        Objects.requireNonNull(ticket, "ticket cannot be null");
        if (ticket.getVersion() != 0) {
            throw new IllegalArgumentException("A new ticket must start at version zero");
        }
        String sql = """
                INSERT INTO support_ticket (
                    ticket_id, tenant_id, requester_kind, requester_participant_id,
                    requester_role, requester_external_reference, ticket_type, priority,
                    status, waiting_reason, assigned_agent_id, assigned_at, resolved_at,
                    closed_at, subject, description, created_at, updated_at, version
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindTicket(statement, ticket, 1);
            statement.executeUpdate();
            insertMissingComments(connection, ticket);
            return ticket;
        }
    }

    @Override
    public Uni<Ticket> save(Ticket ticket, int expectedVersion) {
        Objects.requireNonNull(ticket, "ticket cannot be null");
        if (expectedVersion < 0 || ticket.getVersion() < expectedVersion) {
            return Uni.createFrom().failure(new IllegalArgumentException("Invalid expected ticket version"));
        }
        return blocking(() -> {
            try (Connection connection = dataSource.getConnection()) {
                return save(connection, ticket, expectedVersion);
            } catch (TicketConcurrencyException e) {
                throw e;
            } catch (SQLException e) {
                throw persistenceFailure("update ticket", e);
            }
        });
    }

    /**
     * Updates a ticket using a connection owned by the caller's transaction.
     * The tenant/ID/expected-version predicate remains enforced in PostgreSQL.
     */
    Ticket save(Connection connection, Ticket ticket, int expectedVersion) throws SQLException {
        Objects.requireNonNull(connection, "connection cannot be null");
        Objects.requireNonNull(ticket, "ticket cannot be null");
        if (expectedVersion < 0 || ticket.getVersion() < expectedVersion) {
            throw new IllegalArgumentException("Invalid expected ticket version");
        }
        String sql = """
                UPDATE support_ticket SET requester_kind = ?, requester_participant_id = ?,
                    requester_role = ?, requester_external_reference = ?, ticket_type = ?,
                    priority = ?, status = ?, waiting_reason = ?, assigned_agent_id = ?,
                    assigned_at = ?, resolved_at = ?, closed_at = ?, subject = ?, description = ?,
                    updated_at = ?, version = ?
                WHERE tenant_id = ? AND ticket_id = ? AND version = ?
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int i = bindMutableTicket(statement, ticket, 1);
            statement.setObject(i++, ticket.tenantId().value());
            statement.setObject(i++, ticket.id().value());
            statement.setInt(i, expectedVersion);
            if (statement.executeUpdate() != 1) {
                throw new TicketConcurrencyException(
                        "Ticket changed concurrently or is no longer available in this tenant");
            }
            insertMissingComments(connection, ticket);
            return ticket;
        }
    }

    @Override
    public Uni<Optional<Ticket>> findByTenantAndId(TenantId tenantId, TicketId ticketId) {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(ticketId, "ticketId cannot be null");
        return blocking(() -> {
            try (Connection c = dataSource.getConnection()) {
                return findByTenantAndId(c, tenantId, ticketId);
            } catch (SQLException e) {
                throw persistenceFailure("load ticket", e);
            }
        });
    }

    /**
     * Loads a ticket on the caller-owned transaction connection. The tenant
     * predicate is mandatory; absence is indistinguishable from cross-tenant access.
     */
    Optional<Ticket> findByTenantAndId(Connection connection, TenantId tenantId, TicketId ticketId)
            throws SQLException {
        Objects.requireNonNull(connection, "connection cannot be null");
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(ticketId, "ticketId cannot be null");
        if (connection.getAutoCommit()) {
            throw new SQLException("Ticket lookup requires the caller's transaction connection");
        }
        String sql = "SELECT * FROM support_ticket WHERE tenant_id = ? AND ticket_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, tenantId.value());
            statement.setObject(2, ticketId.value());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(readTicket(connection, rows)) : Optional.empty();
            }
        }
    }

    @Override
    public Uni<List<Ticket>> findByTenantAndRequester(
            TenantId tenantId, Requester requester, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId cannot be null");
        Objects.requireNonNull(requester, "requester cannot be null");
        if (offset < 0 || limit < 1 || limit > 500) {
            return Uni.createFrom().failure(new IllegalArgumentException("Invalid ticket page bounds"));
        }
        return blocking(() -> {
            String predicate = requester instanceof Requester.Party
                    ? "requester_kind = 'PARTY' AND requester_participant_id = ? AND requester_role = ?"
                    : "requester_kind = 'ANONYMOUS' AND requester_external_reference = ?";
            String sql = "SELECT * FROM support_ticket WHERE tenant_id = ? AND " + predicate
                    + " ORDER BY created_at DESC, ticket_id DESC OFFSET ? LIMIT ?";
            try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setObject(1, tenantId.value());
                int pageParameter;
                if (requester instanceof Requester.Party party) {
                    ps.setObject(2, party.participantId().value());
                    ps.setString(3, party.role().name());
                    pageParameter = 4;
                } else {
                    ps.setString(2, ((Requester.Anonymous) requester).externalReference());
                    pageParameter = 3;
                }
                ps.setInt(pageParameter++, offset);
                ps.setInt(pageParameter, limit);
                List<Ticket> tickets = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) tickets.add(readTicket(c, rs));
                }
                return List.copyOf(tickets);
            } catch (SQLException e) {
                throw persistenceFailure("list requester tickets", e);
            }
        });
    }

    private Ticket readTicket(Connection c, ResultSet rs) throws SQLException {
        UUID ticketId = rs.getObject("ticket_id", UUID.class);
        String requesterKind = rs.getString("requester_kind");
        Requester requester = "PARTY".equals(requesterKind)
                ? new Requester.Party(
                        ParticipantId.of(rs.getObject("requester_participant_id", UUID.class)),
                        RequesterRole.valueOf(rs.getString("requester_role")))
                : new Requester.Anonymous(rs.getString("requester_external_reference"));
        UUID assigned = rs.getObject("assigned_agent_id", UUID.class);
        return Ticket.rehydrate(
                TicketId.of(ticketId),
                TenantId.of(rs.getObject("tenant_id", UUID.class)),
                requester,
                TicketType.valueOf(rs.getString("ticket_type")),
                TicketPriority.valueOf(rs.getString("priority")),
                rs.getString("subject"),
                rs.getString("description"),
                TicketStatus.valueOf(rs.getString("status")),
                nullableEnum(rs.getString("waiting_reason"), WaitingReason.class),
                assigned == null ? null : UserId.of(assigned),
                instant(rs, "assigned_at"),
                instant(rs, "resolved_at"),
                instant(rs, "closed_at"),
                readComments(c, rs.getObject("tenant_id", UUID.class), ticketId),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getInt("version"));
    }

    private List<TicketComment> readComments(Connection c, UUID tenantId, UUID ticketId) throws SQLException {
        String sql = """
                SELECT comment_id, author_id, external_author, body, internal, created_at
                FROM support_ticket_comment
                WHERE tenant_id = ? AND ticket_id = ?
                ORDER BY created_at, comment_id
                """;
        List<TicketComment> comments = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, tenantId);
            ps.setObject(2, ticketId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID authorId = rs.getObject("author_id", UUID.class);
                    comments.add(new TicketComment(
                            rs.getObject("comment_id", UUID.class),
                            authorId == null ? null : UserId.of(authorId),
                            rs.getString("external_author"),
                            rs.getString("body"),
                            rs.getBoolean("internal"),
                            rs.getTimestamp("created_at").toInstant()));
                }
            }
        }
        return List.copyOf(comments);
    }

    private void insertMissingComments(Connection c, Ticket ticket) throws SQLException {
        String sql = """
                INSERT INTO support_ticket_comment
                    (comment_id, tenant_id, ticket_id, author_id, external_author, body, internal, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (comment_id) DO NOTHING
                """;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (TicketComment comment : ticket.comments()) {
                ps.setObject(1, comment.commentId());
                ps.setObject(2, ticket.tenantId().value());
                ps.setObject(3, ticket.id().value());
                if (comment.authorId() == null) ps.setNull(4, Types.OTHER);
                else ps.setObject(4, comment.authorId().value());
                ps.setString(5, comment.externalAuthor());
                ps.setString(6, comment.body());
                ps.setBoolean(7, comment.internal());
                ps.setTimestamp(8, Timestamp.from(comment.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void bindTicket(PreparedStatement ps, Ticket ticket, int start) throws SQLException {
        int i = start;
        ps.setObject(i++, ticket.id().value());
        ps.setObject(i++, ticket.tenantId().value());
        if (ticket.requester() instanceof Requester.Party party) {
            ps.setString(i++, "PARTY");
            ps.setObject(i++, party.participantId().value());
            ps.setString(i++, party.role().name());
            ps.setNull(i++, Types.VARCHAR);
        } else {
            ps.setString(i++, "ANONYMOUS");
            ps.setNull(i++, Types.OTHER);
            ps.setNull(i++, Types.VARCHAR);
            ps.setString(i++, ((Requester.Anonymous) ticket.requester()).externalReference());
        }
        ps.setString(i++, ticket.type().name());
        ps.setString(i++, ticket.priority().name());
        ps.setString(i++, ticket.status().name());
        ps.setString(i++, ticket.waitingReason() == null ? null : ticket.waitingReason().name());
        ps.setObject(i++, ticket.assignedAgentId() == null ? null : ticket.assignedAgentId().value());
        setInstant(ps, i++, ticket.assignedAt());
        setInstant(ps, i++, ticket.resolvedAt());
        setInstant(ps, i++, ticket.closedAt());
        ps.setString(i++, ticket.subject());
        ps.setString(i++, ticket.description());
        setInstant(ps, i++, ticket.createdAt());
        setInstant(ps, i++, ticket.updatedAt());
        ps.setInt(i, ticket.getVersion());
    }

    private int bindMutableTicket(PreparedStatement ps, Ticket ticket, int i) throws SQLException {
        if (ticket.requester() instanceof Requester.Party party) {
            ps.setString(i++, "PARTY");
            ps.setObject(i++, party.participantId().value());
            ps.setString(i++, party.role().name());
            ps.setNull(i++, Types.VARCHAR);
        } else {
            ps.setString(i++, "ANONYMOUS");
            ps.setNull(i++, Types.OTHER);
            ps.setNull(i++, Types.VARCHAR);
            ps.setString(i++, ((Requester.Anonymous) ticket.requester()).externalReference());
        }
        ps.setString(i++, ticket.type().name());
        ps.setString(i++, ticket.priority().name());
        ps.setString(i++, ticket.status().name());
        ps.setString(i++, ticket.waitingReason() == null ? null : ticket.waitingReason().name());
        ps.setObject(i++, ticket.assignedAgentId() == null ? null : ticket.assignedAgentId().value());
        setInstant(ps, i++, ticket.assignedAt());
        setInstant(ps, i++, ticket.resolvedAt());
        setInstant(ps, i++, ticket.closedAt());
        ps.setString(i++, ticket.subject());
        ps.setString(i++, ticket.description());
        setInstant(ps, i++, ticket.updatedAt());
        ps.setInt(i++, ticket.getVersion());
        return i;
    }

    private static void setInstant(PreparedStatement ps, int index, java.time.Instant value) throws SQLException {
        if (value == null) ps.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE);
        else ps.setTimestamp(index, Timestamp.from(value));
    }

    private static java.time.Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static <E extends Enum<E>> E nullableEnum(String value, Class<E> type) {
        return value == null ? null : Enum.valueOf(type, value);
    }

    private static RuntimeException persistenceFailure(String operation, SQLException cause) {
        return new IllegalStateException("Could not " + operation, cause);
    }

    private static <T> Uni<T> blocking(java.util.concurrent.Callable<T> work) {
        return Uni.createFrom().item(() -> {
            try { return work.call(); }
            catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException(e); }
        }).runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
    }
}
