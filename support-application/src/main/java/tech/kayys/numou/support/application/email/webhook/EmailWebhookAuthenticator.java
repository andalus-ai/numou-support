package tech.kayys.numou.support.application.email.webhook;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Verifies provider authenticity and timestamp freshness over the exact raw request bytes. */
@FunctionalInterface
public interface EmailWebhookAuthenticator {
    AuthenticatedEmailWebhook authenticate(String providerId, Map<String, List<String>> headers,
                                            byte[] rawBody, Instant receivedAt);
}
