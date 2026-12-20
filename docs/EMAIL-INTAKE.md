# Email-to-ticket intake contract (M2.6)

## Scope and current status

Support already has an application-level email-to-ticket orchestration service and ports for routing, thread lookup, requester resolution, ticket mutation, and idempotency. This milestone hardens that application contract and adds focused tests.

It does **not** add a production email provider adapter, durable email inbox implementation, MIME/attachment parser, or a verified end-to-end channel deployment. The existing ports must be composed with the shared Numou reliability inbox before production intake is enabled.

## Processing order

1. The channel adapter validates provider authentication/signature and normalizes the inbound message.
2. It supplies a stable provider Message-ID and trusted origin provenance. Raw headers are untrusted input.
3. Support resolves the recipient to an `EmailRoute`; the route supplies the authoritative tenant and queue.
4. The idempotency boundary receives both the resolved route and stable Message-ID.
5. Only a newly claimed message may perform thread lookup and ticket mutation.
6. A matching thread receives a public reply; otherwise the requester is resolved and a ticket is created.
7. The provider delivery is acknowledged only after the durable ticket mutation and inbox completion have committed.

## Tenant-scoped idempotency

The production `EmailToTicketPorts.Idempotency` adapter must use the shared Numou Core inbox contracts. Its logical key must include the route tenant and provider Message-ID, for example:

`<route-tenant-uuid>:<provider-message-id>`

Do not deduplicate solely by Message-ID across all tenants. Do not trust a tenant identifier supplied in the email body, headers, or arbitrary provider payload. The resolved route is the tenant authority, and the adapter must ensure that it matches verified channel routing metadata.

For JDBC ticket persistence, use the shared `InboxStorePort` for arrival/claim and `JdbcInboxCompletionPort` for completion on the same caller-owned connection/transaction as the ticket mutation. A failed or stale completion must roll back the ticket mutation. Acknowledge the provider only after commit. See [Inbound Idempotency](INBOUND-IDEMPOTENCY.md).

## Outbound-loop protection

The `X-Numou-Support` header is caller-controlled and cannot prove that a message originated from Support. `InboundEmail.supportOriginated` is therefore a separate provenance field. Only a trusted channel adapter may set it after verifying authenticated provider/runtime metadata. The compatibility constructor defaults it to `false`; a raw header alone never suppresses intake.

Do not use sender address, display name, subject, or an arbitrary custom header as proof of Support origin.

## Privacy and safety

- Keep provider credentials and signature material outside the application domain.
- Do not log message bodies, full headers, attachment content, or provider exception messages.
- Enforce tenant-scoped thread lookup and requester resolution.
- Public email replies must remain public comments; internal notes must never be created from inbound email.
- Attachment parsing, malware scanning, size limits, retention, and Document/Asset integration require a separate explicit milestone.
- Preserve the original provider Message-ID across retries; do not generate a new ID for redelivery.

## Validation

M2.6 application tests cover new-ticket orchestration, existing-ticket reply routing, duplicate short-circuit behavior, trusted outbound-origin handling, and immutable normalized headers.

Before production enablement, add adapter/integration tests for provider authentication, tenant routing, shared inbox claims, duplicate delivery, cross-tenant isolation, atomic ticket/inbox commit, crash-after-commit redelivery, and provider acknowledgement ordering. Until then, email intake remains an application capability contract, not a verified production channel.
