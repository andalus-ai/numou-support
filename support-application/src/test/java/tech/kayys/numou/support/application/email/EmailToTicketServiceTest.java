package tech.kayys.numou.support.application.email;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.foundation.domain.tenant.TenantId;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.Idempotency;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.RequesterResolver;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.Routing;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.ThreadLookup;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.TicketGateway;
import tech.kayys.numou.support.domain.ticket.Requester;
import tech.kayys.numou.support.domain.ticket.TicketId;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmailToTicketServiceTest {

    private static final EmailAddress RECIPIENT = new EmailAddress("help@example.com");
    private static final EmailAddress SENDER = new EmailAddress("customer@example.net");

    @Test
    void createsTicketOnlyAfterTenantRouteAndIdempotencyGate() {
        TenantId tenant = TenantId.generate();
        EmailRoute route = new EmailRoute(tenant, "general");
        AtomicReference<EmailRoute> idempotencyRoute = new AtomicReference<>();
        AtomicReference<String> idempotencyMessageId = new AtomicReference<>();
        AtomicInteger downstreamCalls = new AtomicInteger();
        TicketId ticketId = TicketId.generate();

        EmailToTicketService service = new EmailToTicketService(
                recipient -> completed(route),
                (resolvedRoute, references, token) -> {
                    assertThat(resolvedRoute).isEqualTo(route);
                    assertThat(references).containsExactly("<prior@example.net>");
                    assertThat(token).isEqualTo("SUP-123");
                    downstreamCalls.incrementAndGet();
                    return completed(Optional.empty());
                },
                sender -> completed(new Requester.Anonymous(sender.value())),
                new TicketGateway() {
                    @Override
                    public CompletionStage<EmailProcessingResult> createFromEmail(
                            EmailRoute resolvedRoute, Requester requester, InboundEmail email) {
                        assertThat(resolvedRoute.tenantId()).isEqualTo(tenant);
                        assertThat(requester).isEqualTo(new Requester.Anonymous(SENDER.value()));
                        downstreamCalls.incrementAndGet();
                        return completed(new EmailProcessingResult(ticketId,
                                EmailProcessingResult.Outcome.TICKET_CREATED));
                    }

                    @Override
                    public CompletionStage<EmailProcessingResult> addPublicReply(
                            EmailRoute resolvedRoute, TicketId id, InboundEmail email) {
                        throw new AssertionError("new email must create a ticket");
                    }
                },
                (resolvedRoute, messageId, process) -> {
                    idempotencyRoute.set(resolvedRoute);
                    idempotencyMessageId.set(messageId);
                    return process.get();
                });

        EmailProcessingResult result = service.process(
                inbound(" <msg-1@example.net> ", Map.of()),
                List.of("<prior@example.net>"), "SUP-123").toCompletableFuture().join();

        assertThat(result.ticketId()).isEqualTo(ticketId);
        assertThat(result.outcome()).isEqualTo(EmailProcessingResult.Outcome.TICKET_CREATED);
        assertThat(idempotencyRoute.get()).isEqualTo(route);
        assertThat(idempotencyMessageId.get()).isEqualTo(" <msg-1@example.net> ");
        assertThat(downstreamCalls).hasValue(2);
    }

    @Test
    void addsPublicReplyWhenThreadReferenceResolvesToExistingTicket() {
        EmailRoute route = new EmailRoute(TenantId.generate(), "general");
        TicketId existingTicket = TicketId.generate();
        AtomicInteger creates = new AtomicInteger();
        AtomicInteger replies = new AtomicInteger();

        EmailToTicketService service = new EmailToTicketService(
                recipient -> completed(route),
                (resolvedRoute, references, token) -> completed(Optional.of(existingTicket)),
                sender -> {
                    throw new AssertionError("requester resolution is unnecessary for a reply");
                },
                new TicketGateway() {
                    @Override
                    public CompletionStage<EmailProcessingResult> createFromEmail(
                            EmailRoute resolvedRoute, Requester requester, InboundEmail email) {
                        creates.incrementAndGet();
                        return completed(new EmailProcessingResult(existingTicket,
                                EmailProcessingResult.Outcome.TICKET_CREATED));
                    }

                    @Override
                    public CompletionStage<EmailProcessingResult> addPublicReply(
                            EmailRoute resolvedRoute, TicketId ticketId, InboundEmail email) {
                        assertThat(ticketId).isEqualTo(existingTicket);
                        replies.incrementAndGet();
                        return completed(new EmailProcessingResult(ticketId,
                                EmailProcessingResult.Outcome.PUBLIC_REPLY_ADDED));
                    }
                },
                (resolvedRoute, messageId, process) -> process.get());

        EmailProcessingResult result = service.process(inbound("reply-1", Map.of()),
                List.of("<thread@example.net>"), null).toCompletableFuture().join();

        assertThat(result.outcome()).isEqualTo(EmailProcessingResult.Outcome.PUBLIC_REPLY_ADDED);
        assertThat(replies).hasValue(1);
        assertThat(creates).hasValue(0);
    }

    @Test
    void rejectsMultipleRecipientsBeforeTenantRoutingOrIdempotency() {
        AtomicInteger calls = new AtomicInteger();
        EmailToTicketService service = new EmailToTicketService(
                recipient -> {
                    calls.incrementAndGet();
                    return CompletableFuture.failedStage(new AssertionError("routing must not run"));
                },
                (route, references, token) -> CompletableFuture.failedStage(
                        new AssertionError("thread lookup must not run")),
                sender -> CompletableFuture.failedStage(new AssertionError("requester lookup must not run")),
                new TicketGateway() {
                    @Override
                    public CompletionStage<EmailProcessingResult> createFromEmail(
                            EmailRoute route, Requester requester, InboundEmail email) {
                        return CompletableFuture.failedStage(new AssertionError("ticket creation must not run"));
                    }

                    @Override
                    public CompletionStage<EmailProcessingResult> addPublicReply(
                            EmailRoute route, TicketId ticketId, InboundEmail email) {
                        return CompletableFuture.failedStage(new AssertionError("reply must not run"));
                    }
                },
                (route, messageId, process) -> {
                    calls.incrementAndGet();
                    return process.get();
                });

        InboundEmail multiRecipient = new InboundEmail("multi-1", SENDER,
                List.of(RECIPIENT, new EmailAddress("sales@example.com")), List.of(),
                "Need help", "Please help", Instant.parse("2026-12-19T00:00:00Z"), Map.of());

        assertThatThrownBy(() -> service.process(multiRecipient, List.of(), null).toCompletableFuture().join())
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void duplicateMessageDoesNotInvokeTicketProcessing() {
        EmailRoute route = new EmailRoute(TenantId.generate(), "general");
        AtomicInteger processingCalls = new AtomicInteger();
        EmailProcessingResult duplicate = new EmailProcessingResult(
                TicketId.generate(), EmailProcessingResult.Outcome.DUPLICATE_IGNORED);

        EmailToTicketService service = new EmailToTicketService(
                recipient -> completed(route),
                (resolvedRoute, references, token) -> {
                    processingCalls.incrementAndGet();
                    return completed(Optional.empty());
                },
                sender -> {
                    processingCalls.incrementAndGet();
                    return completed(new Requester.Anonymous(sender.value()));
                },
                new TicketGateway() {
                    @Override
                    public CompletionStage<EmailProcessingResult> createFromEmail(
                            EmailRoute resolvedRoute, Requester requester, InboundEmail email) {
                        processingCalls.incrementAndGet();
                        return completed(duplicate);
                    }

                    @Override
                    public CompletionStage<EmailProcessingResult> addPublicReply(
                            EmailRoute resolvedRoute, TicketId ticketId, InboundEmail email) {
                        processingCalls.incrementAndGet();
                        return completed(duplicate);
                    }
                },
                (resolvedRoute, messageId, process) -> completed(duplicate));

        EmailProcessingResult result = service.process(inbound("duplicate-1", Map.of()),
                List.of(), null).toCompletableFuture().join();

        assertThat(result).isEqualTo(duplicate);
        assertThat(processingCalls).hasValue(0);
    }

    @Test
    void rejectsSupportOutboundEmailBeforeRoutingOrIdempotency() {
        AtomicInteger calls = new AtomicInteger();
        EmailToTicketService service = new EmailToTicketService(
                recipient -> {
                    calls.incrementAndGet();
                    return CompletableFuture.failedStage(new AssertionError("routing must not run"));
                },
                (route, references, token) -> CompletableFuture.failedStage(
                        new AssertionError("thread lookup must not run")),
                sender -> CompletableFuture.failedStage(new AssertionError("requester lookup must not run")),
                new TicketGateway() {
                    @Override
                    public CompletionStage<EmailProcessingResult> createFromEmail(
                            EmailRoute route, Requester requester, InboundEmail email) {
                        return CompletableFuture.failedStage(new AssertionError("ticket creation must not run"));
                    }

                    @Override
                    public CompletionStage<EmailProcessingResult> addPublicReply(
                            EmailRoute route, TicketId ticketId, InboundEmail email) {
                        return CompletableFuture.failedStage(new AssertionError("reply must not run"));
                    }
                },
                (route, messageId, process) -> {
                    calls.incrementAndGet();
                    return process.get();
                });

        assertThatThrownBy(() -> service.process(inbound("outbound-1",
                Map.of("X-Numou-Support", "true"), true), List.of(), null).toCompletableFuture().join())
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void callerControlledLoopHeaderCannotMarkAnExternalMessageAsSupportOriginated() {
        InboundEmail forged = inbound("forged-1", Map.of("X-Numou-Support", "true"));
        assertThat(forged.isSupportOutboundMessage()).isFalse();
    }

    @Test
    void normalizesHeaderNamesAndDefensivelyCopiesCollections() {
        InboundEmail email = inbound("message-1", Map.of("X-Custom-Header", "value"));
        assertThat(email.headers()).containsEntry("x-custom-header", "value");
        assertThatThrownBy(() -> email.headers().put("x-other", "value"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new InboundEmail("message-2", SENDER, List.of(), List.of(),
                "subject", "body", Instant.now(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static InboundEmail inbound(String messageId, Map<String, String> headers) {
        return inbound(messageId, headers, false);
    }

    private static InboundEmail inbound(String messageId, Map<String, String> headers,
                                        boolean supportOriginated) {
        return new InboundEmail(messageId, SENDER, List.of(RECIPIENT), List.of(),
                "Need help", "Please help", Instant.parse("2026-12-19T00:00:00Z"),
                headers, supportOriginated);
    }

    private static <T> CompletionStage<T> completed(T value) {
        return CompletableFuture.completedFuture(value);
    }
}
