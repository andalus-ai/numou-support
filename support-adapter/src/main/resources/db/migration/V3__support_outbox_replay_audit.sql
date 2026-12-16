-- M2.2 replay audit: append-only evidence for every operator-initiated dead-letter replay.
CREATE TABLE support_outbox_replay_audit (
    replay_audit_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    event_id UUID NOT NULL REFERENCES support_outbox_event(event_id) ON DELETE RESTRICT,
    operator_id UUID NOT NULL,
    replayed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    reason VARCHAR(1000) NOT NULL CHECK (length(btrim(reason)) > 0),
    CONSTRAINT ck_support_outbox_replay_reason_length CHECK (length(reason) <= 1000)
);

CREATE INDEX ix_support_outbox_replay_audit_tenant_event
    ON support_outbox_replay_audit (tenant_id, event_id, replayed_at DESC);

-- Replay audit is evidence, not mutable application state.
CREATE FUNCTION support_outbox_replay_audit_immutable()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'support_outbox_replay_audit is append-only';
END;
$$;

CREATE TRIGGER trg_support_outbox_replay_audit_immutable
    BEFORE UPDATE OR DELETE ON support_outbox_replay_audit
    FOR EACH ROW EXECUTE FUNCTION support_outbox_replay_audit_immutable();
