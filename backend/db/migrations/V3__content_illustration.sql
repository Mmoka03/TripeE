SET LOCAL search_path = tripee, public;

ALTER TABLE content_item
    ADD COLUMN illustration_code varchar(30),
    ADD CONSTRAINT ck_content_illustration_code CHECK (
        illustration_code IS NULL OR (
            kind = 'EXPERIENCE' AND illustration_code COLLATE "C" ~ '^[A-Z][A-Z0-9_]{0,29}$'
        )
    );
