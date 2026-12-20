package tech.kayys.numou.support.application.email;

import java.util.Objects;
import java.util.UUID;

/**
 * Verified shared-inbox claim passed from email orchestration to the JDBC
 * gateway. The tenant-qualified event key and fencing token are opaque to the
 * domain and are used only by the persistence adapter.
 */
public record InboxClaim(String eventId, UUID claimToken) {
    public InboxClaim {
        Objects.requireNonNull(eventId, "eventId cannot be null");
        Objects.requireNonNull(claimToken, "claimToken cannot be null");
        if (eventId.isBlank()) throw new IllegalArgumentException("eventId cannot be blank");
    }
}
