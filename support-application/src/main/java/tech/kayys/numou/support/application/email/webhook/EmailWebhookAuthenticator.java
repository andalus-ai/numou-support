package tech.kayys.numou.support.application.email.webhook;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Verifies authenticity and freshness against the exact, unmodified request bytes. */
@FunctionalInterface
public interface EmailWebhookAuthenticator {
    AuthenticatedEmailWebhook authenticate(String providerId, Map<String, List<String>> headers,
                                            byte[] rawBody, Instant receivedAt);
}
