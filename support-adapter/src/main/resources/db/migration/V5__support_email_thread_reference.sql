-- Tenant-scoped RFC 5322 message-id correlation for inbound Support email.
-- The composite FK prevents a thread reference from pointing across tenant boundaries.
CREATE TABLE IF NOT EXISTS support_email_thread_reference (
    tenant_id UUID NOT NULL,
    normalized_message_id VARCHAR(998) NOT NULL,
    ticket_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_support_email_thread_reference
        PRIMARY KEY (tenant_id, normalized_message_id),
    CONSTRAINT fk_support_email_thread_reference_ticket
        FOREIGN KEY (tenant_id, ticket_id)
        REFERENCES support_ticket (tenant_id, ticket_id) ON DELETE CASCADE,
    CONSTRAINT ck_support_email_thread_reference_message_id
        CHECK (length(normalized_message_id) BETWEEN 1 AND 998)
);

CREATE INDEX IF NOT EXISTS ix_support_email_thread_reference_ticket
    ON support_email_thread_reference (tenant_id, ticket_id, created_at);
