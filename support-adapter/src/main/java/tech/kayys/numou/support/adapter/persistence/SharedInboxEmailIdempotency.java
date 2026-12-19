package tech.kayys.numou.support.adapter.persistence;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import tech.kayys.numou.reliability.spi.port.InboxStorePort;
import tech.kayys.numou.support.application.email.EmailIntakeBusyException;
import tech.kayys.numou.support.application.email.EmailProcessingResult;
import tech.kayys.numou.support.application.email.EmailRoute;
import tech.kayys.numou.support.application.email.EmailToTicketPorts.Idempotency;
import tech.kayys.numou.support.application.email.InboxClaim;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

/** Email idempotency coordinator backed by Numou Core's shared inbox. */
@ApplicationScoped
public class SharedInboxEmailIdempotency implements Idempotency {
    private static final String EVENT_TYPE = "support.email-received";
    private static final Duration CLAIM_LEASE = Duration.ofMinutes(5);

    private final Instance<InboxStorePort> inboxProvider;

    @Inject
    public SharedInboxEmailIdempotency(Instance<InboxStorePort> inboxProvider) {
        this.inboxProvider = Objects.requireNonNull(inboxProvider, "inboxProvider cannot be null");
    }

    @Override
    public CompletionStage<EmailProcessingResult> processOnce(
            EmailRoute route, String messageId, Supplier<CompletionStage<EmailProcessingResult>> process) {
        return processOnceWithClaim(route, messageId, ignored -> process.get());
    }

    @Override
    public CompletionStage<EmailProcessingResult> processOnceWithClaim(
            EmailRoute route, String messageId,
            Function<InboxClaim, CompletionStage<EmailProcessingResult>> process) {
        Objects.requireNonNull(route, "route cannot be null");
        Objects.requireNonNull(process, "process cannot be null");
        if (!inboxProvider.isResolvable()) {
            return CompletableFuture.failedStage(new IllegalStateException(
                    "Shared Numou InboxStorePort is not configured; email intake must remain disabled"));
        }
        InboxStorePort inbox = inboxProvider.get();
        final String eventId = route.tenantId().value() + ":" + normalizeMessageId(messageId);
        return inbox.recordArrival(eventId, EVENT_TYPE).subscribeAsCompletionStage()
                .thenCompose(arrival -> {
                    if (arrival.entry().alreadyProcessed()) {
                        return CompletableFuture.completedFuture(new EmailProcessingResult(
                                null, EmailProcessingResult.Outcome.DUPLICATE_IGNORED));
                    }
                    UUID token = UUID.randomUUID();
                    Instant now = Instant.now();
                    return inbox.claim(eventId, token, now, now.plus(CLAIM_LEASE))
                            .subscribeAsCompletionStage()
                            .thenCompose(acquired -> {
                                if (!acquired) return CompletableFuture.failedStage(new EmailIntakeBusyException());
                                CompletionStage<EmailProcessingResult> work;
                                try {
                                    work = Objects.requireNonNull(process.apply(new InboxClaim(eventId, token)),
                                            "email processing stage cannot be null");
                                } catch (Throwable failure) {
                                    work = CompletableFuture.failedStage(failure);
                                }
                                return work.handle((result, failure) -> new WorkResult(result, failure))
                                        .thenCompose(outcome -> {
                                            if (outcome.failure() == null) {
                                                return CompletableFuture.completedFuture(outcome.result());
                                            }
                                            return inbox.releaseClaim(eventId, token).subscribeAsCompletionStage()
                                                    .handle((ignored, releaseFailure) -> {
                                                        if (releaseFailure != null) outcome.failure()
                                                                .addSuppressed(releaseFailure);
                                                        throw new CompletionException(outcome.failure());
                                                    });
                                        });
                            });
                });
    }

    private static String normalizeMessageId(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Message-ID cannot be blank");
        String normalized = value.trim();
        if (normalized.startsWith("<") && normalized.endsWith(">") && normalized.length() > 2) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        if (normalized.isBlank() || normalized.length() > 998
                || normalized.indexOf('<') >= 0 || normalized.indexOf('>') >= 0
                || normalized.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid RFC 5322 Message-ID");
        }
        return normalized;
    }

    private record WorkResult(EmailProcessingResult result, Throwable failure) { }
}
