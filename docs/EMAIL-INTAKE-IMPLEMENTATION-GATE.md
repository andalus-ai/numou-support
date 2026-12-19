# Email intake implementation gate (M2.7)

## Decision

Do not add or enable a production email webhook/provider adapter until Support can atomically persist the ticket mutation and complete the shared Numou inbox entry. This milestone deliberately hardens the application boundary and records the concrete integration work still required. It does not claim that email intake is production-ready.

## Verified shared Core contract

The current Numou Core main branch exposes:

- InboxStorePort for durable arrival, handled lookup, lease claim, release, and token-fenced completion. Its operations return Mutiny Uni values.
- JdbcInboxCompletionPort.markHandled(Connection, eventId, claimToken) for transaction-bound completion. The caller owns the connection and transaction; auto-commit must be disabled. The adapter does not commit, roll back, close, or acquire a connection.
- The PostgreSQL PgInboxStore uses a reactive Vert.x Pool for arrival and claim operations. It does not accept a caller-owned JDBC connection for those operations.

The shared inbox key must remain tenant-qualified, for example <resolved-tenant-uuid>:<provider-message-id>. Tenant authority comes from authenticated provider/runtime routing, not message headers or body content.

## Verified Support integration gap

The current Support JdbcTicketRepository opens a connection internally with DataSource.getConnection() in each persistence operation and closes that handle when the operation completes. The application TicketRepository API does not accept a caller-owned connection or expose a transaction-bound persistence callback.

Consequently, the current EmailToTicketPorts.Idempotency callback alone cannot prove that:

1. the shared inbox claim token is current;
2. the ticket insert/update and public reply comment are persisted;
3. JdbcInboxCompletionPort.markHandled updates the inbox row on the same caller-owned JDBC connection; and
4. all of those effects commit or roll back together.

Do not assume that two independently acquired connections are the same connection merely because they use the same datasource or JTA transaction. The shared completion SPI explicitly requires a caller-owned connection.

## Provider capability check

The current numou-notification HTTP provider module contains outbound APNS, FCM, and Web Push delivery providers. It is not an inbound email/webhook adapter and must not be repurposed as one. No verified inbound email provider SPI or production email adapter was found in the inspected Support and Notification trees.

## M2.7 changes

- EmailToTicketService now rejects an inbound message unless exactly one To recipient is present. The previous implementation silently selected the first recipient, which could route a multi-recipient message to an unintended tenant or queue.
- A focused application test proves that a multi-recipient message is rejected before routing, idempotency, requester resolution, thread lookup, or ticket mutation.
- Contributor guidance and the capability matrix record the shared-inbox transaction gate.

This is intentionally fail-closed. Multi-recipient support can be added later through an explicit resolver that proves all accepted recipients map to one authorized tenant/queue policy; it must not be implemented by choosing an arbitrary first recipient.

## Required next implementation sequence

1. Introduce a transaction-bound Support persistence boundary that can pass one caller-owned JDBC connection through ticket creation/reply persistence and shared inbox completion. Keep JDBC types in the adapter; do not leak java.sql.Connection into the domain.
2. Reconcile the shared Reliability reactive arrival/claim API with the JDBC completion contract. If a single transaction across arrival/claim and Support mutation is required, extend/reuse a shared Core contract rather than adding a Support-local inbox or assuming the reactive pool shares the JDBC connection.
3. Ensure the Support outbox append participates in the same database transaction as the ticket mutation.
4. Add an authenticated provider adapter only after the transaction boundary is executable. Verify provider signature/authentication, replay windows, stable Message-ID extraction, recipient-to-tenant routing, trusted outbound provenance, and provider acknowledgement only after commit.
5. Add PostgreSQL Testcontainers coverage for duplicate delivery, cross-tenant identical Message-ID isolation, atomic ticket/inbox/outbox rollback, stale claim-token fencing, crash-after-commit redelivery, and acknowledgement ordering.
6. Keep provider intake disabled until the integrated Java 21 / Quarkus 4 workspace and provider-backed tests pass.

## Validation status

The application test was added but has not been executed in this environment. No Maven build, PostgreSQL Testcontainers run, provider integration, or CI verification is claimed. The PR remains a draft so the transaction design can be reviewed before any production adapter is introduced.
