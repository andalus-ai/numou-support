# Provider-neutral inbound email webhook HTTP boundary

## Endpoint

- `POST /api/v1/support/email/webhooks/{providerId}`
- Accepts the provider's raw request body and all request headers.
- Returns `202 Accepted` only after the existing email workflow completes, including shared inbox completion on the same JDBC transaction as ticket/thread/outbox writes.
- Returns `503 Service Unavailable` with `Retry-After: 5` for live shared-inbox claim contention so the provider can retry.
- Returns `401 Unauthorized` for provider authentication failures and `400 Bad Request` for invalid authenticated payloads.
- Other unexpected processing failures remain 5xx; do not acknowledge them as success.

## Host composition and default-off behavior

The endpoint is disabled by default using `numou.support.email.webhook.enabled=false`. A host must explicitly enable it and provide one `InboundEmailWebhookService` bean. That service must be composed with a concrete provider authenticator and decoder plus the tenant routing, shared Numou Reliability inbox, and transactional Support ticket gateway. If no service is composed, the endpoint fails closed with 503.

The provider ID in the path is an exact, case-sensitive selector in the host-composed `EmailWebhookProviderRegistry`. Each registered `EmailWebhookProvider` binds one authenticator and one decoder; the service never shares a verifier/parser pair across provider IDs. Unknown or malformed IDs fail closed before authentication or decoding. Duplicate registrations and an empty registry are rejected at startup. The provider ID is not tenant identity and must never select a tenant directly.

## Processing order

1. HTTP runtime enforces the maximum request size.
2. Application service rejects empty or oversized bodies before invoking the authenticator.
3. The service snapshots request headers and clones raw bytes.
4. The registry resolves the exact configured provider ID. Its paired provider authenticator verifies the exact raw bytes, timestamp/replay window, and configured provider identity.
5. Only that same registered provider's decoder parses the authenticated JSON or MIME body and creates normalized `InboundEmail` plus References metadata.
6. Existing email workflow resolves the recipient to a verified tenant route, then uses shared `InboxStorePort` and the claim-aware JDBC gateway.
7. HTTP 202 is returned only after the workflow completes; failed or busy processing remains retryable.

Never parse or trust provider payload fields before signature verification. Never derive Support-originated provenance from a caller-controlled header. A provider decoder may set `InboundEmail.supportOriginated` only from authenticated provider/runtime metadata.

## Limits and privacy

The default HTTP request-body ceiling is 2 MiB. The application service also applies a configurable-by-composition byte ceiling before authentication/decoding. Do not increase limits without reviewing ingress proxy limits, memory pressure, parser behavior, and denial-of-service controls. Attachments are not yet supported; future attachment handling must use shared Document/Asset upload and malware-scanning boundaries rather than storing binaries in ticket records.

Do not log raw bodies, signatures, authorization headers, MIME content, or attachment bytes. Log provider ID, request correlation ID, and safe failure category only.

## Production gate

This is a transport seam and provider-isolation registry, not a concrete provider integration. Production remains disabled until a provider is selected and its official signature canonicalization, timestamp rules, event/payload format, MIME handling, secret rotation, retry/ack behavior, and provider-backed contract tests are implemented. Execute the Java 21 / Quarkus 4 build and PostgreSQL shared-inbox transaction tests before enabling any deployment.
