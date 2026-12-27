package tech.kayys.numou.support.application.email.webhook;

import java.util.Objects;

/**
 * One explicitly configured provider integration. Authentication and decoding are
 * deliberately paired so a provider cannot authenticate with one configuration
 * and be decoded by another provider's parser.
 */
public record EmailWebhookProvider(
        String providerId,
        EmailWebhookAuthenticator authenticator,
        ProviderEmailDecoder decoder) {

    public EmailWebhookProvider {
        if (providerId == null || !providerId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("providerId must be a valid provider selector");
        }
        Objects.requireNonNull(authenticator, "authenticator cannot be null");
        Objects.requireNonNull(decoder, "decoder cannot be null");
    }
}
