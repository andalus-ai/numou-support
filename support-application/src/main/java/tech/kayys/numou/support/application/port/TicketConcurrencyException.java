package tech.kayys.numou.support.application.port;

/**
 * Signals that a ticket update was based on a stale aggregate version.
 * Adapters should raise this when the conditional tenant/id/version update
 * affects no row because the ticket changed or disappeared.
 */
public final class TicketConcurrencyException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public TicketConcurrencyException(String message) {
        super(message);
    }
}
