package tech.kayys.numou.support.application.email;

import tech.kayys.numou.support.domain.ticket.Requester;
import tech.kayys.numou.support.domain.ticket.TicketId;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

public final class EmailToTicketPorts {

    private EmailToTicketPorts() {
    }

    public interface Routing {
        CompletionStage<EmailRoute> resolve(EmailAddress recipient);
    }

    public interface ThreadLookup {
        CompletionStage<Optional<TicketId>> findTicket(EmailRoute route, List<String> references,
                                                       String explicitTicketToken);
    }

    public interface RequesterResolver {
        CompletionStage<Requester> resolve(EmailAddress sender);
    }

    public interface TicketGateway {
        CompletionStage<EmailProcessingResult> createFromEmail(EmailRoute route, Requester requester,
                                                                InboundEmail email);

        CompletionStage<EmailProcessingResult> addPublicReply(EmailRoute route, TicketId ticketId,
                                                               InboundEmail email);

        /**
         * Claim-aware entry point. Legacy test/fake gateways remain source-compatible;
         * production JDBC gateways must override this method and complete the claim
         * on the same connection as ticket, thread-reference, and outbox writes.
         */
        default CompletionStage<EmailProcessingResult> createFromEmail(
                EmailRoute route, Requester requester, InboundEmail email, InboxClaim claim) {
            return createFromEmail(route, requester, email);
        }

        default CompletionStage<EmailProcessingResult> addPublicReply(
                EmailRoute route, TicketId ticketId, InboundEmail email, InboxClaim claim) {
            return addPublicReply(route, ticketId, email);
        }
    }

    /**
     * Deduplicates a provider message within the resolved tenant/route.
     * Implementations must use the stable provider Message-ID and the shared
     * Numou inbox. A claim is passed to the ticket gateway so JDBC effects and
     * inbox completion can commit atomically. Never add a Support-local inbox.
     */
    public interface Idempotency {
        CompletionStage<EmailProcessingResult> processOnce(EmailRoute route, String messageId,
                Supplier<CompletionStage<EmailProcessingResult>> process);

        default CompletionStage<EmailProcessingResult> processOnceWithClaim(
                EmailRoute route, String messageId,
                Function<InboxClaim, CompletionStage<EmailProcessingResult>> process) {
            return processOnce(route, messageId, () -> process.apply(null));
        }
    }
}
