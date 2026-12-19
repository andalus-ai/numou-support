# Email ticket gateway (M2.10)

## Transaction boundary

`JdbcEmailTicketGateway` implements the existing application `TicketGateway` port. Both create and public-reply operations execute through `SupportJdbcTransaction.execute` and pass the same caller-owned JDBC connection to all participating adapter methods.

Create transaction:
1. Insert the tenant-scoped Support ticket.
2. Register the inbound Message-ID in the tenant-qualified thread-reference table.
3. Append the ticket-created domain event(s) to the transactional outbox.
4. Commit through the JTA transaction manager.

Public reply transaction:
1. Load the ticket by both verified route tenant and ticket ID on the same connection.
2. Add a public comment with external-channel authorship.
3. Perform optimistic version-checked ticket update and insert the comment.
4. Register the inbound Message-ID.
5. Append ticket-comment event(s) to the transactional outbox.
6. Commit through JTA.

Any failure rolls back all database effects in that operation. Message-ID collisions fail closed.

## External authorship

`TicketComment` now supports exactly one author form:
- `authorId`: authenticated internal Identity user.
- `externalAuthor`: external channel attribution (email address for this adapter).

External author attribution is not an Identity principal, permission, tenant membership, or proof of ownership. Public email replies are always persisted with `internal=false`. Existing internal comment construction remains source-compatible. V6 migration keeps legacy `author_id` values and adds a check requiring exactly one author representation.

## Explicit scope limits

- The shared Numou Reliability inbox claim/completion is **not yet wired** into this gateway transaction. The existing `Idempotency.processOnce` callback does not expose the verified claim token/transaction context needed to complete the shared inbox on this exact connection. M2.11 must evolve that orchestration rather than creating a Support-local inbox.
- Provider authentication, trusted outbound provenance, MIME/attachment parsing, and provider acknowledgement after commit remain unimplemented.
- `EmailRoute.queueCode` is validated but Support's current Ticket aggregate has no queue assignment field/port. This gateway does not pretend to assign the queue; queue persistence/routing remains a separate capability milestone.
- Thread references are used for tenant-safe lookup. Explicit ticket tokens remain rejected until a signed, expiring, tenant-bound verifier exists.

Production intake remains disabled until shared inbox completion, provider authentication/replay handling, queue semantics, and provider-backed integration tests are complete.
