# Inbound email webhook security boundary (M2.12)

## Scope

M2.12 adds a provider-neutral application boundary and a reusable HMAC-SHA256 authenticator. It deliberately does not claim compatibility with a named provider: providers differ in signature canonicalization, event envelope shape, raw-MIME delivery, retry semantics, and attachment download APIs. A provider-specific adapter must implement the application authenticator and decoder contracts when its exact protocol is selected.

## Processing order

1. The host receives the untouched request body bytes and headers. Enforce request-size limits at the reverse proxy as well as in the verifier.
2. Verify the provider identifier, exactly one signature header, timestamp freshness, and HMAC over the exact raw bytes.
3. Only after successful authentication, invoke the provider decoder. The decoder may parse a provider JSON envelope or raw MIME, but must not treat caller-controlled headers as trusted outbound provenance.
4. Convert the provider payload into the normalized InboundEmail contract and pass it to EmailToTicketService.
5. Existing processing resolves the recipient to a tenant route, then uses the shared Reliability inbox claim and the same-transaction completion path from M2.11.
6. The HTTP adapter must return success to the provider only after the CompletionStage completes successfully. A live shared-inbox claim or processing failure must produce a retryable non-success response.

## Reusable HMAC scheme

HmacSha256EmailWebhookAuthenticator supports one explicit generic signing format:

    X-Provider-Signature: t=<unix-seconds>,v1=<64-hex-characters>

The expected digest is HMAC-SHA256(secret, ASCII(timestamp) + "." + exactRawBody). The verifier:
- rejects unknown/malformed provider identifiers;
- rejects empty or oversized bodies before resolving secrets;
- requires exactly one configured signature header value;
- enforces a configurable positive timestamp tolerance;
- requires at least 256-bit secret material;
- compares digests with MessageDigest.isEqual;
- zeroes the resolver-owned secret byte array after computing the digest.

The secret resolver must return a fresh byte array per verification. Store provider secrets in the host's secret manager/KMS integration; never commit them, log them, expose them in config dumps, or use a tenant identifier supplied by the payload to select them.

This scheme is not automatically compatible with Stripe, SendGrid, Mailgun, SES, Postmark, Resend, or any other provider. Implement that provider's documented canonicalization and key-rotation rules in its own adapter, with provider-backed signature fixtures.

## Replay and idempotency

Timestamp tolerance limits the replay window but does not itself provide nonce uniqueness. M2.11 shared inbox idempotency uses the verified route tenant plus normalized provider Message-ID, and completes on the same JDBC transaction as Support state. A provider adapter must preserve the stable provider Message-ID and must not acknowledge until that transaction commits.

## MIME and attachments

The ProviderEmailDecoder is the provider-specific parsing seam. It must enforce MIME nesting, decoded-size, part-count, filename, content-type, and archive-expansion limits; reject malformed encodings safely; and never fetch arbitrary attachment URLs from untrusted payload fields. Attachment persistence is not included in this milestone because the exact shared Document/Asset upload contract and selected provider transport have not yet been verified. Do not store raw attachment bytes in ticket comments or logs.

## Production gate

Still required before enabling provider intake:
- choose a concrete provider and implement its exact signature/replay verification;
- implement its authenticated payload/MIME decoder and attachment handoff through shared Document/Asset contracts;
- provide tenant-safe provider secret resolution and key rotation;
- wire the HTTP resource and map invalid signatures to 401/403, malformed payloads to 400, live claims/transient processing to retryable 5xx, and success only after DB commit;
- add provider-backed contract tests for signatures, key rotation, duplicate deliveries, retries, malformed MIME, size limits, attachment safety, tenant isolation, and crash-after-commit redelivery.

Production email intake remains disabled until these gates and the M2.11 PostgreSQL transaction tests pass in the integrated Quarkus 4 workspace.
