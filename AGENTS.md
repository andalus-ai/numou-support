# AGENTS.md — Numou Support

## Mission
Implement a reusable Support bounded context. Keep it independently composable; do not turn it into CRM, an identity provider, a notification platform, or a channel-specific application.

## Before changing code
- Read this file, root README, relevant module README, and affected module POM.
- Inspect existing domain types, application ports/handlers, tests, and shared Numou Foundation contracts before introducing abstractions.
- Preserve package root `tech.kayys.numou.support`.
- Confirm parent/BOM versions and sibling-repository assumptions. Do not guess dependency coordinates or replace shared platform types with local duplicates.
- Prefer one coherent milestone/PR over many tiny PRs.

## Platform baseline
- Target Java 21 and Quarkus 4.0.1 for this repository.
- Keep the Quarkus platform BOM and Maven plugin on the same `quarkus.platform.version`.
- Use Quarkus REST artifacts (`quarkus-rest`, `quarkus-rest-jackson`); do not reintroduce the legacy `quarkus-resteasy-reactive*` coordinates.
- Use Jackson 3 packages (`tools.jackson.*`) for databind/core APIs. Jackson annotations remain under `com.fasterxml.jackson.annotation`.
- Do not add Jackson 2 artifacts or a standalone Jackson 2 Java Time module to runtime dependencies.
- Check Quarkus 4 migration notes for REST, Jackson, CDI, configuration, and test changes before adding platform APIs.
- The shared `numou-framework` parent and sibling artifacts must be aligned with the same Java/Quarkus baseline in the integrated workspace. A child BOM override alone does not prove workspace compatibility.

## Dependency direction
- `support-domain`: domain model and events only; no framework, transport, database, or adapter dependencies.
- `support-application`: use cases, policies, ports, command/query contracts; depend inward on domain and shared application abstractions.
- `support-api`: HTTP mapping only; delegate to application handlers and return explicit DTOs.
- `support-adapter`: implementations of application ports and runtime integration wiring.
- `bom`: dependency alignment only.
Never make domain depend on API, application, adapter, Quarkus, RESTEasy, Hibernate, or a channel SDK. Avoid cyclic module dependencies.

## Domain and data invariants
- Every ticket belongs to exactly one tenant. Repository reads/writes must carry tenant scope; global ID uniqueness is not authorization.
- Updates must include the aggregate version observed before the command. Persistence adapters must use an atomic tenant + ticket ID + expected-version predicate and surface stale writes as `TicketConcurrencyException`.
- Requester and agent references use shared Identity/Ecosystem value types where applicable. Do not copy Party, Participant, User, Organization, or Tenant models into Support.
- Keep internal notes distinct from requester-visible comments. Public projections must use an explicit allow-listed DTO. A comment author is exactly one of an authenticated internal `UserId` or an external channel attribution; never invent an Identity user for an email sender. External authorship is not an authorization identity.
- Enforce legal state transitions in the aggregate. Keep timestamps and version changes consistent with actual state changes.
- Domain events describe business facts. Use the shared Unit of Work boundary and append events to a durable outbox in the same database transaction as aggregate writes; never publish to a broker from the command transaction.
- JDBC persistence must run inside the configured JTA Unit of Work. Do not manually commit/rollback a connection enlisted in JTA, and do not move blocking JDBC work onto the event loop. For a workflow that must coordinate Support writes with shared inbox completion, use `SupportJdbcTransaction.execute` and pass its one caller-owned connection to every participating adapter method; never open a second connection inside that callback.
- Ticket rehydration must restore persisted state without raising new domain events. Persistence mappings must preserve comment visibility and never drop internal notes.
- An outbox append is not delivery. Add lease fencing, retry/backoff, dead-letter handling, replay audit, and consumer idempotency before claiming reliable delivery.
- Outbox ordering is scoped by tenant + aggregate type + aggregate ID. Allocate a monotonic sequence in the same JTA transaction as the aggregate write/outbox append; never infer causal order from timestamps.
- Relay claims must exclude an event while any lower-sequence event for the same aggregate remains unpublished, including leased, retrying, or dead-lettered events. A dead-letter blocks only its aggregate stream until replay and successful acknowledgement.
- Treat inbound email/webhook/event delivery as at-least-once. Require deduplication and replay-safe behavior before adding production channel adapters.
- Email intake idempotency must use Core `InboxStorePort` with the key `<verified-route-tenant-uuid>:<normalized-provider-message-id>`. Pass the successful claim token as an application `InboxClaim` to the JDBC gateway; complete it with `JdbcInboxCompletionPort.markHandled` on the same `SupportJdbcTransaction` connection as ticket/comment, thread reference, outbox, and aggregate-sequence writes. A handled duplicate may be acknowledged without processing; a live competing claim must fail retryably and must not be acknowledged. Release a claim after a rolled-back processing failure. Fail closed when either shared Reliability port is not configured. Never create a Support-local inbox.
- For email intake, resolve the recipient to a tenant-scoped `EmailRoute` before idempotency. Until a deterministic multi-recipient resolver exists, reject messages with anything other than one `To` recipient; never silently route using the first recipient. The `EmailToTicketPorts.Idempotency` implementation must use a tenant-qualified stable provider Message-ID and the shared Core inbox; JDBC ticket mutation and inbox completion must use the same caller-owned JDBC connection/transaction. See `docs/EMAIL-INTAKE.md` and `docs/EMAIL-INTAKE-IMPLEMENTATION-GATE.md`.
- Never trust `X-Numou-Support` or any caller-controlled header as proof of outbound origin. Only trusted channel/provider metadata may set `InboundEmail.supportOriginated`; the compatibility constructor defaults to external/untrusted.
- Email thread references must be stored in the tenant-qualified Support correlation table, point to a ticket through the composite tenant/ticket FK, and be recorded on the same caller-owned transaction connection as ticket/outbox/inbox effects. Resolve newest RFC References first; reject unverified explicit ticket tokens and never infer a ticket from a raw UUID. The JDBC email TicketGateway must use one `SupportJdbcTransaction` connection for ticket mutation, external comment authorship, Message-ID correlation, outbox append, and shared inbox completion. M2.11 implements this claim-aware path; keep provider intake disabled until its integrated tests and provider adapter are verified.
- For inbound event consumers, reuse Numou Core's `InboxStorePort` and `JdbcInboxCompletionPort`; do not create Support-local inbox tables or idempotency SPIs. Use a tenant-qualified key (`<verified-tenant-uuid>:<producer-event-id>`), resolve tenant from verified transport/runtime context, and compare it with the envelope.
- For JDBC consumers, record arrival/claim through the shared inbox, then perform the Support domain mutation and `JdbcInboxCompletionPort.markHandled` on the same caller-owned connection with auto-commit disabled. Roll back if completion returns false; acknowledge the broker only after commit. See `docs/INBOUND-IDEMPOTENCY.md`.
- The inbox provides replay-safe database effects, not exactly-once delivery. Put external side effects behind the transactional Support outbox.
- Avoid logging message bodies, attachments, or personal data. Define retention and redaction for new data-bearing features.

## Security
- Derive actor and tenant from verified security/identity context, never caller-controlled request fields.
- Fail closed for absent, ambiguous, inactive, cross-tenant identity or permission evidence.
- Check tenant membership and resource-specific authorization.
- Do not reveal ticket existence to unauthorized callers.
- Never map an arbitrary principal to a privileged agent, manager, or system actor.
- Never expose internal comments, private attachments, staff-only metadata, or audit details through portal DTOs.

## API and compatibility
- Keep external endpoints under an explicit version prefix.
- Validate IDs and payloads at the transport boundary; return stable error semantics.
- Do not expose persistence entities or aggregates from REST resources.
- Version integration events and public schemas before external consumers depend on them. Support's public ticket event wrapper must preserve event ID, tenant, aggregate identity/sequence, event type, schema version, and original payload. Do not fabricate actor/correlation/trace metadata that the persisted outbox does not contain.
- Prefer additive contract evolution; document breaking-change migrations.

## Testing
- Domain tests cover invariants and allowed/denied transitions.
- Application tests cover tenant isolation, ownership, authorization, idempotency, and failures.
- Adapter tests cover external mapping, transaction boundaries, retries, and replay.
- API tests prove caller-supplied tenant/requester IDs cannot override verified context and internal notes never leak.
- For inbound consumers, test duplicate delivery, cross-tenant key isolation, stale-token fencing, atomic domain/inbox rollback, crash-after-commit redelivery, and broker acknowledgement ordering.
- Add architecture tests for module dependency direction.
- Never claim build/test success unless actually executed with the required parent and dependencies.

## Implementation discipline
- Reuse shared Money, identifiers, clocks, events, transactions, tenant, and security abstractions. Do not create Support-local duplicates.
- Keep ports technology-neutral and adapters replaceable. For outbox delivery, consume the shared Numou `EventPublisherPort` / `EventEnvelope` contract; never introduce a Support-only broker API. Keep the scheduled relay disabled by default and require a single host-selected real transport publisher plus an explicit event-type registry before enabling it.
- Keep reactive operations non-blocking and cancellation-safe.
- Include migration/backward-compatibility notes for persistence or event changes. Legacy outbox rows without sequence metadata require deterministic backfill and must not be described as having their original causal order recovered.
- Update README and capability matrix when ownership or integration contracts change.

- Inbound email HTTP boundary is provider-neutral and host-composed: resolve the exact provider ID through `EmailWebhookProviderRegistry`, where each `EmailWebhookProvider` binds its own authenticator and decoder; authenticate exact raw request bytes before decoding, enforce the configured request-size limit, and acknowledge only after the shared-inbox/ticket transaction completes. Reject empty/duplicate provider registrations and unknown provider IDs. Keep `numou.support.email.webhook.enabled=false` by default; do not enable it until a concrete provider authenticator, decoder, secret lifecycle, and provider-backed tests are wired. See `docs/EMAIL-WEBHOOK-HTTP-BOUNDARY.md`.
