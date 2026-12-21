package tech.kayys.numou.support.domain.ticket;

import tech.kayys.numou.foundation.domain.valueobject.ValueObject;
import tech.kayys.numou.identity.domain.user.UserId;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A ticket comment authored either by an authenticated internal user or by an
 * external channel participant. External addresses are attribution data, never
 * Identity principals and never authorization credentials.
 */
public record TicketComment(
        UUID commentId,
        UserId authorId,
        String externalAuthor,
        String body,
        boolean internal,
        Instant createdAt
) implements ValueObject {

    public TicketComment {
        Objects.requireNonNull(commentId, "commentId cannot be null");
        Objects.requireNonNull(createdAt, "createdAt cannot be null");
        if (externalAuthor != null) {
            externalAuthor = externalAuthor.trim();
            if (externalAuthor.isBlank()) {
                throw new IllegalArgumentException("externalAuthor cannot be blank");
            }
            if (externalAuthor.length() > 320) {
                throw new IllegalArgumentException("externalAuthor cannot exceed 320 characters");
            }
        }
        if ((authorId != null) == (externalAuthor != null)) {
            throw new IllegalArgumentException("Exactly one internal or external comment author is required");
        }
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("body cannot be blank");
        }
        body = body.trim();
    }

    /** Backward-compatible constructor for existing internal-user comments. */
    public TicketComment(UUID commentId, UserId authorId, String body, boolean internal, Instant createdAt) {
        this(commentId, Objects.requireNonNull(authorId, "authorId cannot be null"),
                null, body, internal, createdAt);
    }

    public static TicketComment fromExternal(UUID commentId, String externalAuthor, String body,
                                             boolean internal, Instant createdAt) {
        return new TicketComment(commentId, null,
                Objects.requireNonNull(externalAuthor, "externalAuthor cannot be null"),
                body, internal, createdAt);
    }

    public boolean externallyAuthored() {
        return externalAuthor != null;
    }
}
