package tech.kayys.numou.support.adapter.email;

import tech.kayys.numou.support.application.email.webhook.AuthenticatedEmailWebhook;
import tech.kayys.numou.support.application.email.webhook.EmailWebhookAuthenticator;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Reusable HMAC-SHA256 verifier for providers using timestamp-dot-body signing
 * and the signature header format t=<epoch-seconds>,v1=<hex>. Providers with
 * different canonicalization must supply their own EmailWebhookAuthenticator.
 */
public final class HmacSha256EmailWebhookAuthenticator implements EmailWebhookAuthenticator {
    private static final Pattern PROVIDER_ID = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}");
    private static final Pattern SIGNATURE = Pattern.compile("t=([0-9]{1,12}),v1=([0-9a-fA-F]{64})");

    private final SecretResolver secrets;
    private final Duration tolerance;
    private final int maxBodyBytes;
    private final String signatureHeader;

    public HmacSha256EmailWebhookAuthenticator(SecretResolver secrets, Duration tolerance,
                                               int maxBodyBytes, String signatureHeader) {
        this.secrets = Objects.requireNonNull(secrets);
        this.tolerance = Objects.requireNonNull(tolerance);
        this.signatureHeader = normalizeHeader(signatureHeader);
        if (tolerance.isNegative() || tolerance.isZero()) throw new IllegalArgumentException("tolerance must be positive");
        if (maxBodyBytes < 1) throw new IllegalArgumentException("maxBodyBytes must be positive");
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    public AuthenticatedEmailWebhook authenticate(String providerId, Map<String, List<String>> headers,
                                                   byte[] rawBody, Instant receivedAt) {
        if (providerId == null || !PROVIDER_ID.matcher(providerId).matches()) {
            throw new InvalidEmailWebhookException("Invalid provider identifier");
        }
        Objects.requireNonNull(headers, "headers cannot be null");
        Objects.requireNonNull(rawBody, "rawBody cannot be null");
        Objects.requireNonNull(receivedAt, "receivedAt cannot be null");
        if (rawBody.length == 0 || rawBody.length > maxBodyBytes) {
            throw new InvalidEmailWebhookException("Webhook body is empty or exceeds the configured limit");
        }

        String signatureValue = singleHeader(headers, signatureHeader);
        var matcher = SIGNATURE.matcher(signatureValue);
        if (!matcher.matches()) throw new InvalidEmailWebhookException("Malformed webhook signature");
        long epochSeconds;
        try {
            epochSeconds = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException invalidTimestamp) {
            throw new InvalidEmailWebhookException("Invalid webhook timestamp");
        }
        Instant signedAt;
        try {
            signedAt = Instant.ofEpochSecond(epochSeconds);
        } catch (RuntimeException invalidTimestamp) {
            throw new InvalidEmailWebhookException("Invalid webhook timestamp");
        }
        if (Duration.between(signedAt, receivedAt).abs().compareTo(tolerance) > 0) {
            throw new InvalidEmailWebhookException("Webhook signature timestamp is outside the allowed window");
        }

        byte[] secret = secrets.resolve(providerId);
        if (secret == null || secret.length < 32) {
            if (secret != null) Arrays.fill(secret, (byte) 0);
            throw new InvalidEmailWebhookException("Webhook secret is not configured or is too short");
        }
        byte[] expected;
        try {
            expected = sign(secret, matcher.group(1), rawBody);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        byte[] supplied = hex(matcher.group(2));
        if (!MessageDigest.isEqual(expected, supplied)) {
            throw new InvalidEmailWebhookException("Webhook signature verification failed");
        }
        return new AuthenticatedEmailWebhook(providerId, signedAt);
    }

    private static String singleHeader(Map<String, List<String>> headers, String name) {
        List<String> values = headers.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getKey().equalsIgnoreCase(name))
                .flatMap(entry -> entry.getValue() == null ? java.util.stream.Stream.empty() : entry.getValue().stream())
                .toList();
        if (values.size() != 1 || values.getFirst() == null || values.getFirst().isBlank()) {
            throw new InvalidEmailWebhookException("Missing or ambiguous signature header");
        }
        return values.getFirst().trim();
    }

    private static byte[] sign(byte[] secret, String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update(timestamp.getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) '.');
            return mac.doFinal(body);
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", impossible);
        }
    }

    private static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    private static String normalizeHeader(String value) {
        if (value == null || !value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("Invalid signature header name");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    @FunctionalInterface
    public interface SecretResolver {
        /** Returns a fresh secret byte array; the verifier zeroes it after use. */
        byte[] resolve(String providerId);
    }
}
