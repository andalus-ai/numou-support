# Support Outbox Delivery Contract (M2.4)

## Scope

The Support outbox is the durable boundary between a committed Support command and downstream delivery. The command transaction writes the aggregate state and its outbox rows together. A relay reads committed rows later; it must never publish from inside the command transaction.

The relay now publishes through Numou Core's transport-neutral `EventPublisherPort` and `EventEnvelope` contracts. A deployment selects its real transport adapter (for example, the optional Kafka adapter) in its composition root. Support does not depend directly on Kafka, RabbitMQ, or an in-process bus.

## Delivery guarantees

- **At least once**, not exactly once. A crash after broker acceptance but before the database acknowledgement can cause redelivery.
- Consumers must deduplicate by immutable `event_id` and persist the deduplication marker in the same transaction as their side effect.
- Preserve per-aggregate ordering where the downstream contract requires it. Do not claim that a global `SKIP LOCKED` batch query preserves ordering for an aggregate.
- Include `tenant_id`, `event_id`, `aggregate_type`, `aggregate_id`, `aggregate_sequence`, `event_type`, `schema_version`, `occurred_at`, and the JSON payload in the published envelope.
- Never derive tenant identity from an untrusted payload field; use the persisted outbox row.

## Lease and fencing protocol

A claim operation must be one database transaction:

1. Select eligible rows with `published_at IS NULL`, `dead_lettered_at IS NULL`, `available_at <= clock_timestamp()`, and `attempts < max_attempts`.
2. Lock candidates using `FOR UPDATE SKIP LOCKED` with a bounded batch size.
3. Update each row with a fresh, unpredictable `claim_token`, increment `lease_generation` and `attempts`, and set `claimed_until`.
4. Commit the claim before network I/O.

Every completion mutation must compare **both** `event_id`, `claim_token`, and `lease_generation`. A zero-row update means the worker's lease is stale and it must not retry the acknowledgement using a newer token.

A worker may acknowledge only its own current lease. Acknowledge by setting `published_at` and clearing `claim_token` / `claimed_until` in one conditional update. A failed or expired lease must not block a later worker from reclaiming the same row. Later rows for the same aggregate remain blocked until the earlier row is acknowledged.

## Per-aggregate ordering (M2.3)

Every outbox row has a positive `aggregate_sequence`, unique within `(tenant_id, aggregate_type, aggregate_id)`. The publisher allocates the sequence by atomically incrementing `support_outbox_aggregate_sequence` inside the same JTA transaction as the aggregate write and outbox insert. The sequence cursor row serializes concurrent appends for one aggregate without introducing a global lock. A rolled-back command also rolls back its sequence allocation. Event-ID deduplication may leave harmless sequence gaps; consumers must use the sequence for ordering, not assume it is contiguous.

The claim query only selects an event when no lower-sequence event for that aggregate remains unpublished. This applies even when the earlier event is leased, waiting for retry, or dead-lettered. A dead-letter therefore blocks the aggregate stream until an operator replays and the event is successfully published; this is deliberate fail-closed ordering, not a global queue stop. Other aggregates remain eligible.

Migration V4 backfills existing rows deterministically by `created_at, event_id`, creates the unique aggregate-sequence index, and seeds the sequence cursor. The original causal order of legacy rows cannot be reconstructed because earlier schema versions did not persist it.

## Shared event transport and relay (M2.4)

`SupportOutboxRelay` claims one row at a time and publishes it through the shared `EventPublisherPort`. The scheduled worker is Quarkus-managed, skips overlapping ticks, and is disabled by default (`numou.support.outbox.relay.enabled=false`). It validates a bounded batch size and lease duration, requires exactly one publisher when enabled, waits for publisher completion before acknowledging, and uses the existing capped full-jitter retry policy on failures. The relay is at-least-once: broker acceptance followed by process failure before database acknowledgement can redeliver the same event ID.

The public payload is `SupportTicketBusinessEvent`, versioned from the persisted `schema_version`. It carries the original event type/data plus aggregate type, aggregate ID, and aggregate sequence. The envelope carries the persisted event ID, tenant ID, and occurred-at timestamp. The current outbox schema does not persist actor, participant, correlation, causation, or trace context; those fields are intentionally null rather than fabricated. If those context fields become requirements, persist them transactionally in a future schema migration.

A host that selects Numou Kafka must include the optional `numou-event-adapter-kafka`, provide a production `EventTypeRegistry` mapping `support.ticket-created`, `support.ticket-assigned`, `support.ticket-comment-added`, and `support.ticket-status-changed` to `SupportTicketBusinessEvent` (schema version 1), and configure exactly one real `EventPublisherPort` plus the shared JSON serializer. Do not register the deprecated fail-closed Kafka placeholder or an in-memory publisher in a production relay composition. Keep the Support relay disabled until the integrated workspace verifies the actual publisher, serializer registry, Kafka broker acknowledgement, retry/DLQ configuration, and consumer inbox idempotency.

The worker is deliberately serial within one process and claims only one event per iteration, preserving the per-aggregate order contract and avoiding long-lived batch leases. Multiple replicas can compete through PostgreSQL `SKIP LOCKED`; increase throughput only after measuring broker latency and verifying lease sizing.

## Retry and dead-letter policy

- The claim increments `attempts`; the configured `max_attempts` is bounded to 1–100.
- On a transient failure, clear the lease and set `available_at` using capped exponential backoff with full jitter. `SupportOutboxRetryPolicy` implements a transport-independent delay calculation; the future relay supplies `now + delay` to the lease repository. The calculation does not belong in SQL.
- Persist a bounded, sanitized `last_error` and `last_error_at`. Do not persist credentials, tokens, full HTTP headers, or unredacted payloads.
- When the current attempt reaches `max_attempts`, clear the lease and set `dead_lettered_at` plus a sanitized `dead_letter_reason`.
- Do not silently discard poison events. Dead-letter state must be observable and alertable.

## Replay and audit

Replay is an operator action, never an automatic retry shortcut. It must:
- require tenant-scoped authorization and a non-empty reason;
- record operator identity, tenant, event ID, timestamp, and reason in an append-only audit record;
- increment `replay_count` and set `last_replayed_at`;
- clear terminal delivery state and schedule the event for a new claim without changing its immutable event identity or payload.

The audit record and replay state change must commit atomically. Replay must not allow an operator to change tenant ownership, event type, aggregate identity, or payload. Migration V3 adds an append-only audit table enforced by a database trigger. `JdbcSupportOutboxReplayRepository` scopes the transition by tenant and event, records the verified operator ID and mandatory reason in the same SQL statement, resets the attempt budget, and leaves the event identity and payload untouched. The application caller remains responsible for verifying the operator's tenant membership and explicit outbox-replay permission before invoking the adapter; the repository does not grant or infer authorization.

## Required validation before enabling the worker

1. PostgreSQL integration tests with two concurrent claimers prove no simultaneous active lease for the same event.
2. A stale worker cannot acknowledge or reschedule an event after another worker has reclaimed it.
3. Crash-after-broker-acceptance test proves the documented at-least-once behavior and consumer deduplication contract.
4. Retry tests cover jitter bounds, max attempts, lease expiry, poison events, and dead-letter transition.
5. Replay tests prove tenant authorization, mandatory reason, immutable payload, audit atomicity, and replay count.
6. A Quarkus/PostgreSQL JTA rollback test proves ticket mutation and outbox append roll back together, including the worker-thread JDBC append.
7. The Quarkus integration test uses a real PostgreSQL container and an explicit JTA transaction, invokes the publisher (whose JDBC work runs on the worker pool), rolls back, and verifies both ticket and outbox rows are absent. Test execution is still required before treating this as proven.

## Current implementation boundary

The schema has `claim_token`, `claimed_until`, `attempts`, `available_at`, `published_at`, and `dead_lettered_at`. Migration V2 adds a monotonic lease generation, bounded per-event attempt limit, error metadata, and replay counters. Migration V4 adds a unique per-aggregate sequence and the transactional sequence cursor.

The current repository now annotates the JDBC outbox publisher with `@Transactional` so it joins the caller's JTA transaction (or starts one when invoked independently), while keeping blocking JDBC work off the event loop. A Quarkus/PostgreSQL integration test now exercises rollback across the worker-pool boundary; it has been added but not executed. The repository provides a PostgreSQL lease repository for bounded, per-aggregate ordered claims, lease-fenced acknowledgement, retry release, and dead-letter transition; a capped full-jitter retry policy; tenant-scoped replay persistence with append-only audit evidence; and an application replay use case requiring the dedicated `support.outbox.replay` permission through shared Identity effective permissions. The command accepts only event ID and reason; tenant/operator IDs come from the verified actor. Application unit tests cover denied replay and actor-derived identity. PostgreSQL Testcontainers/unit test execution remains pending. The shared Numou `EventPublisherPort` relay and Quarkus-managed opt-in scheduler are now implemented. The actual transport adapter and serializer registry are supplied by the host composition; no Kafka dependency is forced into Support. The relay remains disabled by default. Do not enable it until the integrated workspace verifies the selected real publisher, PostgreSQL tests, JTA rollback, broker acknowledgement, retry/DLQ behavior, and consumer inbox idempotency.
