package tech.kayys.numou.support.adapter.persistence;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import tech.kayys.numou.reliability.spi.port.JdbcInboxCompletionPort;
import tech.kayys.numou.support.application.email.EmailProcessingResult;
import tech.kayys.numou.support.application.email.EmailRoute;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.TicketGateway;
import tech.kayys.numou.support.application.email.InboxClaim;
import tech.kayys.numou.support.application.email.InboundEmail;
import tech.kayys.numou.support.domain.ticket.Requester;
import tech.kayys.numou.support.domain.ticket.Ticket;
import tech.kayys.numou.support.domain.ticket.TicketComment;
import tech.kayys.numou.support.domain.ticket.TicketId;
import tech.kayys.numou.support.domain.ticket.TicketPriority;
import tech.kayys.numou.support.domain.ticket.TicketType;

import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletionStage;

/**
 * JDBC email gateway. Ticket, comment, thread reference, outbox, and shared
 * inbox completion are committed or rolled back on one JTA-enlisted connection.
 */
@ApplicationScoped
public class JdbcEmailTicketGateway implements TicketGateway {
    private final SupportJdbcTransaction transaction;
    private final JdbcTicketRepository tickets;
    private final JdbcSupportEventPublisher outbox;
    private final JdbcEmailThreadLookup threads;
    private final Instance<JdbcInboxCompletionPort> completionProvider;

    @Inject
    public JdbcEmailTicketGateway(SupportJdbcTransaction transaction, JdbcTicketRepository tickets,
                                  JdbcSupportEventPublisher outbox, JdbcEmailThreadLookup threads,
                                  Instance<JdbcInboxCompletionPort> completionProvider) {
        this.transaction = Objects.requireNonNull(transaction, "transaction cannot be null");
        this.tickets = Objects.requireNonNull(tickets, "tickets cannot be null");
        this.outbox = Objects.requireNonNull(outbox, "outbox cannot be null");
        this.threads = Objects.requireNonNull(threads, "threads cannot be null");
        this.completionProvider = Objects.requireNonNull(completionProvider, "completionProvider cannot be null");
    }

    @Override
    public CompletionStage<EmailProcessingResult> createFromEmail(
            EmailRoute route, Requester requester, InboundEmail email) {
        throw new IllegalStateException("Email ticket creation requires a verified shared inbox claim");
    }

    @Override
    public CompletionStage<EmailProcessingResult> addPublicReply(
            EmailRoute route, TicketId ticketId, InboundEmail email) {
        throw new IllegalStateException("Email reply requires a verified shared inbox claim");
    }

    @Override
    public CompletionStage<EmailProcessingResult> createFromEmail(
            EmailRoute route, Requester requester, InboundEmail email, InboxClaim claim) {
        Objects.requireNonNull(route, "route cannot be null");
        Objects.requireNonNull(requester, "requester cannot be null");
        Objects.requireNonNull(email, "email cannot be null");
        Objects.requireNonNull(claim, "shared inbox claim cannot be null");
        rejectSupportOrigin(email);
        if (email.to().size() != 1) {
            throw new IllegalArgumentException("Email ticket creation requires exactly one routed recipient");
        }
        TicketId ticketId = TicketId.generate();
        Instant occurredAt = email.receivedAt();
        Ticket ticket = Ticket.create(ticketId, route.tenantId(), requester, TicketType.QUESTION,
                TicketPriority.NORMAL, email.subject(), email.body(), occurredAt);

        return transaction.execute(connection -> {
            tickets.saveNew(connection, ticket);
            outbox.appendWithinTransaction(connection, ticket.pullDomainEvents());
            threads.recordMessage(connection, route, email.messageId(), ticketId);
            completeInbox(connection, claim);
            return new EmailProcessingResult(ticketId, EmailProcessingResult.Outcome.TICKET_CREATED);
        }).subscribeAsCompletionStage();
    }

    @Override
    public CompletionStage<EmailProcessingResult> addPublicReply(
            EmailRoute route, TicketId ticketId, InboundEmail email, InboxClaim claim) {
        Objects.requireNonNull(route, "route cannot be null");
        Objects.requireNonNull(ticketId, "ticketId cannot be null");
        Objects.requireNonNull(email, "email cannot be null");
        Objects.requireNonNull(claim, "shared inbox claim cannot be null");
        rejectSupportOrigin(email);
        if (email.to().size() != 1) {
            throw new IllegalArgumentException("Email reply requires exactly one routed recipient");
        }

        return transaction.execute(connection -> {
            Ticket ticket = tickets.findByTenantAndId(connection, route.tenantId(), ticketId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Ticket is unavailable in the resolved tenant"));
            int expectedVersion = ticket.getVersion();
            ticket.addComment(TicketComment.fromExternal(
                    java.util.UUID.randomUUID(), email.from().value(), email.body(), false, email.receivedAt()),
                    email.receivedAt());
            tickets.save(connection, ticket, expectedVersion);
            outbox.appendWithinTransaction(connection, ticket.pullDomainEvents());
            threads.recordMessage(connection, route, email.messageId(), ticketId);
            completeInbox(connection, claim);
            return new EmailProcessingResult(ticketId, EmailProcessingResult.Outcome.PUBLIC_REPLY_ADDED);
        }).subscribeAsCompletionStage();
    }

    private void completeInbox(java.sql.Connection connection, InboxClaim claim) throws java.sql.SQLException {
        if (!completionProvider.isResolvable()) {
            throw new IllegalStateException(
                    "Shared JdbcInboxCompletionPort is not configured; email intake must remain disabled");
        }
        boolean completed = new SupportInboxCompletion(completionProvider.get())
                .markHandled(connection, claim.eventId(), claim.claimToken());
        if (!completed) {
            throw new IllegalStateException("Shared inbox claim was lost or already completed; transaction rolled back");
        }
    }

    private static void rejectSupportOrigin(InboundEmail email) {
        if (email.isSupportOutboundMessage()) {
            throw new IllegalArgumentException("Support-originated email cannot be ingested");
        }
    }
}
