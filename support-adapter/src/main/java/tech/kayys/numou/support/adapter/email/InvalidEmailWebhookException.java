package tech.kayys.numou.support.adapter.email;

/** Rejected webhook authentication or envelope boundary. */
public final class InvalidEmailWebhookException extends RuntimeException {
    public InvalidEmailWebhookException(String message) {
        super(message);
    }
}
