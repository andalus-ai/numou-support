# Email thread correlation (M2.9)

Support stores RFC 5322 Message-ID correlations in its own bounded-context persistence, but the mapping is always tenant-qualified and points to an existing Support ticket through a composite foreign key.

## Contract

- Normalize a single Message-ID by trimming whitespace and optional surrounding angle brackets. Reject whitespace inside the identifier, nested angle brackets, blank values, and values longer than 998 characters.
- Keep Message-ID local-part/domain case intact; do not lowercase opaque provider identifiers.
- Resolve the newest resolvable entry in the References chain first. Every query includes the verified EmailRoute tenant.
- A Message-ID is immutable within a tenant: replaying it for the same ticket is idempotent; attempting to bind it to a different ticket fails closed.
- Record the incoming Message-ID in the same caller-owned JDBC transaction as ticket creation/reply, outbox append, and shared inbox completion. The helper refuses auto-commit connections.
- The same Message-ID may exist in another tenant without cross-tenant resolution.
- Explicit ticket tokens are deliberately rejected until a signed, expiring, tenant-bound token verifier is implemented. Never interpret an arbitrary token as a ticket UUID.

## Scope and remaining gates

M2.9 adds the migration and transaction-bound lookup/record primitives. It does not yet implement the email TicketGateway create/reply orchestration, an authenticated provider adapter, or provider acknowledgement. Public reply authorship also needs a domain-safe external participant representation; do not fabricate a UserId or use an internal agent identity for an email sender.

Production email intake remains disabled until ticket create/reply, shared inbox claim/completion, provider authentication, replay protection, and integrated PostgreSQL tests are all complete.
