package tech.kayys.numou.support.application.email.webhook;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.support.application.email.EmailAddress;
import tech.kayys.numou.support.application.email.EmailProcessingResult;
import tech.kayys.numou.support.application.email.EmailRoute;
import tech.kayys.numou.support.application.email.EmailToTicketPorts;
import tech.kayys.numou.support.application.email.EmailToTicketService;
import tech.kayys.numou.support.application.email.InboundEmail;
import tech.kayys.numou.support.domain.ticket.Requester;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InboundEmailWebhookServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-25T02:00:00Z");

    @Test
    void authenticatesBeforeDecodingAndPassesOnlyDefensiveBodyCopies() {
        AtomicInteger sequence = new AtomicInteger();
        byte[] requestBody = "{authenticated}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        EmailWebhookProvider provider = new EmailWebhookProvider("test-provider",
                (id, headers, body, receivedAt) -> {
                    assertThat(sequence.incrementAndGet()).isEqualTo(1);
                    assertThat(id).isEqualTo("test-provider");
                    assertThat(body).isEqualTo(requestBody);
                    assertThat(receivedAt).isEqualTo(NOW);
                    body[0] = 'X';
                    return new AuthenticatedEmailWebhook(id, NOW);
                },
                (contentType, body, provenance) -> {
                    assertThat(sequence.incrementAndGet()).isEqualTo(2);
                    assertThat(body).isEqualTo(requestBody);
                    assertThat(provenance.providerId()).isEqualTo("test-provider");
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                });
        InboundEmailWebhookService service = service(provider, DEFAULT_BODY_LIMIT);

        EmailProcessingResult result = service.accept("test-provider", Map.of(), "application/json", requestBody)
                .toCompletableFuture().join();
        assertThat(result.outcome()).isEqualTo(EmailProcessingResult.Outcome.TICKET_CREATED);
        assertThat(sequence).hasValue(2);
        assertThat(requestBody[0]).isEqualTo((byte) '{');
    }

    @Test
    void selectsOnlyTheRegisteredProviderPairAndRejectsUnknownProvider() {
        AtomicInteger providerACalls = new AtomicInteger();
        AtomicInteger providerBCalls = new AtomicInteger();
        EmailWebhookProvider providerA = new EmailWebhookProvider("provider-a",
                (id, headers, body, receivedAt) -> {
                    providerACalls.incrementAndGet();
                    throw new AssertionError("provider A must not authenticate provider B traffic");
                },
                (contentType, body, provenance) -> {
                    throw new AssertionError("provider A decoder must not handle provider B traffic");
                });
        EmailWebhookProvider providerB = new EmailWebhookProvider("provider-b",
                (id, headers, body, receivedAt) -> {
                    providerBCalls.incrementAndGet();
                    assertThat(id).isEqualTo("provider-b");
                    return new AuthenticatedEmailWebhook(id, NOW);
                },
                (contentType, body, provenance) -> {
                    providerBCalls.incrementAndGet();
                    assertThat(provenance.providerId()).isEqualTo("provider-b");
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                });
        InboundEmailWebhookService service = new InboundEmailWebhookService(
                new EmailWebhookProviderRegistry(List.of(providerA, providerB)),
                emailWorkflow(), Clock.fixed(NOW, ZoneOffset.UTC));

        service.accept("provider-b", Map.of(), "application/json", new byte[]{1})
                .toCompletableFuture().join();

        assertThat(providerACalls).hasValue(0);
        assertThat(providerBCalls).hasValue(2);
        assertThatThrownBy(() -> service.accept("unregistered", Map.of(), "application/json", new byte[]{1}))
                .isInstanceOf(InvalidEmailWebhookException.class);
        assertThat(providerACalls).hasValue(0);
        assertThat(providerBCalls).hasValue(2);
    }

    @Test
    void rejectsEmptyOrDuplicateProviderRegistrations() {
        assertThatThrownBy(() -> new EmailWebhookProviderRegistry(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        EmailWebhookProvider provider = provider("same-id");
        assertThatThrownBy(() -> new EmailWebhookProviderRegistry(List.of(provider, provider("same-id"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider("../unsafe"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidProviderSelectorAndEmptyBodyBeforeAuthentication() {
        AtomicInteger calls = new AtomicInteger();
        EmailWebhookProvider provider = new EmailWebhookProvider("valid-provider",
                (id, headers, body, receivedAt) -> {
                    calls.incrementAndGet();
                    return new AuthenticatedEmailWebhook(id, NOW);
                },
                (contentType, body, provenance) -> {
                    calls.incrementAndGet();
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                });
        InboundEmailWebhookService service = service(provider, DEFAULT_BODY_LIMIT);

        assertThatThrownBy(() -> service.accept("../provider", Map.of(), "application/json", new byte[]{1}))
                .isInstanceOf(InvalidEmailWebhookException.class);
        assertThatThrownBy(() -> service.accept("valid-provider", Map.of(), "application/json", new byte[0]))
                .isInstanceOf(InvalidEmailPayloadException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void rejectsOversizedPayloadBeforeAuthenticationOrDecoding() {
        AtomicInteger calls = new AtomicInteger();
        EmailWebhookProvider provider = new EmailWebhookProvider("test-provider",
                (id, headers, body, receivedAt) -> {
                    calls.incrementAndGet();
                    return new AuthenticatedEmailWebhook(id, NOW);
                },
                (contentType, body, provenance) -> {
                    calls.incrementAndGet();
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                });
        InboundEmailWebhookService service = service(provider, 4);

        assertThatThrownBy(() -> service.accept("test-provider", Map.of(), "application/json",
                new byte[5])).isInstanceOf(InvalidEmailPayloadException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void doesNotDecodeWhenAuthenticationFails() {
        AtomicInteger decodeCalls = new AtomicInteger();
        EmailWebhookProvider provider = new EmailWebhookProvider("test-provider",
                (id, headers, body, receivedAt) -> {
                    throw new InvalidEmailWebhookException("invalid signature");
                },
                (contentType, body, provenance) -> {
                    decodeCalls.incrementAndGet();
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                });
        InboundEmailWebhookService service = service(provider, DEFAULT_BODY_LIMIT);

        assertThatThrownBy(() -> service.accept("test-provider", Map.of(), "application/json",
                new byte[]{1}).toCompletableFuture().join())
                .hasRootCauseInstanceOf(InvalidEmailWebhookException.class);
        assertThat(decodeCalls).hasValue(0);
    }

    private static final int DEFAULT_BODY_LIMIT = InboundEmailWebhookService.DEFAULT_MAXIMUM_BODY_BYTES;

    private static InboundEmailWebhookService service(EmailWebhookProvider provider, int maximumBodyBytes) {
        return new InboundEmailWebhookService(new EmailWebhookProviderRegistry(List.of(provider)),
                emailWorkflow(), Clock.fixed(NOW, ZoneOffset.UTC), maximumBodyBytes);
    }

    private static EmailWebhookProvider provider(String id) {
        return new EmailWebhookProvider(id,
                (providerId, headers, body, receivedAt) -> new AuthenticatedEmailWebhook(providerId, NOW),
                (contentType, body, provenance) -> new DecodedInboundEmail(validEmail(), List.of(), null));
    }

    private static InboundEmail validEmail() {
        return new InboundEmail("message-1", new EmailAddress("sender@example.net"),
                List.of(new EmailAddress("help@example.com")), List.of(), "Help", "Please help",
                NOW, Map.of());
    }

    private static EmailToTicketService emailWorkflow() {
        return new EmailToTicketService(
                recipient -> CompletableFuture.completedFuture(new EmailRoute(
                        tech.kayys.numou.foundation.domain.tenant.TenantId.generate(), "general")),
                (route, references, token) -> CompletableFuture.completedFuture(Optional.empty()),
                sender -> CompletableFuture.completedFuture(new Requester.Anonymous(sender.value())),
                new EmailToTicketPorts.TicketGateway() {
                    @Override
                    public java.util.concurrent.CompletionStage<EmailProcessingResult> createFromEmail(
                            EmailRoute route, Requester requester, InboundEmail email) {
                        return CompletableFuture.completedFuture(new EmailProcessingResult(
                                tech.kayys.numou.support.domain.ticket.TicketId.generate(),
                                EmailProcessingResult.Outcome.TICKET_CREATED));
                    }
                    @Override
                    public java.util.concurrent.CompletionStage<EmailProcessingResult> addPublicReply(
                            EmailRoute route, tech.kayys.numou.support.domain.ticket.TicketId id, InboundEmail email) {
                        throw new AssertionError("not expected");
                    }
                },
                (route, messageId, process) -> process.get());
    }
}
