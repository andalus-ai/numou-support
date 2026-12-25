package tech.kayys.numou.support.application.email.webhook;

/**
 * Provider-specific parser for an authenticated JSON envelope or raw MIME message.
 * Implementations must not infer trusted origin metadata from caller-controlled headers.
 */
@FunctionalInterface
public interface ProviderEmailDecoder {
    DecodedInboundEmail decode(String contentType, byte[] authenticatedBody,
                               AuthenticatedEmailWebhook provenance);
}
