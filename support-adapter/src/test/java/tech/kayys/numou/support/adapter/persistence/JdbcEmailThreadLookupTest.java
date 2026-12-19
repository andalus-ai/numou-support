package tech.kayys.numou.support.adapter.persistence;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.support.application.email.EmailRoute;
import tech.kayys.numou.support.domain.ticket.Requester;
import tech.kayys.numou.support.domain.ticket.Ticket;
import tech.kayys.numou.support.domain.ticket.TicketId;
import tech.kayys.numou.support.domain.ticket.TicketPriority;
import tech.kayys.numou.support.domain.ticket.TicketType;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@QuarkusTestResource(SupportPostgresTestResource.class)
class JdbcEmailThreadLookupTest {
    @Inject DataSource dataSource;
    @Inject SupportJdbcTransaction transaction;
    @Inject JdbcTicketRepository tickets;
    @Inject JdbcSupportEventPublisher outbox;
    @Inject JdbcEmailThreadLookup lookup;

    @Test
    void resolvesNewestReferenceOnlyInsideTheResolvedTenant() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID otherTenant = UUID.randomUUID();
        Ticket first = ticket(tenant, "first");
        Ticket second = ticket(tenant, "second");
        Ticket other = ticket(otherTenant, "other");

        persist(first, new EmailRoute(TenantId.of(tenant), "general"), "<first@example.test>");
        persist(second, new EmailRoute(TenantId.of(tenant), "general"), "<second@example.test>");
        persist(other, new EmailRoute(TenantId.of(otherTenant), "general"), "<first@example.test>");

        Optional<TicketId> resolved = lookup.findTicket(
                new EmailRoute(TenantId.of(tenant), "general"),
                List.of("<first@example.test>", "<second@example.test>"), null)
                .toCompletableFuture().join();
        assertEquals(Optional.of(second.id()), resolved);

        Optional<TicketId> isolated = lookup.findTicket(
                new EmailRoute(TenantId.of(otherTenant), "general"),
                List.of("<second@example.test>"), null)
                .toCompletableFuture().join();
        assertTrue(isolated.isEmpty());
    }

    @Test
    void sameMessageIdCannotBeReboundToAnotherTicketWithinTenant() throws Exception {
        UUID tenant = UUID.randomUUID();
        EmailRoute route = new EmailRoute(TenantId.of(tenant), "general");
        Ticket first = ticket(tenant, "first");
        Ticket second = ticket(tenant, "second");
        persist(first, route, "<same@example.test>");
        persist(second, route, null);

        assertThrows(RuntimeException.class, () -> transaction.execute(connection -> {
            lookup.recordMessage(connection, route, "same@example.test", second.id());
            return null;
        }).await().indefinitely());
    }

    @Test
    void rejectsUnverifiedExplicitTicketTokens() {
        assertThrows(RuntimeException.class, () -> lookup.findTicket(
                new EmailRoute(TenantId.generate(), "general"), List.of(), "ticket=anything")
                .toCompletableFuture().join());
    }

    private Ticket ticket(UUID tenant, String subject) {
        Instant now = Instant.now();
        return Ticket.create(TicketId.generate(), TenantId.of(tenant),
                new Requester.Anonymous(subject + "@example.test"), TicketType.QUESTION,
                TicketPriority.NORMAL, subject, "Email correlation test", now);
    }

    private void persist(Ticket ticket, EmailRoute route, String messageId) throws Exception {
        transaction.execute(connection -> {
            tickets.saveNew(connection, ticket);
            outbox.appendWithinTransaction(connection, ticket.pullDomainEvents());
            if (messageId != null) lookup.recordMessage(connection, route, messageId, ticket.id());
            return null;
        }).await().indefinitely();
    }
}
