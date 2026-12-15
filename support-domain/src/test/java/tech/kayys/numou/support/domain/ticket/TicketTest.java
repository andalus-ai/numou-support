package tech.kayys.numou.support.domain.ticket;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.ecosystem.domain.identifier.ParticipantId;
import tech.kayys.numou.foundation.domain.exception.InvalidStateException;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.identity.domain.user.UserId;
import tech.kayys.numou.support.domain.ticket.event.TicketCreated;
import tech.kayys.numou.support.domain.ticket.event.TicketStatusChanged;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TicketTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(60);
    private static final Instant EARLIER = NOW.minusSeconds(60);

    @Test
    void createRaisesEventAndKeepsRequesterAsParticipantReference() {
        Requester requester = new Requester.Party(ParticipantId.generate(), RequesterRole.CUSTOMER);
        Ticket ticket = Ticket.create(TicketId.generate(), TenantId.generate(), requester,
                TicketType.QUESTION, TicketPriority.NORMAL, "  Help  ", "  Need help  ", NOW);

        assertEquals(TicketStatus.NEW, ticket.status());
        assertEquals("Help", ticket.subject());
        assertEquals(requester, ticket.requester());
        assertInstanceOf(TicketCreated.class, ticket.getDomainEvents().getFirst());
    }

    @Test
    void waitingRequiresAReasonAndLegalStatusTransitionsAreEnforced() {
        Ticket ticket = newTicket();
        assertThrows(IllegalArgumentException.class,
                () -> ticket.changeStatus(TicketStatus.WAITING, null, NOW));
        assertThrows(InvalidStateException.class,
                () -> ticket.changeStatus(TicketStatus.RESOLVED, null, NOW));

        ticket.changeStatus(TicketStatus.OPEN, null, NOW);
        ticket.changeStatus(TicketStatus.WAITING, WaitingReason.CUSTOMER, NOW);
        assertEquals(WaitingReason.CUSTOMER, ticket.waitingReason());
        assertEquals(TicketStatus.WAITING,
                ((TicketStatusChanged) ticket.getDomainEvents().getLast()).newStatus());
    }

    @Test
    void resolvedTicketCanReopenButClosedTicketCannotChange() {
        Ticket ticket = newTicket();
        ticket.changeStatus(TicketStatus.OPEN, null, NOW);
        ticket.changeStatus(TicketStatus.RESOLVED, null, NOW);
        ticket.changeStatus(TicketStatus.REOPENED, null, NOW);
        assertEquals(TicketStatus.REOPENED, ticket.status());

        ticket.changeStatus(TicketStatus.OPEN, null, NOW);
        ticket.changeStatus(TicketStatus.CLOSED, null, NOW);
        assertThrows(InvalidStateException.class, () -> ticket.assign(UserId.newId(), NOW));
    }

    @Test
    void customerVisibleCommentsExcludeInternalAgentNotes() {
        Ticket ticket = newTicket();
        UserId agent = UserId.newId();
        TicketComment publicReply = new TicketComment(
                UUID.randomUUID(), agent, "We are looking into this.", false, NOW);
        TicketComment internalNote = new TicketComment(
                UUID.randomUUID(), agent, "Escalate to the fraud team.", true, NOW);

        ticket.addComment(publicReply, NOW);
        ticket.addComment(internalNote, NOW);

        assertEquals(2, ticket.comments().size());
        assertEquals(java.util.List.of(publicReply), ticket.customerVisibleComments());
    }

    @Test
    void nullCommentTimestampDoesNotMutateAggregateOrRaiseEvent() {
        Ticket ticket = newTicket();
        TicketComment comment = new TicketComment(
                UUID.randomUUID(), UserId.newId(), "Reply", false, NOW);
        int originalEventCount = ticket.getDomainEvents().size();

        assertThrows(NullPointerException.class, () -> ticket.addComment(comment, null));

        assertEquals(0, ticket.comments().size());
        assertEquals(originalEventCount, ticket.getDomainEvents().size());
    }

    @Test
    void aggregateAndStatusEventTimestampsNeverMoveBackwards() {
        Ticket ticket = newTicket();
        ticket.changeStatus(TicketStatus.OPEN, null, LATER);
        int eventCount = ticket.getDomainEvents().size();

        ticket.changeStatus(TicketStatus.WAITING, WaitingReason.CUSTOMER, EARLIER);

        assertEquals(LATER, ticket.getUpdatedAt());
        TicketStatusChanged event = (TicketStatusChanged) ticket.getDomainEvents().getLast();
        assertEquals(LATER, event.occurredAt());
        assertEquals(eventCount + 1, ticket.getDomainEvents().size());
    }

    @Test
    void assignmentAndCommentTimestampsUseMonotonicAggregateTime() {
        Ticket ticket = newTicket();
        ticket.changeStatus(TicketStatus.OPEN, null, LATER);
        UserId agent = UserId.newId();

        ticket.assign(agent, EARLIER);
        assertEquals(LATER, ticket.assignedAt());
        assertEquals(LATER, ticket.getUpdatedAt());

        TicketComment staleComment = new TicketComment(
                UUID.randomUUID(), agent, "A delayed reply", false, EARLIER);
        ticket.addComment(staleComment, EARLIER);

        TicketComment stored = ticket.comments().getFirst();
        assertEquals(LATER, stored.createdAt());
        assertEquals(LATER, ticket.getUpdatedAt());
    }

    @Test
    void sameStatusIsAnIdempotentNoOp() {
        Ticket ticket = newTicket();
        int eventCount = ticket.getDomainEvents().size();

        ticket.changeStatus(TicketStatus.NEW, null, LATER);

        assertEquals(TicketStatus.NEW, ticket.status());
        assertEquals(NOW, ticket.getUpdatedAt());
        assertEquals(eventCount, ticket.getDomainEvents().size());
    }

    @Test
    void rehydrateRestoresPersistedStateWithoutRaisingFreshEvents() {
        Ticket original = newTicket();
        UserId agent = UserId.newId();
        original.changeStatus(TicketStatus.OPEN, null, LATER);
        original.assign(agent, LATER);
        original.addComment(new TicketComment(
                UUID.randomUUID(), agent, "Persisted reply", false, LATER), LATER);
        original.pullDomainEvents();

        Ticket restored = Ticket.rehydrate(
                original.id(), original.tenantId(), original.requester(), original.type(),
                original.priority(), original.subject(), original.description(), original.status(),
                original.waitingReason(), original.assignedAgentId(), original.assignedAt(),
                original.resolvedAt(), original.closedAt(), original.comments(),
                original.getCreatedAt(), original.getUpdatedAt(), original.getVersion());

        assertEquals(original.id(), restored.id());
        assertEquals(original.tenantId(), restored.tenantId());
        assertEquals(original.status(), restored.status());
        assertEquals(original.assignedAgentId(), restored.assignedAgentId());
        assertEquals(original.comments(), restored.comments());
        assertEquals(original.getVersion(), restored.getVersion());
        assertEquals(original.getUpdatedAt(), restored.getUpdatedAt());
        assertEquals(java.util.List.of(), restored.pullDomainEvents());
    }

    private Ticket newTicket() {
        return Ticket.create(TicketId.generate(), TenantId.generate(),
                new Requester.Anonymous("email:customer@example.test"),
                TicketType.QUESTION, TicketPriority.NORMAL, "Question", "Details", NOW);
    }
}
