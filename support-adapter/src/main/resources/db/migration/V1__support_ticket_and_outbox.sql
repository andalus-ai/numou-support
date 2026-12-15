CREATE TABLE IF NOT EXISTS support_ticket (
    ticket_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    requester_kind VARCHAR(16) NOT NULL CHECK (requester_kind IN ('PARTY', 'ANONYMOUS')),
    requester_participant_id UUID,
    requester_role VARCHAR(32),
    requester_external_reference VARCHAR(255),
    ticket_type VARCHAR(48) NOT NULL,
    priority VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    waiting_reason VARCHAR(32),
    assigned_agent_id UUID,
    assigned_at TIMESTAMPTZ,
    resolved_at TIMESTAMPTZ,
    closed_at TIMESTAMPTZ,
    subject VARCHAR(500) NOT NULL,
    description TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT ck_support_ticket_requester CHECK (
        (requester_kind = 'PARTY' AND requester_participant_id IS NOT NULL
            AND requester_role IS NOT NULL AND requester_external_reference IS NULL)
        OR
        (requester_kind = 'ANONYMOUS' AND requester_participant_id IS NULL
            AND requester_role IS NULL AND requester_external_reference IS NOT NULL)
    ),
    CONSTRAINT uq_support_ticket_tenant_id UNIQUE (tenant_id, ticket_id)
);

CREATE INDEX IF NOT EXISTS ix_support_ticket_tenant_status_updated
    ON support_ticket (tenant_id, status, updated_at DESC);
CREATE INDEX IF NOT EXISTS ix_support_ticket_tenant_requester_created
    ON support_ticket (tenant_id, requester_kind, requester_participant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS ix_support_ticket_tenant_anonymous_requester
    ON support_ticket (tenant_id, requester_external_reference, created_at DESC)
    WHERE requester_kind = 'ANONYMOUS';

CREATE TABLE IF NOT EXISTS support_ticket_comment (
    comment_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    ticket_id UUID NOT NULL,
    author_id UUID NOT NULL,
    body TEXT NOT NULL,
    internal BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT fk_support_ticket_comment_ticket
        FOREIGN KEY (tenant_id, ticket_id)
        REFERENCES support_ticket (tenant_id, ticket_id) ON DELETE CASCADE,
    CONSTRAINT uq_support_ticket_comment_tenant_id UNIQUE (tenant_id, comment_id)
);

CREATE INDEX IF NOT EXISTS ix_support_ticket_comment_tenant_ticket_created
    ON support_ticket_comment (tenant_id, ticket_id, created_at, comment_id);

CREATE TABLE IF NOT EXISTS support_outbox_event (
    event_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(128) NOT NULL,
    schema_version INTEGER NOT NULL DEFAULT 1 CHECK (schema_version >= 1),
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    last_error VARCHAR(2000),
    claim_token UUID,
    claimed_until TIMESTAMPTZ,
    dead_lettered_at TIMESTAMPTZ,
    CONSTRAINT ck_support_outbox_claim CHECK ((claim_token IS NULL) = (claimed_until IS NULL)),
    CONSTRAINT ck_support_outbox_published_unclaimed CHECK (published_at IS NULL OR claim_token IS NULL)
);

CREATE INDEX IF NOT EXISTS ix_support_outbox_pending
    ON support_outbox_event (available_at, created_at, event_id)
    WHERE published_at IS NULL AND dead_lettered_at IS NULL;
CREATE INDEX IF NOT EXISTS ix_support_outbox_expired_claim
    ON support_outbox_event (claimed_until)
    WHERE published_at IS NULL AND claim_token IS NOT NULL;
CREATE INDEX IF NOT EXISTS ix_support_outbox_tenant_aggregate
    ON support_outbox_event (tenant_id, aggregate_type, aggregate_id, occurred_at);
