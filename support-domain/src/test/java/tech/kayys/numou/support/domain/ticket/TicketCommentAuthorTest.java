package tech.kayys.numou.support.domain.ticket;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.identity.domain.user.UserId;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TicketCommentAuthorTest {
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    @Test
    void acceptsInternalIdentityAuthor() {
        TicketComment comment = new TicketComment(UUID.randomUUID(), UserId.of(UUID.randomUUID()),
                "Internal note", true, NOW);
        assertNotNull(comment.authorId());
        assertNull(comment.externalAuthor());
        assertFalse(comment.externallyAuthored());
    }

    @Test
    void acceptsExternalChannelAttributionWithoutIdentityPrincipal() {
        TicketComment comment = TicketComment.fromExternal(UUID.randomUUID(),
                "customer@example.net", "Customer reply", false, NOW);
        assertNull(comment.authorId());
        assertEquals("customer@example.net", comment.externalAuthor());
        assertTrue(comment.externallyAuthored());
    }

    @Test
    void rejectsMissingOrAmbiguousAuthor() {
        assertThrows(IllegalArgumentException.class,
                () -> new TicketComment(UUID.randomUUID(), null, null, "body", false, NOW));
        assertThrows(IllegalArgumentException.class,
                () -> new TicketComment(UUID.randomUUID(), UserId.generate(),
                        "external@example.net", "body", false, NOW));
        assertThrows(IllegalArgumentException.class,
                () -> TicketComment.fromExternal(UUID.randomUUID(), "  ", "body", false, NOW));
    }
}
