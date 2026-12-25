package tech.kayys.numou.support.api;

import io.smallrye.common.annotation.Blocking;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tech.kayys.numou.support.application.email.EmailIntakeBusyException;
import tech.kayys.numou.support.application.email.EmailProcessingResult;
import tech.kayys.numou.support.application.email.webhook.InboundEmailWebhookService;
import tech.kayys.numou.support.application.email.webhook.InvalidEmailPayloadException;
import tech.kayys.numou.support.application.email.webhook.InvalidEmailWebhookException;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Host-composed inbound email endpoint. Disabled by default; provider authentication
 * and decoding must be supplied by the deployment before enabling it.
 */
@Path("/api/v1/support/email/webhooks")
@Produces(MediaType.APPLICATION_JSON)
public class InboundEmailWebhookResource {
    private final Instance<InboundEmailWebhookService> webhookService;
    private final boolean enabled;

    @Inject
    public InboundEmailWebhookResource(Instance<InboundEmailWebhookService> webhookService,
            @ConfigProperty(name = "numou.support.email.webhook.enabled", defaultValue = "false") boolean enabled) {
        this.webhookService = webhookService;
        this.enabled = enabled;
    }

    @POST
    @Path("/{providerId}")
    @Consumes(MediaType.WILDCARD)
    @Blocking
    public Uni<Response> receive(@PathParam("providerId") String providerId,
                                 @Context HttpHeaders requestHeaders,
                                 byte[] rawBody) {
        if (!enabled) return Uni.createFrom().item(Response.status(404).build());
        if (!webhookService.isResolvable()) {
            return Uni.createFrom().item(Response.status(503).build());
        }

        Map<String, List<String>> headers = requestHeaders.getRequestHeaders().entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
        String contentType = requestHeaders.getHeaderString(HttpHeaders.CONTENT_TYPE);
        return Uni.createFrom().completionStage(() ->
                        webhookService.get().accept(providerId, headers, contentType, rawBody))
                .onItem().transform(result -> Response.accepted(new WebhookAccepted(result)).build())
                .onFailure(InvalidEmailWebhookException.class)
                .recoverWithItem(failure -> Response.status(Response.Status.UNAUTHORIZED).build())
                .onFailure(InvalidEmailPayloadException.class)
                .recoverWithItem(failure -> Response.status(Response.Status.BAD_REQUEST).build())
                .onFailure(EmailIntakeBusyException.class)
                .recoverWithItem(failure -> Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .header("Retry-After", "5").build());
    }

    public record WebhookAccepted(String outcome, String ticketId) {
        public WebhookAccepted(EmailProcessingResult result) {
            this(result.outcome().name(), result.ticketId() == null ? null : result.ticketId().value().toString());
        }
    }
}
