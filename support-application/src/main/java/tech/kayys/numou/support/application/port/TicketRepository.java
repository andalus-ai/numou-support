package tech.kayys.numou.support.application.port;

import io.smallrye.mutiny.Uni;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.support.domain.ticket.Requester;
import tech.kayys.numou.support.domain.ticket.Ticket;
import tech.kayys.numou.support.domain.ticket.TicketId;

import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for support tickets.
 *
 * Every lookup and update is tenant-scoped. Implementations must enforce the
 * tenant predicate in the database query, not load by ID and filter in memory.
 */
public interface TicketRepository {

    /** Inserts a new ticket; duplicate IDs must fail rather than overwrite. */
    Uni<Ticket> saveNew(Ticket ticket);

    /**
     * Atomically updates a ticket only when tenant, ID and persisted version match.
     * Implementations must perform a conditional update equivalent to
     * {@code WHERE tenant_id = ? AND id = ? AND version = ?}; a stale version
     * must fail with {@link TicketConcurrencyException}.
     *
     * @param ticket updated aggregate, including its incremented current version
     * @param expectedVersion version read before applying this command
     */
    Uni<Ticket> save(Ticket ticket, int expectedVersion);

    Uni<Optional<Ticket>> findByTenantAndId(TenantId tenantId, TicketId ticketId);

    Uni<List<Ticket>> findByTenantAndRequester(TenantId tenantId, Requester requester, int offset, int limit);
}
