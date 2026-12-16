# Numou Support

Reusable, tenant-aware customer and partner support capability for the Numou platform.

Numou Support owns support interactions and their lifecycle. It can be embedded in a larger Numou deployment or composed into a dedicated support service. The bounded context must remain usable without requiring a CRM, identity provider, commerce, logistics, or workforce runtime.

## Current modules

| Module | Responsibility |
| --- | --- |
| `support-domain` | Ticket aggregate, requester identity reference, ticket lifecycle, comments, domain events, and knowledge article model. |
| `support-application` | Commands, queries, authorization policies, repository and integration ports, email-to-ticket and notification orchestration. |
| `support-api` | HTTP resources and transport-level DTOs. |
| `support-adapter` | Verified actor resolution, PostgreSQL ticket/comment persistence, transactional outbox append, and runtime wiring. |

## Core ownership

Support owns tickets, comments, assignment, priority, status, waiting reasons, resolution/closure, support queues, SLA/escalation policies, knowledge article lifecycle, and channel correlation.

Support does not own Person, Party, Organization, Contact, addresses, identity credentials, CRM, sales pipeline, commerce orders, shipment execution, workforce employment, finance transactions, authentication, tenant provisioning, email delivery, or notification transport. It stores stable references and integrates through ports.

## Architecture rules

1. Every aggregate and repository operation is tenant-scoped. Never trust tenant identifiers supplied by an untrusted request body or header.
2. Use shared Identity/Ecosystem identifiers and explicit relationship resolvers. Never infer identity from UUID coincidence across domains.
3. Enforce actor type, tenant membership, requester ownership, and staff permissions in application policies. Missing or inconsistent evidence fails closed.
4. Domain has no dependency on application, API, adapters, Quarkus, HTTP, persistence, or external channel SDKs.
5. Internal notes must never appear in requester-facing projections. Do not serialize aggregates directly from public resources.
6. State changes and integration events must commit atomically through the shared Unit of Work/outbox boundary.
7. Channel ingestion and externally retried commands require stable deduplication keys before production exposure.
8. Public API and event contracts are versioned; prefer additive evolution.

## API

The initial portal API is rooted at `/api/v1/support/tickets`. Portal creation derives tenant and requester identity from verified actor context. Portal reads return DTO projections and avoid distinguishing inaccessible tickets from missing tickets.

## Build and platform

- Java 21 minimum.
- Quarkus platform BOM and Maven plugin: 4.0.1.
- REST endpoints use Quarkus REST (`quarkus-rest`) and Jackson integration (`quarkus-rest-jackson`).
- Event serialization uses Jackson 3 APIs.
- The root Maven project inherits `tech.kayys.numou:numou-framework:0.1.0-SNAPSHOT` from `../core/framework/pom.xml`. A standalone checkout needs the matching framework source/artifact available. The shared parent and sibling Numou artifacts must be aligned with Java 21 and Quarkus 4 before the integrated build can be considered verified.

See [SUPPORT-CAPABILITY-MATRIX.md](SUPPORT-CAPABILITY-MATRIX.md) for capability ownership and roadmap, [QUARKUS-4-MIGRATION.md](QUARKUS-4-MIGRATION.md) for migration notes, and [AGENTS.md](AGENTS.md) for contributor rules.
