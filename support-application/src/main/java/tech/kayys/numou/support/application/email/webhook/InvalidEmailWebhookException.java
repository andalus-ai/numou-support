package tech.kayys.numou.support.application.email.webhook;

/** Authentication failure. Messages must not contain secrets or signature material. */
public final class InvalidEmailWebhookException extends RuntimeException {
    public InvalidEmailWebhookException(String message) {
        super(message);
    }

    public InvalidEmailWebhookException(String message, Throwable cause) {
        super(message, cause);
    }
}
