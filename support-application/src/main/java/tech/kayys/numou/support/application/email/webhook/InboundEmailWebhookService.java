package tech.kayys.numou.support.application.email.webhook;

import tech.kayys.numou.support.application.email.EmailProcessingResult;
import tech.kayys.numou.support.application.email.EmailToTicketService;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;

/**
 * Provider-neutral orchestration. It authenticates exact raw bytes before parsing,
 * then delegates to the tenant-routing and shared-inbox email workflow.
 */
public final class InboundEmailWebhookService {
    public static final int DEFAULT_MAXIMUM_BODY_BYTES = 2 * 1024 * 1024;

    private final EmailWebhookAuthenticator authenticator;
    private final ProviderEmailDecoder decoder;
    private final EmailToTicketService emailToTicket;
    private final Clock clock;
    private final int maximumBodyBytes;

    public InboundEmailWebhookService(EmailWebhookAuthenticator authenticator,
                                      ProviderEmailDecoder decoder,
                                      EmailToTicketService emailToTicket,
                                      Clock clock) {
        this(authenticator, decoder, emailToTicket, clock, DEFAULT_MAXIMUM_BODY_BYTES);
    }

    public InboundEmailWebhookService(EmailWebhookAuthenticator authenticator,
                                      ProviderEmailDecoder decoder,
                                      EmailToTicketService emailToTicket,
                                      Clock clock, int maximumBodyBytes) {
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator cannot be null");
        this.decoder = Objects.requireNonNull(decoder, "decoder cannot be null");
        this.emailToTicket = Objects.requireNonNull(emailToTicket, "emailToTicket cannot be null");
        this.clock = Objects.requireNonNull(clock, "clock cannot be null");
        if (maximumBodyBytes < 1) throw new IllegalArgumentException("maximumBodyBytes must be positive");
        this.maximumBodyBytes = maximumBodyBytes;
    }

    public CompletionStage<EmailProcessingResult> accept(String providerId,
                                                          Map<String, List<String>> headers,
                                                          String contentType,
                                                          byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            throw new InvalidEmailPayloadException("Webhook body cannot be empty");
        }
        if (rawBody.length > maximumBodyBytes) {
            throw new InvalidEmailPayloadException("Webhook body exceeds the configured size limit");
        }
        if (providerId == null || !providerId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new InvalidEmailWebhookException("Unknown email webhook provider");
        }
        if (contentType == null || contentType.isBlank()) {
            throw new InvalidEmailPayloadException("Content-Type is required");
        }

        byte[] immutableBody = rawBody.clone();
        Map<String, List<String>> immutableHeaders = headers == null ? Map.of() : headers.entrySet().stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
        AuthenticatedEmailWebhook provenance = authenticator.authenticate(
                providerId, immutableHeaders, immutableBody.clone(), clock.instant());
        DecodedInboundEmail decoded = decoder.decode(contentType, immutableBody.clone(), provenance);
        return emailToTicket.process(decoded.email(), decoded.references(), decoded.explicitTicketToken());
    }
}
