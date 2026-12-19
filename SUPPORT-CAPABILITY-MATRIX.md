# Support Capability Matrix

This is the ownership and decomposition contract for `numou-support`. Support is a bounded context, not a synonym for CRM or a generic workflow engine.

## Capability ownership

| Capability | Support owns | External dependency / boundary | Status |
| --- | --- | --- | --- |
| Ticket lifecycle | Ticket, type, priority, status, waiting reason, assignment, resolution, closure | Shared Tenant, User, Participant identifiers | Foundation exists |
| Requester identity | Support requester role and stable Party/Participant reference | Identity + Ecosystem relationship resolution | Foundation exists |
| Agent identity and authorization | Support actor interpretation and resource policy | Identity membership, Security permissions, verified principal | Initial adapter exists |
| Comments and notes | Comment content, author reference, internal/customer visibility | Document/Asset for attachments later | Foundation exists |
| Knowledge base | Support knowledge article and publication semantics | Search/indexing and Document storage via ports | Minimal model exists |
| Portal API | Versioned ticket create/read contracts and safe DTOs | API gateway/runtime composition | Initial endpoints exist |
| Email intake | Email-to-ticket orchestration, tenant-scoped thread correlation, and external reply attribution | Provider-specific webhook adapter/decoder + shared Reliability inbox | Shared-inbox claim-aware JDBC path plus provider-neutral authenticated webhook contracts and generic HMAC verifier; named provider decoder, HTTP wiring, MIME/attachments, and provider-backed verification remain gated |
| Notifications | Notification intent and channel-neutral request | Messaging/notification delivery | Application port exists |
| Queue and routing | Support queue, routing rules, assignment eligibility | Workforce skills/availability; optional scheduling | Planned |
| SLA and escalation | Response/resolution policies, business calendars, breach/escalation facts | Scheduling/calendar and notification delivery | Planned |
| Attachments | Attachment references, access policy, retention metadata | numou-document / numou-asset | Planned |
| Customer satisfaction | Ticket-linked CSAT response and aggregation | numou-survey; analytics/reporting | Planned |
| Audit and history | Support-specific audit facts and timeline projection | Shared audit/history capability | Planned |
| Automation | Support triggers and policy decisions | Workflow runtime (Gamelan) | Planned |
| Analytics | Support operational metrics and read models | Analytics/BI | Planned |

## Integration contracts
- **Identity / Security:** consume verified actor identity, tenant membership, effective permissions, and explicit Party-to-Participant mapping. Do not own authentication or permission grants.
- **CRM / Customer:** store stable customer/party references. Do not own profiles, contacts, addresses, organizations, or relationship master data.
- **Workforce:** reference agent identity and optionally query skills/availability. Workforce owns employment, skills, schedules, and availability.
- **Messaging:** create notification intents and consume inbound channel messages through ports. Delivery, retries, provider credentials, and webhooks belong to Messaging/channel adapters.
- **Document / Asset:** own attachment association and authorization metadata; binary storage, scanning, versioning, and lifecycle belong to Document/Asset.
- **Survey:** Support owns ticket lifecycle and correlation to a satisfaction request; Survey owns question sets, responses, and execution.
- **Workflow:** emit business facts and invoke explicit workflow ports. Do not embed orchestration in the Ticket aggregate.
- **History / Audit:** emit immutable domain facts; shared audit storage and timeline query infrastructure remain shared capabilities.
- **Tenancy:** tenant identity is mandatory for every aggregate and repository operation; Support does not provision tenants.
- **Reliability / inbound events:** use Numou Core's shared `InboxStorePort` and, for JDBC consumers, `JdbcInboxCompletionPort`. Tenant-qualify event keys and commit inbox completion with the domain mutation on the same connection. See [Inbound Idempotency Contract](docs/INBOUND-IDEMPOTENCY.md); do not add a Support-local inbox.

## Non-goals
- Reimplement CRM contact/profile/company data.
- Own user accounts, authentication, RBAC administration, or tenant provisioning.
- Replace Messaging or implement SMTP/provider-specific delivery in the domain.
- Store document binaries in ticket records.
- Embed a general-purpose workflow engine in Support.
- Use tickets as a generic task/project/queue abstraction.
- Create Support-specific copies of shared reliability inbox/idempotency infrastructure.

## Delivery sequence

### M0 — Repository and boundary baseline
- [x] Document capability ownership, module boundaries, security invariants, and contributor rules.
- [ ] Confirm framework parent and BOM publication strategy before promising standalone builds.
- [ ] Add CI only when it can resolve the actual parent and dependencies reproducibly.

### M1 — Ticket lifecycle integrity
- [x] Enforce monotonic aggregate update and lifecycle-event timestamps when clocks regress or commands arrive late.
- [x] Keep assignment, resolution, closure, and comment timestamps aligned with the aggregate's monotonic event time.
- [x] Cover stale timestamps and idempotent same-status commands with domain tests.
- [x] Preserve requester-safe comment projections; internal notes remain excluded from portal responses.
- [x] Replace unscoped ID lookups with `findByTenantAndId(TenantId, TicketId)` across application handlers and access policies.
- [x] Define `saveNew` separately from version-checked `save(ticket, expectedVersion)`; document the required atomic tenant/ID/version predicate and stale-write exception.
- [x] Implement PostgreSQL tenant-scoped ticket/comment persistence with atomic expected-version updates.

### M2 — Persistence and reliable events
- [x] Add replaceable PostgreSQL ticket/comment persistence and Flyway schema migration.
- [x] Add Testcontainers PostgreSQL coverage for tenant isolation, optimistic concurrency, comment rehydration, requester listing, and outbox event-ID deduplication (execution in integrated workspace still required).
- [ ] Execute the Quarkus/PostgreSQL rollback integration test proving failed/rolled-back outbox append leaves no ticket or outbox row (test and transactional publisher added).
- [x] Define the M2.2 delivery contract: at-least-once semantics, claim/ack fencing, retry policy, dead-lettering, replay audit requirements, and validation gates.
- [x] Add PostgreSQL migration for monotonic lease generation, bounded per-event attempts, error metadata, and replay counters.
- [x] Implement PostgreSQL lease claim/ack/failure persistence with monotonic fencing and expired-exhausted lease dead-lettering.
- [x] Add capped exponential full-jitter retry policy and unit tests.
- [x] Add V3 append-only replay audit schema, tenant-scoped replay persistence, and PostgreSQL tests for tenant mismatch and audit immutability.
- [x] Integrate the shared Numou `EventPublisherPort` / `EventEnvelope` contract without introducing a Support-local broker abstraction.
- [x] Add versioned `SupportTicketBusinessEvent` carrying persisted event ID, tenant, aggregate identity/sequence, type, schema version, and payload.
- [x] Add a Quarkus-managed, non-overlapping, bounded relay worker with lease-fenced acknowledgement and capped-jitter retry; disabled by default.
- [ ] Wire the host-selected production publisher, serializer, and event-type registry; verify broker acknowledgement in the integrated workspace.
- [x] Add append-only replay audit storage and tenant-scoped atomic replay persistence.
- [x] Add application replay use case deriving tenant/operator from verified actor and requiring explicit `support.outbox.replay` permission via Identity.
- [x] Add PostgreSQL Testcontainers coverage for concurrent claimers, stale-worker fencing, last-attempt dead-lettering, and expired exhausted-lease recovery (execution pending).
- [x] Add V4 per-aggregate sequence migration and transactional sequence allocation for Support ticket events.
- [x] Enforce ordered claims: later events wait for all earlier events in the same tenant/aggregate stream, including when an earlier event is dead-lettered.
- [x] Include aggregate sequence in the claimed event envelope and document deterministic legacy backfill limitations.
- [ ] Execute PostgreSQL tests for concurrent sequence allocation, ordered claims, retry/dead-letter blocking, replay unblocking, and historical migration backfill.
- [ ] Expose an operator replay API only after the shared admin/API authorization conventions are confirmed.
- [ ] Prove broker redelivery, replay audit atomicity, and JTA rollback with integrated Quarkus/PostgreSQL tests.
- [ ] Run relay integration tests against a real broker and verify consumer inbox idempotency, retry/DLQ handling, and aggregate ordering.
- [x] Align future inbound Support consumers with the shared Numou transaction-bound inbox contract; no Support-local inbox is introduced.
- [x] Add an adapter-only JTA JDBC transaction scope that hands one caller-owned connection to all participating persistence operations.
- [x] Add connection-aware ticket insert/update primitives and outbox append; keep JDBC connections out of application/domain APIs.
- [x] Delegate inbox completion through the shared `JdbcInboxCompletionPort` SPI; host composition supplies the shared Reliability adapter.
- [ ] Execute PostgreSQL integration tests proving ticket + outbox + shared inbox commit and rollback on one connection.
- [x] Add tenant-scoped email Message-ID correlation storage with transaction-bound lookup/record primitives and cross-tenant isolation tests (execution pending).
- [x] Implement transaction-bound JDBC email ticket creation and public reply gateway with Message-ID/outbox writes on the same connection (integration tests added; execution pending).
- [x] Model external comment authors separately from Identity `UserId`; preserve legacy internal comment constructor and migrate nullable author storage safely.
- [x] Harden email-to-ticket application orchestration tests for create, thread reply, duplicate short-circuit, and normalized headers.
- [x] Stop trusting caller-controlled `X-Numou-Support` headers; outbound-origin suppression now requires trusted channel provenance.
- [x] Integrate shared InboxStorePort arrival/claim with tenant-qualified provider Message-ID identity and pass the fencing token through application orchestration.
- [x] Complete shared JdbcInboxCompletionPort on the same JDBC connection as ticket/comment, thread-reference, outbox, and aggregate-sequence writes; fail/rollback on stale or missing claim.
- [ ] Execute the new shared-inbox email gateway integration tests against the integrated Quarkus 4 / PostgreSQL runtime.
- [x] Add provider-neutral authenticated webhook service contracts and a timestamped HMAC-SHA256 verifier over exact raw request bytes; enforce body bounds, one signature header, constant-time comparison, and secret zeroing.
- [ ] Select a concrete email provider and implement its documented signature canonicalization, key rotation, payload/MIME decoder, HTTP endpoint wiring, and acknowledgement-after-commit.
- [ ] Implement attachment handoff through the shared Document/Asset contracts after verifying their upload and malware-scanning APIs.
- [ ] Implement production email adapter using the shared inbox with atomic ticket/inbox completion and provider acknowledgement after commit.
- [ ] Add provider-backed integration tests for duplicate delivery, tenant isolation, atomic commit/rollback, and crash-after-commit redelivery.

### M2.1 — Quarkus 4 platform migration
- [x] Set Quarkus platform BOM and Maven plugin baseline to 4.0.1.
- [x] Set Java compilation baseline to 21.
- [x] Replace legacy RESTEasy Reactive artifact coordinates with Quarkus REST.
- [x] Migrate Support event serialization imports/dependency to Jackson 3.
- [ ] Verify full reactor against the shared Numou framework parent and sibling artifacts.
- [ ] Execute domain, application, adapter, PostgreSQL Testcontainers, and API tests on Java 21.
- [ ] Verify deployment packaging and native build where supported.

### M3 — Queue, routing, and SLA
- Add queues, assignment eligibility, routing policies, calendars, SLA clocks, breach facts, and escalation.
- Integrate Workforce and Scheduling only through ports.

### M4 — Channels, attachments, and knowledge
- Harden email intake and notification orchestration with deduplication, retry, and provider isolation.
- Implement a provider adapter that supplies verified origin metadata, authenticated tenant routing, and shared-inbox-backed idempotency.
- Integrate Document/Asset for attachments and search for knowledge.
- Add channel-neutral portal contracts and safe file authorization.

### M5 — Customer feedback, audit, and analytics
- Correlate Survey responses to resolved tickets.
- Publish audit/history facts and operational read models.
- Add tenant-scoped CSAT, response-time, resolution-time, and backlog metrics.

### M6 — Automation and enterprise hardening
- Integrate Gamelan through explicit workflow contracts.
- Add retention, redaction, export, data residency, observability, rate limits, and operational runbooks.
- Verify standalone service and modular-monolith packaging.

## Milestone exit criteria
Every milestone includes implementation, tests, migration/compatibility notes where relevant, API/event contract updates, and CI evidence. A capability is not complete merely because its interface or DTO exists.
