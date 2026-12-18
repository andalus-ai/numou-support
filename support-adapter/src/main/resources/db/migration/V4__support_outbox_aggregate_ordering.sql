-- Add a deterministic sequence to every aggregate's event stream.
-- Existing rows are backfilled by their persisted insertion timestamp and event ID;
-- original causal order cannot be reconstructed for legacy rows that lacked a sequence.
ALTER TABLE support_outbox_event
    ADD COLUMN aggregate_sequence BIGINT;

WITH ordered_events AS (
    SELECT event_id,
           ROW_NUMBER() OVER (
               PARTITION BY tenant_id, aggregate_type, aggregate_id
               ORDER BY created_at, event_id
           ) AS sequence_number
    FROM support_outbox_event
)
UPDATE support_outbox_event AS event
SET aggregate_sequence = ordered_events.sequence_number
FROM ordered_events
WHERE event.event_id = ordered_events.event_id;

ALTER TABLE support_outbox_event
    ALTER COLUMN aggregate_sequence SET NOT NULL,
    ADD CONSTRAINT ck_support_outbox_aggregate_sequence_positive
        CHECK (aggregate_sequence > 0);

CREATE UNIQUE INDEX uq_support_outbox_aggregate_sequence
    ON support_outbox_event (tenant_id, aggregate_type, aggregate_id, aggregate_sequence);

CREATE TABLE support_outbox_aggregate_sequence (
    tenant_id UUID NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    next_sequence BIGINT NOT NULL CHECK (next_sequence > 0),
    PRIMARY KEY (tenant_id, aggregate_type, aggregate_id)
);

INSERT INTO support_outbox_aggregate_sequence
    (tenant_id, aggregate_type, aggregate_id, next_sequence)
SELECT tenant_id, aggregate_type, aggregate_id, MAX(aggregate_sequence)
FROM support_outbox_event
GROUP BY tenant_id, aggregate_type, aggregate_id;

CREATE INDEX ix_support_outbox_aggregate_unpublished_sequence
    ON support_outbox_event (tenant_id, aggregate_type, aggregate_id, aggregate_sequence)
    WHERE published_at IS NULL;
