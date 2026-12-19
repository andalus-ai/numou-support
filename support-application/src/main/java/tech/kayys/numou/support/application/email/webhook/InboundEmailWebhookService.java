package tech.kayys.numou.support.application.email.webhook;

import tech.kayys.numou.support.application.email.EmailProcessingResult;
import tech.kayys.numou.support.application.email.EmailToTicketService;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;

/**
 * Provider-neutral webhook orchestration. Authentication always precedes parsing;
 * the existing email workflow then performs tenant routing and shared-inbox idempotency.
 */
public final class InboundEmailWebhookService {
    private final EmailWebhookAuthenticator authenticator;
    private final ProviderEmailDecoder decoder;
    private final EmailToTicketService emailToTicket;
    private final Clock clock;

    public InboundEmailWebhookService(EmailWebhookAuthenticator authenticator,
                                      ProviderEmailDecoder decoder,
                                      EmailToTicketService emailToTicket,
                                      Clock clock) {
        this.authenticator = Objects.requireNonNull(authenticator);
        this.decoder = Objects.requireNonNull(decoder);
        this.emailToTicket = Objects.requireNonNull(emailToTicket);
        this.clock = Objects.requireNonNull(clock);
    }

    public CompletionStage<EmailProcessingResult> accept(String providerId,
                                                          Map<String, List<String>> headers,
                                                          String contentType,
                                                          byte[] rawBody) {
        Objects.requireNonNull(rawBody, "rawBody cannot be null");
        byte[] immutableBody = rawBody.clone();
        var provenance = authenticator.authenticate(providerId, headers, immutableBody, clock.instant());
        var decoded = decoder.decode(contentType, immutableBody, provenance);
        return emailToTicket.process(decoded.email(), decoded.references(), decoded.explicitTicketToken());
    }
}
