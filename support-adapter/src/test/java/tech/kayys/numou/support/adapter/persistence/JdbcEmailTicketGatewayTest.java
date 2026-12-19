package tech.kayys.numou.support.adapter.persistence;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.support.application.email.EmailAddress;
import tech.kayys.numou.support.application.email.EmailProcessingResult;
import tech.kayys.numou.support.application.email.EmailRoute;
import tech.kayys.numou.support.application.email.InboundEmail;
import tech.kayys.numou.support.application.email.InboxClaim;
import org.junit.jupiter.api.BeforeEach;
import java.sql.Statement;
import tech.kayys.numou.support.domain.ticket.Requester;
import tech.kayys.numou.support.domain.ticket.TicketId;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@QuarkusTestResource(SupportPostgresTestResource.class)
class JdbcEmailTicketGatewayTest {
    @Inject JdbcEmailTicketGateway gateway;
    @Inject JdbcTicketRepository tickets;
    @Inject DataSource dataSource;

    @BeforeEach
    void ensureSharedInboxTable() throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS platform_inbox (entry_id UUID PRIMARY KEY, event_id TEXT NOT NULL UNIQUE, event_type TEXT NOT NULL, received_at TIMESTAMPTZ NOT NULL, handled BOOLEAN NOT NULL DEFAULT FALSE, processing_token UUID, locked_until TIMESTAMPTZ)");
        }
    }

    @Test
    void createsTicketAndPersistsInboundMessageCorrelation() {
        UUID tenant = UUID.randomUUID();
        EmailRoute route = new EmailRoute(TenantId.of(tenant), "general");
        InboundEmail email = email("create-1", "Need assistance");
        EmailProcessingResult result = create(route, new Requester.Anonymous(email.from().value()), email)
                ;

        assertEquals(EmailProcessingResult.Outcome.TICKET_CREATED, result.outcome());
        assertTrue(tickets.findByTenantAndId(route.tenantId(), result.ticketId()).await().indefinitely().isPresent());
        assertTrue(inboxHandled(route, email));
    }

    @Test
    void publicReplyIsAttributedToExternalSenderAndNeverInternal() {
        UUID tenant = UUID.randomUUID();
        EmailRoute route = new EmailRoute(TenantId.of(tenant), "general");
        InboundEmail first = email("create-2", "Initial issue");
        TicketId ticketId = create(route, new Requester.Anonymous(first.from().value()), first)
                .ticketId();

        InboundEmail reply = email("reply-2", "Additional details");
        EmailProcessingResult result = reply(route, ticketId, reply)
                ;

        assertEquals(EmailProcessingResult.Outcome.PUBLIC_REPLY_ADDED, result.outcome());
        var ticket = tickets.findByTenantAndId(route.tenantId(), ticketId).await().indefinitely().orElseThrow();
        var comment = ticket.comments().getFirst();
        assertTrue(comment.externallyAuthored());
        assertEquals(reply.from().value(), comment.externalAuthor());
        assertNull(comment.authorId());
        assertFalse(comment.internal());
        assertTrue(inboxHandled(route, reply));
    }

    @Test
    void replyCannotReadOrMutateTicketFromAnotherTenant() {
        UUID owner = UUID.randomUUID();
        UUID attacker = UUID.randomUUID();
        EmailRoute ownerRoute = new EmailRoute(TenantId.of(owner), "general");
        InboundEmail first = email("create-3", "Private issue");
        TicketId ticketId = create(ownerRoute, new Requester.Anonymous(first.from().value()), first)
                .ticketId();

        EmailRoute otherRoute = new EmailRoute(TenantId.of(attacker), "general");
        assertThrows(RuntimeException.class, () -> reply(otherRoute, ticketId, email("reply-3", "Cross tenant attempt"))
                );
        var original = tickets.findByTenantAndId(ownerRoute.tenantId(), ticketId).await().indefinitely().orElseThrow();
        assertTrue(original.comments().isEmpty());
    }


    @Test
    void staleInboxClaimRollsBackTicketAndOutbox() {
        UUID tenant = UUID.randomUUID();
        EmailRoute route = new EmailRoute(TenantId.of(tenant), "general");
        InboundEmail email = email("stale-claim", "Must not persist");
        InboxClaim claim = seedClaim(route, email);
        InboxClaim stale = new InboxClaim(claim.eventId(), UUID.randomUUID());
        assertThrows(RuntimeException.class, () -> gateway.createFromEmail(
                route, new Requester.Anonymous(email.from().value()), email, stale).toCompletableFuture().join());
        assertFalse(inboxHandled(route, email));
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT count(*) FROM support_email_thread_reference WHERE tenant_id = ? AND normalized_message_id = 'stale-claim'")) {
            statement.setObject(1, tenant);
            try (ResultSet rows = statement.executeQuery()) { rows.next(); assertEquals(0, rows.getInt(1)); }
        } catch (Exception failure) { throw new AssertionError(failure); }
    }

    private boolean inboxHandled(EmailRoute route, InboundEmail email) {
        String normalized = email.messageId().trim();
        if (normalized.startsWith("<") && normalized.endsWith(">")) normalized = normalized.substring(1, normalized.length() - 1).trim();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT handled FROM platform_inbox WHERE event_id = ?")) {
            statement.setString(1, route.tenantId().value() + ":" + normalized);
            try (ResultSet rows = statement.executeQuery()) { return rows.next() && rows.getBoolean(1); }
        } catch (Exception failure) { throw new AssertionError(failure); }
    }
    private EmailProcessingResult create(EmailRoute route, Requester requester, InboundEmail email) {
        return gateway.createFromEmail(route, requester, email, seedClaim(route, email)).toCompletableFuture().join();
    }

    private EmailProcessingResult reply(EmailRoute route, TicketId ticketId, InboundEmail email) {
        return gateway.addPublicReply(route, ticketId, email, seedClaim(route, email)).toCompletableFuture().join();
    }

    private InboxClaim seedClaim(EmailRoute route, InboundEmail email) {
        String normalized = email.messageId().trim();
        if (normalized.startsWith("<") && normalized.endsWith(">")) normalized = normalized.substring(1, normalized.length() - 1).trim();
        String eventId = route.tenantId().value() + ":" + normalized;
        UUID token = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO platform_inbox (entry_id, event_id, event_type, received_at, handled, processing_token, locked_until) VALUES (?, ?, 'support.email-received', ?, false, ?, ?)")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, eventId);
            statement.setObject(3, java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC));
            statement.setObject(4, token);
            statement.setObject(5, java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(5));
            statement.executeUpdate();
        } catch (Exception failure) { throw new AssertionError("Could not seed shared inbox claim", failure); }
        return new InboxClaim(eventId, token);
    }
    private static InboundEmail email(String messageId, String body) {
        return new InboundEmail(messageId, new EmailAddress("external@example.net"),
                List.of(new EmailAddress("help@example.com")), List.of(),
                "Support request", body, Instant.parse("2026-12-20T00:00:00Z"), Map.of());
    }
}
