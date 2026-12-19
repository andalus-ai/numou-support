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

    @Test
    void createsTicketAndPersistsInboundMessageCorrelation() {
        UUID tenant = UUID.randomUUID();
        EmailRoute route = new EmailRoute(TenantId.of(tenant), "general");
        InboundEmail email = email("create-1", "Need assistance");
        EmailProcessingResult result = gateway.createFromEmail(
                route, new Requester.Anonymous(email.from().value()), email)
                .toCompletableFuture().join();

        assertEquals(EmailProcessingResult.Outcome.TICKET_CREATED, result.outcome());
        assertTrue(tickets.findByTenantAndId(route.tenantId(), result.ticketId()).await().indefinitely().isPresent());
    }

    @Test
    void publicReplyIsAttributedToExternalSenderAndNeverInternal() {
        UUID tenant = UUID.randomUUID();
        EmailRoute route = new EmailRoute(TenantId.of(tenant), "general");
        InboundEmail first = email("create-2", "Initial issue");
        TicketId ticketId = gateway.createFromEmail(
                route, new Requester.Anonymous(first.from().value()), first)
                .toCompletableFuture().join().ticketId();

        InboundEmail reply = email("reply-2", "Additional details");
        EmailProcessingResult result = gateway.addPublicReply(route, ticketId, reply)
                .toCompletableFuture().join();

        assertEquals(EmailProcessingResult.Outcome.PUBLIC_REPLY_ADDED, result.outcome());
        var ticket = tickets.findByTenantAndId(route.tenantId(), ticketId).await().indefinitely().orElseThrow();
        var comment = ticket.comments().getFirst();
        assertTrue(comment.externallyAuthored());
        assertEquals(reply.from().value(), comment.externalAuthor());
        assertNull(comment.authorId());
        assertFalse(comment.internal());
    }

    @Test
    void replyCannotReadOrMutateTicketFromAnotherTenant() {
        UUID owner = UUID.randomUUID();
        UUID attacker = UUID.randomUUID();
        EmailRoute ownerRoute = new EmailRoute(TenantId.of(owner), "general");
        InboundEmail first = email("create-3", "Private issue");
        TicketId ticketId = gateway.createFromEmail(
                ownerRoute, new Requester.Anonymous(first.from().value()), first)
                .toCompletableFuture().join().ticketId();

        EmailRoute otherRoute = new EmailRoute(TenantId.of(attacker), "general");
        assertThrows(RuntimeException.class, () -> gateway.addPublicReply(
                otherRoute, ticketId, email("reply-3", "Cross tenant attempt"))
                .toCompletableFuture().join());
        var original = tickets.findByTenantAndId(ownerRoute.tenantId(), ticketId).await().indefinitely().orElseThrow();
        assertTrue(original.comments().isEmpty());
    }


    @Test
    void messageIdCollisionRollsBackPublicReplyAndOutboxMutation() {
        UUID tenant = UUID.randomUUID();
        EmailRoute route = new EmailRoute(TenantId.of(tenant), "general");
        InboundEmail first = email("same-message-id", "Initial issue");
        TicketId ticketId = gateway.createFromEmail(
                route, new Requester.Anonymous(first.from().value()), first)
                .toCompletableFuture().join().ticketId();

        assertThrows(RuntimeException.class, () -> gateway.addPublicReply(
                route, ticketId, email("same-message-id", "This reply must roll back"))
                .toCompletableFuture().join());

        var unchanged = tickets.findByTenantAndId(route.tenantId(), ticketId).await().indefinitely().orElseThrow();
        assertTrue(unchanged.comments().isEmpty());
        assertEquals(0, unchanged.getVersion());
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT count(*) FROM support_outbox_event
                     WHERE tenant_id = ? AND aggregate_id = ? AND event_type = 'support.ticket-comment-added'
                     """)) {
            statement.setObject(1, tenant);
            statement.setObject(2, ticketId.value());
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(0, rows.getLong(1));
            }
        } catch (Exception failure) {
            throw new AssertionError("Could not verify outbox rollback", failure);
        }
    }

    private static InboundEmail email(String messageId, String body) {
        return new InboundEmail(messageId, new EmailAddress("external@example.net"),
                List.of(new EmailAddress("help@example.com")), List.of(),
                "Support request", body, Instant.parse("2026-12-20T00:00:00Z"), Map.of());
    }
}
