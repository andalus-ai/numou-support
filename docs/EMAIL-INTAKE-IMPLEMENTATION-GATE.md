# Email intake implementation gate (M2.11)

## Shared inbox transaction semantics

The shared Numou Core contract deliberately separates inbox arrival/claim from domain completion:

- `InboxStorePort` records an arrival and acquires/reclaims a token-fenced lease through the shared Reliability PostgreSQL adapter. Its current implementation uses the reactive Vert.x pool. Arrival and claim are short, independent operations; they do not need to share the Support ticket transaction.
- `JdbcInboxCompletionPort.markHandled(Connection, eventId, claimToken)` completes the claim on a caller-owned JDBC connection. This completion **must** share the transaction with the consumer's database mutation. It does not acquire, commit, roll back, or close a connection.
- The tenant-qualified event key is `<resolved-tenant-uuid>:<provider-message-id>`. Tenant authority must come from authenticated provider/runtime routing, not email headers or body content.

A lease token remains valid after its timestamp expires unless a competing claimant has replaced it. The completion adapter fences by the current token; a false result must abort the Support transaction.

## M2.8–M2.11 implementation

The Support adapter now has reusable transaction-bound primitives:

- `SupportJdbcTransaction.execute(SqlWork)` opens one JDBC connection inside a JTA transaction, runs blocking work on the Quarkus worker pool, requires auto-commit to be disabled, and closes only the logical connection handle. JTA owns commit/rollback.
- `JdbcTicketRepository.saveNew(Connection, Ticket)` and `save(Connection, Ticket, expectedVersion)` persist ticket rows/comments using the caller's connection. Existing `TicketRepository` methods remain available and keep their current API.
- `JdbcSupportEventPublisher.appendWithinTransaction(Connection, events)` appends the Support outbox events and aggregate sequence using the caller's connection. Existing `EventPublisher.publish` remains available for current handlers.
- `SupportInboxCompletion` delegates to the shared Core `JdbcInboxCompletionPort` SPI. The SPI is an optional adapter dependency; the host must compose the shared Numou Reliability adapter when enabling inbound consumers.
- No Support-local inbox table, inbox SPI, broker API, or transaction API was introduced.

The connection-taking methods are adapter-internal implementation primitives. Do not leak `java.sql.Connection` into `support-application` or `support-domain`.

## Transaction integration test

`SupportJdbcTransactionTest` exercises the success and forced-rollback paths with PostgreSQL Testcontainers. It uses the shared Core `JdbcInboxCompletionAdapter` implementation and the same connection for:

1. inserting a Support ticket;
2. appending its Support outbox event and aggregate sequence; and
3. marking the shared inbox event handled.

The success case expects all three effects to commit. The rollback case throws after inbox completion and expects the ticket, outbox row, aggregate sequence, and inbox handled-state update all to roll back. The test is added but has not yet been executed in this environment.

## M2.11 implementation

- SharedInboxEmailIdempotency uses Core InboxStorePort after verified route resolution and derives a tenant-qualified key from the route tenant plus normalized provider Message-ID.
- EmailToTicketService passes the claim token to the claim-aware TicketGateway methods.
- JdbcEmailTicketGateway completes the claim through Core JdbcInboxCompletionPort on the same connection as ticket/comment, thread-reference, outbox, and aggregate-sequence persistence.
- Completed duplicates short-circuit; live claim contention is retryable; false/stale completion aborts the transaction; failed processing releases only its own claim.
- The shared Reliability ports are optional at host composition but the email path fails closed if they are absent.

## M2.12 authenticated webhook boundary

- `InboundEmailWebhookService` authenticates the untouched raw body before invoking a provider-specific decoder, then delegates to the M2.11 tenant-routing/shared-inbox workflow.
- `EmailWebhookAuthenticator` and `ProviderEmailDecoder` are replaceable application ports; no provider SDK or vendor payload is embedded in the Support domain.
- `HmacSha256EmailWebhookAuthenticator` supports only the explicitly documented timestamp-dot-body HMAC-SHA256 format. It enforces a configurable body limit and timestamp tolerance, rejects ambiguous signature headers, requires at least 256-bit secret material, compares MACs in constant time, and zeroes the resolver-owned key bytes.
- The generic HMAC format is not asserted to match any named provider. Provider-specific signature canonicalization, event envelope, MIME decoding, key rotation, and attachment download remain the provider adapter's responsibility.
- The webhook service is an application boundary only; no public HTTP endpoint is enabled until a concrete provider and its authentication/decoder contract are selected and wired.

## Remaining work before provider intake

1. Execute the Java 21 / Quarkus 4 PostgreSQL tests, including shared inbox completion, duplicate delivery, cross-tenant identical Message-ID isolation, stale claim-token fencing, rollback, and crash-after-commit redelivery.
2. Select a concrete provider and implement its exact signature/replay rules, key rotation, payload/MIME decoder, HTTP endpoint wiring, and acknowledgement only after the M2.11 transaction completes.
3. Verify shared Document/Asset upload and malware-scanning contracts before accepting attachments; enforce MIME nesting, part-count, decoded-size, filename, content-type, and archive-expansion limits.
4. Define queue assignment persistence and verified explicit ticket-token behavior before exposing those features.

Production provider intake remains disabled until those steps and provider-backed tests pass.

## Dependency composition

- `numou-reliability-spi` is the lightweight shared contract dependency used by the Support adapter bridge.
- `numou-reliability-adapter` is test-scoped here to exercise the actual Core PostgreSQL completion implementation.
- A deployed Support host must include the shared Reliability adapter and its migrations/configuration when it composes the inbox completion bridge for inbound consumers. The bridge is a plain adapter helper, not an unconditional CDI bean, so deployments without inbound intake do not require a Reliability runtime bean.

## Validation status

The PostgreSQL integration tests and HMAC verifier unit tests are added but not executed. No Maven build, Testcontainers run, or CI verification is claimed. M2.11 transaction verification and a provider-specific M2.12 adapter remain required before enabling production intake.
