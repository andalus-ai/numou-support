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

## Remaining work before provider intake

1. Execute the Java 21 / Quarkus 4 PostgreSQL tests, including shared inbox completion, duplicate delivery, cross-tenant identical Message-ID isolation, stale claim-token fencing, rollback, and crash-after-commit redelivery.
2. Add authenticated provider webhook handling, signature/replay validation, trusted outbound provenance, MIME/attachment parsing, and provider acknowledgement only after commit.
3. Define queue assignment persistence and verified explicit ticket-token behavior before exposing those features.

Production provider intake remains disabled until those steps and provider-backed tests pass.

## Dependency composition

- `numou-reliability-spi` is the lightweight shared contract dependency used by the Support adapter bridge.
- `numou-reliability-adapter` is test-scoped here to exercise the actual Core PostgreSQL completion implementation.
- A deployed Support host must include the shared Reliability adapter and its migrations/configuration when it composes the inbox completion bridge for inbound consumers. The bridge is a plain adapter helper, not an unconditional CDI bean, so deployments without inbound intake do not require a Reliability runtime bean.

## Validation status

The PostgreSQL integration tests are added but not executed. No Maven build, Testcontainers run, or CI verification is claimed. M2.11 remains a draft until the integrated workspace confirms shared Reliability composition and the transaction tests pass.


## M2.13 provider-neutral HTTP boundary

The API module now exposes `POST /api/v1/support/email/webhooks/{providerId}`. It is deliberately provider-neutral and disabled by default. The host must compose exactly one `InboundEmailWebhookService` with a provider-specific authenticator, decoder, routing, shared inbox, and ticket gateway before enabling it.

The application boundary rejects empty/oversized bodies before authentication, snapshots headers and body bytes, authenticates the exact raw bytes before decoding, then delegates to the existing email workflow. The REST endpoint returns 202 only after that workflow completes; live inbox-claim contention returns 503 with `Retry-After`, invalid signatures return 401, and invalid authenticated payloads return 400. Other processing failures remain server errors so providers can retry.

The HTTP runtime has a 2 MiB request-body ceiling by default. Hosts may override this deliberately after reviewing gateway and parser limits. MIME parsing, attachment storage/scanning, provider-specific canonicalization, secret rotation, and provider acknowledgement interoperability remain out of scope until a provider is selected. Do not infer that the generic endpoint is production-ready merely because it is routable.

The new application tests cover authentication-before-decoding, defensive raw-body copies, oversized-body rejection, and no decoding after authentication failure. They have been added but not executed.
