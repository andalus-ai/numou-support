package tech.kayys.numou.support.adapter.persistence;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class SupportOutboxRetryPolicyTest {
    private final SupportOutboxRetryPolicy policy =
            new SupportOutboxRetryPolicy(Duration.ofSeconds(2), Duration.ofSeconds(10));

    @Test
    void appliesCappedExponentialCeilingsWithFullJitter() {
        assertEquals(Duration.ZERO, policy.delayFor(1, 0.0));
        assertEquals(Duration.ofSeconds(1), policy.delayFor(1, 0.5));
        assertEquals(Duration.ofMillis(3999), policy.delayFor(2, 0.99975));
        assertEquals(Duration.ofMillis(9990), policy.delayFor(5, 0.999));
        assertEquals(Duration.ofMillis(9990), policy.delayFor(20, 0.999));
    }

    @Test
    void sampledDelayAlwaysStaysBelowItsExponentialCeiling() {
        for (int attempt = 1; attempt <= 20; attempt++) {
            Duration delay = policy.nextDelay(attempt);
            assertFalse(delay.isNegative());
            assertTrue(delay.compareTo(Duration.ofSeconds(10)) < 0);
        }
    }

    @Test
    void rejectsInvalidAttemptsAndJitterFactors() {
        assertThrows(IllegalArgumentException.class, () -> policy.nextDelay(0));
        assertThrows(IllegalArgumentException.class, () -> policy.delayFor(1, -0.1));
        assertThrows(IllegalArgumentException.class, () -> policy.delayFor(1, 1.0));
        assertThrows(IllegalArgumentException.class, () -> policy.delayFor(1, Double.NaN));
    }

    @Test
    void validatesConfiguredBounds() {
        assertThrows(IllegalArgumentException.class, () ->
                new SupportOutboxRetryPolicy(Duration.ofSeconds(5), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () ->
                new SupportOutboxRetryPolicy(Duration.ZERO, Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () ->
                new SupportOutboxRetryPolicy(Duration.ofMillis(1), Duration.ofDays(366)));
    }
}
