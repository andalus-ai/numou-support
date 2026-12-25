package tech.kayys.numou.support.application.email.webhook;

import tech.kayys.numou.support.application.email.InboundEmail;

import java.util.List;
import java.util.Objects;

/** Normalized message returned by a provider-specific decoder. */
public record DecodedInboundEmail(InboundEmail email, List<String> references, String explicitTicketToken) {
    public DecodedInboundEmail {
        Objects.requireNonNull(email, "email cannot be null");
        references = references == null ? List.of() : List.copyOf(references);
    }
}
