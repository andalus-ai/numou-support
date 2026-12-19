package tech.kayys.numou.support.application.email.webhook;

/**
 * Provider-specific decoder for authenticated payloads (JSON webhook envelopes or raw MIME).
 * Implementations must not infer Support-originated status from caller-controlled headers.
 */
@FunctionalInterface
public interface ProviderEmailDecoder {
    DecodedInboundEmail decode(String contentType, byte[] authenticatedBody,
                               AuthenticatedEmailWebhook provenance);
}
