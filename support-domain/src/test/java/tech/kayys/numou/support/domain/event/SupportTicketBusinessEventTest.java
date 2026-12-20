package tech.kayys.numou.support.domain.event;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.event.domain.valueobject.EventVersion;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SupportTicketBusinessEventTest {

    @Test
    void exposesStableVersionedEventAndAggregateOrderingMetadata() {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        Map<String, Object> data = new HashMap<>();
        data.put("ticketId", aggregateId.toString());

        SupportTicketBusinessEvent event = new SupportTicketBusinessEvent(
                eventId, Instant.parse("2026-12-19T00:00:00Z"),
                "support.ticket-created", 1, "SupportTicket", aggregateId, 7, data);

        assertEquals(eventId, event.eventId());
        assertEquals("support.ticket-created", event.eventType());
        assertEquals(EventVersion.V1, event.eventVersion());
        assertEquals(aggregateId, event.aggregateId());
        assertEquals(7, event.aggregateSequence());
        assertThrows(UnsupportedOperationException.class, () -> event.data().put("extra", true));
    }

    @Test
    void rejectsInvalidEventIdentityAndSequence() {
        UUID aggregateId = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> new SupportTicketBusinessEvent(
                UUID.randomUUID(), Instant.now(), "support.unknown", 1,
                "SupportTicket", aggregateId, 1, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new SupportTicketBusinessEvent(
                UUID.randomUUID(), Instant.now(), "support.ticket-created", 1,
                "SupportTicket", aggregateId, 0, Map.of()));
    }
}
