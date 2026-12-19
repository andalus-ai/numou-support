package tech.kayys.numou.support.adapter.email;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HmacSha256EmailWebhookAuthenticatorTest {
    private static final byte[] SECRET = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final byte[] BODY = "{\"event\":\"email.received\"}".getBytes(StandardCharsets.UTF_8);

    private HmacSha256EmailWebhookAuthenticator authenticator(int maxBytes) {
        return new HmacSha256EmailWebhookAuthenticator(id -> SECRET.clone(),
                Duration.ofMinutes(5), maxBytes, "X-Provider-Signature");
    }

    @Test
    void acceptsValidSignatureOverExactRawBody() {
        var result = authenticator(1024).authenticate("mail-provider",
                Map.of("x-provider-signature", List.of(signature(NOW, BODY))), BODY, NOW);
        assertEquals("mail-provider", result.providerId());
        assertEquals(NOW, result.signedAt());
    }

    @Test
    void rejectsModifiedBody() {
        byte[] changed = BODY.clone();
        changed[0] ^= 1;
        assertThrows(InvalidEmailWebhookException.class, () -> authenticator(1024).authenticate(
                "mail-provider", Map.of("X-Provider-Signature", List.of(signature(NOW, BODY))), changed, NOW));
    }

    @Test
    void rejectsStaleTimestampEvenWhenSignatureIsValid() {
        Instant old = NOW.minus(Duration.ofMinutes(6));
        assertThrows(InvalidEmailWebhookException.class, () -> authenticator(1024).authenticate(
                "mail-provider", Map.of("X-Provider-Signature", List.of(signature(old, BODY))), BODY, NOW));
    }

    @Test
    void rejectsAmbiguousDuplicateSignatureHeaders() {
        String valid = signature(NOW, BODY);
        assertThrows(InvalidEmailWebhookException.class, () -> authenticator(1024).authenticate(
                "mail-provider", Map.of("X-Provider-Signature", List.of(valid, valid)), BODY, NOW));
    }

    @Test
    void rejectsOversizedPayloadBeforeSecretResolution() {
        var verifier = new HmacSha256EmailWebhookAuthenticator(id -> {
            fail("secret resolver must not run for oversized body");
            return SECRET.clone();
        }, Duration.ofMinutes(5), 4, "X-Provider-Signature");
        assertThrows(InvalidEmailWebhookException.class, () -> verifier.authenticate(
                "mail-provider", Map.of(), BODY, NOW));
    }

    @Test
    void rejectsUnknownProviderIdentifier() {
        assertThrows(InvalidEmailWebhookException.class, () -> authenticator(1024).authenticate(
                "../tenant", Map.of("X-Provider-Signature", List.of(signature(NOW, BODY))), BODY, NOW));
    }

    private static String signature(Instant timestamp, byte[] body) {
        try {
            String seconds = Long.toString(timestamp.getEpochSecond());
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET, "HmacSHA256"));
            mac.update(seconds.getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) '.');
            return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }
}
