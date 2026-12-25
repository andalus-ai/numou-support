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
        EmailWebhookAuthenticator authenticator = (provider, headers, body, receivedAt) -> {
            assertThat(sequence.incrementAndGet()).isEqualTo(1);
            assertThat(body).isEqualTo(requestBody);
            assertThat(receivedAt).isEqualTo(NOW);
            body[0] = 'X';
            return new AuthenticatedEmailWebhook(provider, NOW);
        };
        ProviderEmailDecoder decoder = (contentType, body, provenance) -> {
            assertThat(sequence.incrementAndGet()).isEqualTo(2);
            assertThat(body).isEqualTo(requestBody);
            assertThat(provenance.providerId()).isEqualTo("test-provider");
            return new DecodedInboundEmail(validEmail(), List.of(), null);
        };
        InboundEmailWebhookService service = new InboundEmailWebhookService(
                authenticator, decoder, emailWorkflow(), Clock.fixed(NOW, ZoneOffset.UTC));

        EmailProcessingResult result = service.accept("test-provider", Map.of(), "application/json", requestBody)
                .toCompletableFuture().join();
        assertThat(result.outcome()).isEqualTo(EmailProcessingResult.Outcome.TICKET_CREATED);
        assertThat(sequence).hasValue(2);
        assertThat(requestBody[0]).isEqualTo((byte) '{');
    }

    @Test
    void rejectsInvalidProviderSelectorAndEmptyBodyBeforeAuthentication() {
        AtomicInteger calls = new AtomicInteger();
        InboundEmailWebhookService service = new InboundEmailWebhookService(
                (provider, headers, body, receivedAt) -> {
                    calls.incrementAndGet();
                    return new AuthenticatedEmailWebhook(provider, NOW);
                },
                (contentType, body, provenance) -> {
                    calls.incrementAndGet();
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                }, emailWorkflow(), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.accept("../provider", Map.of(), "application/json", new byte[]{1}))
                .isInstanceOf(InvalidEmailWebhookException.class);
        assertThatThrownBy(() -> service.accept("valid-provider", Map.of(), "application/json", new byte[0]))
                .isInstanceOf(InvalidEmailPayloadException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void rejectsOversizedPayloadBeforeAuthenticationOrDecoding() {
        AtomicInteger calls = new AtomicInteger();
        InboundEmailWebhookService service = new InboundEmailWebhookService(
                (provider, headers, body, receivedAt) -> {
                    calls.incrementAndGet();
                    return new AuthenticatedEmailWebhook(provider, NOW);
                },
                (contentType, body, provenance) -> {
                    calls.incrementAndGet();
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                }, emailWorkflow(), Clock.fixed(NOW, ZoneOffset.UTC), 4);

        assertThatThrownBy(() -> service.accept("test-provider", Map.of(), "application/json",
                new byte[5])).isInstanceOf(InvalidEmailPayloadException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void doesNotDecodeWhenAuthenticationFails() {
        AtomicInteger decodeCalls = new AtomicInteger();
        InboundEmailWebhookService service = new InboundEmailWebhookService(
                (provider, headers, body, receivedAt) -> {
                    throw new InvalidEmailWebhookException("invalid signature");
                },
                (contentType, body, provenance) -> {
                    decodeCalls.incrementAndGet();
                    return new DecodedInboundEmail(validEmail(), List.of(), null);
                }, emailWorkflow(), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.accept("test-provider", Map.of(), "application/json",
                new byte[]{1}).toCompletableFuture().join())
                .hasRootCauseInstanceOf(InvalidEmailWebhookException.class);
        assertThat(decodeCalls).hasValue(0);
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
