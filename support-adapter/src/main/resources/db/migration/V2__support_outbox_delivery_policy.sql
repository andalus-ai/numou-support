-- M2.2: durable retry policy and monotonically increasing lease fencing.
-- claim_token remains a per-claim nonce; lease_generation prevents stale workers
-- from acknowledging or rescheduling a later lease of the same event.
ALTER TABLE support_outbox_event
    ADD COLUMN lease_generation BIGINT NOT NULL DEFAULT 0
        CHECK (lease_generation >= 0),
    ADD COLUMN max_attempts SMALLINT NOT NULL DEFAULT 12
        CHECK (max_attempts BETWEEN 1 AND 100),
    ADD COLUMN last_error_at TIMESTAMPTZ,
    ADD COLUMN dead_letter_reason VARCHAR(2000),
    ADD COLUMN replay_count INTEGER NOT NULL DEFAULT 0
        CHECK (replay_count >= 0),
    ADD COLUMN last_replayed_at TIMESTAMPTZ;

ALTER TABLE support_outbox_event
    ADD CONSTRAINT ck_support_outbox_terminal_state
    CHECK (NOT (published_at IS NOT NULL AND dead_lettered_at IS NOT NULL));

ALTER TABLE support_outbox_event
    ADD CONSTRAINT ck_support_outbox_dead_letter_unclaimed
    CHECK (dead_lettered_at IS NULL OR claim_token IS NULL);

DROP INDEX IF EXISTS ix_support_outbox_pending;
CREATE INDEX ix_support_outbox_pending
    ON support_outbox_event (available_at, created_at, event_id)
    WHERE published_at IS NULL
      AND dead_lettered_at IS NULL
      AND attempts < max_attempts;

CREATE INDEX ix_support_outbox_dead_letter_tenant
    ON support_outbox_event (tenant_id, dead_lettered_at DESC, event_id)
    WHERE dead_lettered_at IS NOT NULL;
