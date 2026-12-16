package tech.kayys.numou.support.application.api.command;

import java.util.Objects;
import java.util.UUID;

/** Request data only; tenant and operator identity are always derived from the verified actor. */
public record ReplaySupportOutboxEventCommand(UUID eventId, String reason) {
    public ReplaySupportOutboxEventCommand {
        Objects.requireNonNull(eventId, "eventId cannot be null");
        Objects.requireNonNull(reason, "reason cannot be null");
        reason = reason.strip();
        if (reason.isEmpty() || reason.length() > 1000) {
            throw new IllegalArgumentException("reason must contain 1 to 1000 characters");
        }
    }
}
