package tech.kayys.numou.support.application.email;

/**
 * A delivery currently has a live shared-inbox claim. The channel adapter must
 * retry rather than acknowledge this delivery; the current owner may still fail.
 */
public final class EmailIntakeBusyException extends RuntimeException {
    public EmailIntakeBusyException() {
        super("Email delivery is already being processed; retry after the active claim");
    }
}
