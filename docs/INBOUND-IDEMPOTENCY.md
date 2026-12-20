# Support inbound event idempotency contract (M2.5)

## Status

This document aligns future Support channel/event consumers with Numou Core's shared reliability inbox. It does **not** claim that Support currently has a production inbound event consumer or that broker delivery is exactly once.

## Ownership

- Use the shared Numou reliability contracts: `InboxStorePort` for arrival, duplicate checks, and token-fenced claims; `JdbcInboxCompletionPort` when a JDBC domain mutation and inbox completion must commit atomically.
- Do not create a Support-local inbox table, inbox SPI, idempotency store, or competing retry engine.
- Support owns the business decision and domain mutation. The shared reliability capability owns inbox persistence and claim/completion mechanics.
- Keep transport-specific acknowledgement and offset management in the host-selected transport adapter.

## Event identity and tenant isolation

The shared inbox schema does not have an independent tenant column. Every Support consumer must therefore use a tenant-qualified event key consistently for arrival, lookup, claim, release, and completion:

`<verified-tenant-uuid>:<producer-event-id>`

Resolve tenant identity from authenticated transport/runtime context. Compare it with the tenant in the shared event envelope before processing. Never derive tenant authority from payload data alone. Reject missing, malformed, or mismatched tenant context before any domain write.

The producer event ID is the stable deduplication identity. Do not generate a new ID for retries or redeliveries. Do not deduplicate globally by event ID without tenant qualification.

## Required processing sequence

1. Validate the envelope, event type/version, verified tenant context, and event ID.
2. Build the tenant-qualified event key.
3. Record arrival and acquire a claim through `InboxStorePort`; treat an already-handled event as a successful no-op.
4. Begin the domain JDBC transaction with auto-commit disabled.
5. Revalidate authoritative tenant/resource context and apply the Support domain mutation.
6. Call shared `JdbcInboxCompletionPort.markHandled(connection, eventKey, claimToken)` on the **same connection**.
7. If completion returns `false`, roll back the domain transaction; the claim is missing, handled, or superseded.
8. Commit once. The domain mutation and inbox handled state become visible together.
9. Acknowledge the broker delivery only after the database transaction commits.

The caller owns the JDBC connection and transaction. The shared completion adapter must not acquire, close, commit, or roll back it. Do not use the reactive `InboxStorePort.markHandled` after a separate domain commit for JDBC consumers; that leaves a crash window between the two commits.

## Delivery and side effects

- Delivery remains at-least-once. The inbox makes a consumer's database effect replay-safe; it does not provide exactly-once broker delivery.
- A crash after database commit but before broker acknowledgement must be safe: redelivery sees the handled inbox receipt and does not repeat the domain mutation.
- A crash before commit must leave both the domain mutation and inbox completion uncommitted; redelivery can retry.
- External side effects (email, webhooks, provider calls, other broker publication) are not part of the inbox transaction. Record follow-up intents in the Support outbox and deliver them asynchronously.
- Keep consumer handlers bounded and retry-safe. Classify permanent schema/validation failures separately from transient infrastructure failures; do not retry poison messages forever.
- Do not log payloads, message bodies, attachment contents, credentials, or provider exception messages.

## Operational and test gates

Before enabling a Support inbound event/channel consumer in production, add integrated tests proving:

- duplicate delivery for the same tenant/event key applies one domain mutation;
- the same producer event ID in two different tenants remains isolated;
- tenant mismatch and missing verified tenant context are rejected;
- stale claim tokens cannot complete a superseded event;
- domain mutation and inbox completion roll back together;
- a crash after database commit but before broker acknowledgement is harmless on redelivery;
- broker acknowledgement occurs only after commit;
- follow-up external effects are emitted through the transactional outbox.

The shared Core PostgreSQL inbox adapter tests are not a substitute for Support consumer integration tests. Run them together with Support's PostgreSQL/JTA tests in the integrated Numou workspace. Until those tests and a real transport composition pass, keep the Support relay disabled and do not advertise end-to-end delivery as verified.
