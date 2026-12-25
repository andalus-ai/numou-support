package tech.kayys.numou.support.application.email.webhook;

/** Authenticated request whose provider payload cannot be safely normalized. */
public final class InvalidEmailPayloadException extends RuntimeException {
    public InvalidEmailPayloadException(String message) {
        super(message);
    }

    public InvalidEmailPayloadException(String message, Throwable cause) {
        super(message, cause);
    }
}
