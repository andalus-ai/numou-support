package tech.kayys.numou.support.adapter.persistence;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Capped exponential retry delay with full jitter.
 *
 * <p>Attempt numbers are one-based and refer to the failed delivery attempt.
 * The returned delay is uniformly sampled from zero (inclusive) to the
 * calculated exponential ceiling (exclusive). This class is deliberately
 * transport-agnostic; the relay supplies the resulting retry timestamp to the
 * lease repository.</p>
 */
public final class SupportOutboxRetryPolicy {
    private final Duration baseDelay;
    private final Duration maxDelay;

    public SupportOutboxRetryPolicy(Duration baseDelay, Duration maxDelay) {
        this.baseDelay = requirePositive(baseDelay, "baseDelay");
        this.maxDelay = requirePositive(maxDelay, "maxDelay");
        if (baseDelay.compareTo(maxDelay) > 0) {
            throw new IllegalArgumentException("baseDelay must not exceed maxDelay");
        }
        // Millisecond precision keeps the random bound safe and deterministic.
        if (maxDelay.toMillis() < 1 || maxDelay.compareTo(Duration.ofDays(365)) > 0) {
            throw new IllegalArgumentException("maxDelay must be between 1ms and 365 days");
        }
    }

    public Duration nextDelay(int failedAttempt) {
        long ceilingMillis = ceilingMillis(failedAttempt);
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(ceilingMillis));
    }

    /**
     * Deterministic form used by tests and simulations. jitterFactor must be
     * in [0, 1); a value of zero returns no delay and values near one approach
     * the capped exponential ceiling.
     */
    public Duration delayFor(int failedAttempt, double jitterFactor) {
        if (!Double.isFinite(jitterFactor) || jitterFactor < 0.0 || jitterFactor >= 1.0) {
            throw new IllegalArgumentException("jitterFactor must be in [0, 1)");
        }
        long ceilingMillis = ceilingMillis(failedAttempt);
        return Duration.ofMillis((long) (ceilingMillis * jitterFactor));
    }

    private long ceilingMillis(int failedAttempt) {
        if (failedAttempt < 1) {
            throw new IllegalArgumentException("failedAttempt must be positive");
        }
        long baseMillis = Math.max(1, baseDelay.toMillis());
        long capMillis = maxDelay.toMillis();
        int shift = Math.min(failedAttempt - 1, 62);
        if (shift >= 63 || baseMillis > (capMillis >> shift)) {
            return capMillis;
        }
        return Math.min(capMillis, baseMillis << shift);
    }

    private static Duration requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }
}
