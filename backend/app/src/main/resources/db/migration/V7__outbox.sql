-- Transactional outbox: hendelser skrives i samme transaksjon som endringen, og en planlagt
-- jobb leverer dem etterpå (EHF-sending osv. i fase B).
-- Ikke RLS: jobben behandler hendelser for alle foretak. Payload skal bare inneholde id-er,
-- ikke foretaksdata; mottakeren henter dataene selv med riktig foretak satt.

CREATE TABLE outbox (
    id              bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_type      text        NOT NULL,
    aggregate_id    text        NOT NULL,
    company_id      uuid        REFERENCES companies (id),
    payload         jsonb       NOT NULL DEFAULT '{}'::jsonb,
    created_at      timestamptz NOT NULL DEFAULT now(),
    available_at    timestamptz NOT NULL DEFAULT now(),
    attempts        integer     NOT NULL DEFAULT 0,
    last_error      text,
    processed_at    timestamptz
);
CREATE INDEX outbox_pending ON outbox (available_at, id) WHERE processed_at IS NULL;

GRANT SELECT, INSERT ON outbox TO regnskap_app;
GRANT UPDATE (available_at, attempts, last_error, processed_at) ON outbox TO regnskap_app;
