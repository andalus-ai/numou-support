-- Preserve legacy internal authors while allowing truthful external-channel attribution.
ALTER TABLE support_ticket_comment
    ALTER COLUMN author_id DROP NOT NULL;

ALTER TABLE support_ticket_comment
    ADD COLUMN external_author VARCHAR(320);

ALTER TABLE support_ticket_comment
    ADD CONSTRAINT ck_support_ticket_comment_exactly_one_author CHECK (
        (author_id IS NOT NULL AND external_author IS NULL)
        OR
        (author_id IS NULL AND external_author IS NOT NULL AND length(btrim(external_author)) > 0)
    );
