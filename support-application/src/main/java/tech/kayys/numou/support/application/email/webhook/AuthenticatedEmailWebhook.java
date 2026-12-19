package tech.kayys.numou.support.application.email.webhook;

import java.time.Instant;
import java.util.Objects;

/** Provenance produced only after a provider webhook signature has been verified. */
public record AuthenticatedEmailWebhook(String providerId, Instant signedAt) {
    public AuthenticatedEmailWebhook {
        if (providerId == null || providerId.isBlank()) throw new IllegalArgumentException("providerId cannot be blank");
        Objects.requireNonNull(signedAt, "signedAt cannot be null");
    }
}
