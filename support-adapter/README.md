# Support adapters

This module contains replaceable runtime adapters for verified actor resolution and PostgreSQL persistence.

## PostgreSQL persistence

- `JdbcTicketRepository` persists ticket aggregates and comments.
- Every ticket read and update includes `tenant_id`; requester listing is tenant-scoped.
- Updates use `WHERE tenant_id = ? AND ticket_id = ? AND version = ?` and raise `TicketConcurrencyException` when the expected version no longer matches.
- `V1__support_ticket_and_outbox.sql` creates tenant-scoped ticket/comment tables and the durable support event outbox.
- `JdbcSupportEventPublisher` appends domain events to the outbox. It does not publish to a broker in the command path.
- `TransactionalSupportUnitOfWork` keeps repository writes and outbox inserts in one JTA transaction. A failed outbox insert therefore rolls back the ticket change.

The outbox append path is implemented here; delivery leasing, retry scheduling, dead-letter operations, replay audit, and broker publication are a subsequent M2 increment. Do not treat an outbox row as delivered until a relay acknowledges it.

## Actor resolution

`DefaultSupportActorProvider` resolves the current actor from:

1. `CurrentPrincipalPort` for the authenticated Identity principal.
2. `CurrentSecurity` for the request's verified tenant and principal identity.
3. `MembershipManagementPort` to confirm active user membership in that tenant.
4. `EffectivePermissionPort` for tenant-scoped Support staff permissions.
5. `PartyIdentityAssociationRepository` for an explicit active issuer + subject to Party link.
6. `SupportPartyParticipantResolver` for a tenant-verified Party-to-Participant mapping and requester role.

The provider fails closed when required identity, tenant, membership, association, or mapping evidence is absent or inconsistent. It does not trust request-body user IDs, tenant headers, arbitrary JWT groups, or a PartyId/ParticipantId UUID coincidence.

## Permission mapping

- `support.ticket.manage` or `support.ticket.admin` -> `MANAGER`
- `support.ticket.resolve` -> `AGENT`

All other authenticated users must resolve through the Party identity association and tenant-specific participant mapping. Only `CUSTOMER` and `PARTNER` requester roles are mapped to portal actors. Token groups alone do not grant Support staff access.

## Deployment composition

The runtime must include the shared Identity adapter and Security adapter. A deployment enabling customer/partner portal access must also provide a concrete `SupportPartyParticipantResolver` backed by authoritative Party/participant relationship data. Portal actor resolution is denied when it is absent.

The runtime must configure a PostgreSQL datasource and run the Support Flyway migration before accepting traffic. The parent `numou-framework` and sibling capability artifacts must be available at the versions declared by this repository.
