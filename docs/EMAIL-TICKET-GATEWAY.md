# Email ticket gateway (M2.11)

## Shared inbox and tenant-qualified identity

SharedInboxEmailIdempotency uses Numou Core's InboxStorePort; Support does not define an inbox table or a second idempotency store. Recipient routing runs first, and the already-resolved EmailRoute.tenantId supplies the tenant component of the inbox key:

    <verified-route-tenant-uuid>:<normalized-provider-message-id>

The provider Message-ID is trimmed and normalized by removing one surrounding angle-bracket pair. Invalid, blank, whitespace-containing, or oversized identifiers fail closed. The tenant is never accepted from the email payload or a caller-controlled header.

The coordinator records arrival, checks the durable handled flag, and attempts a token-fenced claim:
- Already handled: return DUPLICATE_IGNORED without requester resolution, thread lookup, or ticket mutation.
- Live claim held by another worker: return EmailIntakeBusyException; the provider adapter must retry and must not acknowledge this delivery.
- Claim acquired: pass an immutable InboxClaim(eventId, claimToken) through application orchestration to the JDBC gateway.

## Atomic transaction

For both ticket creation and public reply, JdbcEmailTicketGateway uses one SupportJdbcTransaction.execute connection to:
1. Persist the tenant-scoped ticket/comment and optimistic version.
2. Append the resulting Support domain events to the transactional outbox.
3. Register the inbound Message-ID in the tenant-qualified thread-reference table.
4. Call the shared JdbcInboxCompletionPort.markHandled(connection, eventId, claimToken).
5. Commit through JTA only when the completion update returns true.

A false/stale completion or any persistence failure throws inside the transaction and rolls back ticket, comment, outbox, aggregate sequence, thread reference, and inbox handled-state together. The shared claim is released after a failed processing stage so a provider retry can acquire a fresh token. If the process crashes, the lease expires and a later delivery can claim again. Delivery remains at-least-once; this is not exactly-once processing.

The shared Core SPI intentionally separates reactive arrival/claim from JDBC completion. The tenant-qualified event key bridges those operations. Completion is performed on the exact JDBC connection that persists Support state; do not call reactive InboxStorePort.markHandled after a separate ticket commit.

## External authorship

TicketComment supports exactly one author form:
- authorId: authenticated internal Identity user.
- externalAuthor: external channel attribution (email address for this adapter).

External author attribution is not an Identity principal, permission, tenant membership, or proof of ownership. Public email replies are always persisted with internal=false. Existing internal comment construction remains source-compatible. V6 migration keeps legacy author_id values and adds a check requiring exactly one author representation.

## Host composition and operational gates

- Runtime composition must provide the shared InboxStorePort and JdbcInboxCompletionPort beans from Numou Reliability. Support uses optional CDI resolution and fails closed if either is absent; email intake must remain disabled until both are available.
- The existing test-scoped Reliability adapter is used only for integration verification; it is not a production runtime dependency.
- Provider authentication, trusted outbound provenance, MIME/attachment parsing, rate limits, and provider acknowledgement after commit remain unimplemented.
- EmailRoute.queueCode is validated but not persisted because the Ticket aggregate has no queue assignment capability.
- Explicit ticket tokens remain rejected until a signed, expiring, tenant-bound verifier exists.

Production email intake remains disabled until the host supplies the shared Reliability adapters, provider authentication/replay handling, queue semantics, and provider-backed integration tests.