package tech.kayys.numou.support.adapter.persistence;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import tech.kayys.numou.ecosystem.domain.identifier.ParticipantId;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.identity.domain.user.UserId;
import tech.kayys.numou.support.application.port.TicketConcurrencyException;
import tech.kayys.numou.support.domain.ticket.*;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class JdbcTicketRepositoryPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource dataSource;
    private JdbcTicketRepository repository;

    @BeforeAll
    static void migrateSchema() {
        PGSimpleDataSource postgres = new PGSimpleDataSource();
        postgres.setURL(POSTGRES.getJdbcUrl());
        postgres.setUser(POSTGRES.getUsername());
        postgres.setPassword(POSTGRES.getPassword());
        dataSource = postgres;
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    @BeforeEach
    void setUp() throws Exception {
        repository = new JdbcTicketRepository(dataSource);
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE support_outbox_event, support_ticket_comment, support_ticket CASCADE");
        }
    }

    @Test
    void lookupNeverReturnsTicketFromAnotherTenant() {
        TenantId owner = TenantId.generate();
        Ticket ticket = newTicket(owner, requester());
        repository.saveNew(ticket).await().indefinitely();

        assertTrue(repository.findByTenantAndId(TenantId.generate(), ticket.id())
                .await().indefinitely().isEmpty());
        assertTrue(repository.findByTenantAndId(owner, ticket.id())
                .await().indefinitely().isPresent());
    }

    @Test
    void staleAggregateVersionCannotOverwriteNewerTicketState() {
        TenantId tenant = TenantId.generate();
        Ticket ticket = newTicket(tenant, requester());
        repository.saveNew(ticket).await().indefinitely();

        Ticket firstRead = repository.findByTenantAndId(tenant, ticket.id()).await().indefinitely().orElseThrow();
        Ticket staleRead = repository.findByTenantAndId(tenant, ticket.id()).await().indefinitely().orElseThrow();

        firstRead.changePriority(TicketPriority.HIGH, Instant.parse("2026-01-01T00:01:00Z"));
        repository.save(firstRead, 0).await().indefinitely();

        staleRead.changePriority(TicketPriority.CRITICAL, Instant.parse("2026-01-01T00:02:00Z"));
        assertThrows(TicketConcurrencyException.class,
                () -> repository.save(staleRead, 0).await().indefinitely());

        Ticket persisted = repository.findByTenantAndId(tenant, ticket.id()).await().indefinitely().orElseThrow();
        assertEquals(TicketPriority.HIGH, persisted.priority());
        assertEquals(1, persisted.getVersion());
    }

    @Test
    void ticketCommentsAndAggregateVersionSurviveRehydration() {
        TenantId tenant = TenantId.generate();
        Ticket ticket = newTicket(tenant, requester());
        repository.saveNew(ticket).await().indefinitely();

        Ticket loaded = repository.findByTenantAndId(tenant, ticket.id()).await().indefinitely().orElseThrow();
        loaded.addComment(new TicketComment(
                java.util.UUID.randomUUID(), UserId.newId(), "A customer-visible reply", false,
                Instant.parse("2026-01-01T00:01:00Z")), Instant.parse("2026-01-01T00:01:00Z"));
        repository.save(loaded, 0).await().indefinitely();

        Ticket restored = repository.findByTenantAndId(tenant, ticket.id()).await().indefinitely().orElseThrow();
        assertEquals(1, restored.getVersion());
        assertEquals(1, restored.comments().size());
        assertEquals("A customer-visible reply", restored.customerVisibleComments().getFirst().body());
        assertTrue(restored.pullDomainEvents().isEmpty());
    }

    @Test
    void requesterListingIsTenantAndRequesterScoped() {
        TenantId tenant = TenantId.generate();
        Requester.Party party = requester();
        repository.saveNew(newTicket(tenant, party)).await().indefinitely();
        repository.saveNew(newTicket(tenant, requester())).await().indefinitely();
        repository.saveNew(newTicket(TenantId.generate(), party)).await().indefinitely();

        List<Ticket> result = repository.findByTenantAndRequester(tenant, party, 0, 10)
                .await().indefinitely();
        assertEquals(1, result.size());
        assertEquals(party, result.getFirst().requester());
    }

    @Test
    void domainEventsAreAppendedWithThePersistedTenantAndStableEventId() throws Exception {
        TenantId tenant = TenantId.generate();
        Ticket ticket = newTicket(tenant, requester());
        repository.saveNew(ticket).await().indefinitely();

        var publisher = new JdbcSupportEventPublisher(
                dataSource, new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());
        var events = ticket.pullDomainEvents();
        publisher.publish(events).await().indefinitely();
        publisher.publish(events).await().indefinitely();

        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement(
                     "SELECT tenant_id, aggregate_id, event_type FROM support_outbox_event WHERE event_id = ?")) {
            statement.setObject(1, events.getFirst().eventId());
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(tenant.value(), rows.getObject("tenant_id", java.util.UUID.class));
                assertEquals(ticket.id().value(), rows.getObject("aggregate_id", java.util.UUID.class));
                assertEquals("support.ticket-created", rows.getString("event_type"));
                assertFalse(rows.next(), "the same event id must be appended only once");
            }
        }
    }

    private static Requester.Party requester() {
        return new Requester.Party(ParticipantId.generate(), RequesterRole.CUSTOMER);
    }

    private static Ticket newTicket(TenantId tenantId, Requester requester) {
        return Ticket.create(TicketId.generate(), tenantId, requester, TicketType.QUESTION,
                TicketPriority.NORMAL, "Support request", "Please help", Instant.parse("2026-01-01T00:00:00Z"));
    }
}
