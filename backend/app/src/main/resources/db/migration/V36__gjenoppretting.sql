-- Gjenoppretting når passkey, kodeapp og gjenopprettingskoder er mistet.
-- REQUESTED: brukeren har bedt om hjelp. WAITING: drift har bekreftet personen på telefon, 24 timers ventetid.
-- READY: lenken er sendt. Lenken (e-post) og engangskoden (telefon) trengs sammen.
-- Bare hasher lagres. Engangskoden er HMAC med en nøkkel som ikke står i databasen.
CREATE TABLE account_recoveries (
    id                    uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id               uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    status                text        NOT NULL DEFAULT 'REQUESTED'
                          CHECK (status IN ('REQUESTED', 'WAITING', 'READY', 'COMPLETED', 'STOPPED', 'EXPIRED')),
    requested_at          timestamptz NOT NULL,
    operator_notified_at  timestamptz,
    confirmed_at          timestamptz,
    confirmed_by          uuid        REFERENCES users (id) ON DELETE SET NULL,
    ready_at              timestamptz,
    link_expires_at       timestamptz,
    finished_at           timestamptz,
    stopped_by            text        CHECK (stopped_by IN ('USER', 'OPERATOR', 'REJECTED', 'ATTEMPTS')),
    code_hash             text,
    attempts              integer     NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    status_token_hash     text        UNIQUE,
    link_token_hash       text        UNIQUE,
    new_password_hash     text,
    -- Ventetiden kan ikke forkortes, heller ikke av en feil i appen
    CONSTRAINT account_recoveries_wait CHECK (ready_at IS NULL OR ready_at >= confirmed_at + interval '24 hours'),
    CONSTRAINT account_recoveries_confirmed CHECK (status NOT IN ('WAITING', 'READY', 'COMPLETED')
        OR (confirmed_at IS NOT NULL AND ready_at IS NOT NULL AND status_token_hash IS NOT NULL)),
    CONSTRAINT account_recoveries_open CHECK (status NOT IN ('WAITING', 'READY') OR code_hash IS NOT NULL),
    CONSTRAINT account_recoveries_link CHECK (status NOT IN ('READY', 'COMPLETED')
        OR (link_token_hash IS NOT NULL AND link_expires_at IS NOT NULL)),
    -- Hemmelighetene ryddes bort når saken er avsluttet
    CONSTRAINT account_recoveries_finished CHECK (status IN ('REQUESTED', 'WAITING', 'READY')
        OR (finished_at IS NOT NULL AND code_hash IS NULL AND new_password_hash IS NULL)),
    CONSTRAINT account_recoveries_stopped CHECK ((status = 'STOPPED') = (stopped_by IS NOT NULL))
);
-- Høyst én åpen sak per bruker
CREATE UNIQUE INDEX account_recoveries_one_open ON account_recoveries (user_id) WHERE status IN ('REQUESTED', 'WAITING', 'READY');
CREATE INDEX account_recoveries_user ON account_recoveries (user_id, requested_at DESC);
GRANT SELECT, INSERT, UPDATE ON account_recoveries TO regnskap_app;

-- Drift ser status og tidspunkt, aldri e-post, koder eller lenker. Navnet vises bare mens personen skal ringes.
CREATE VIEW operations_recoveries AS
    SELECT r.id, c.org_number, c.name AS company_name,
           CASE WHEN r.status = 'REQUESTED' THEN u.full_name END AS full_name,
           r.status, r.requested_at, r.confirmed_at, r.ready_at, r.link_expires_at, r.finished_at, r.stopped_by
    FROM account_recoveries r
    JOIN users u ON u.id = r.user_id
    JOIN companies c ON c.owner_user_id = r.user_id;
GRANT SELECT ON operations_recoveries TO regnskap_operations;

-- Driftsloggen får med gjenoppretting. Hendelsene skrives av appen, så driftsrollen kan ikke skrive dem selv.
CREATE OR REPLACE VIEW operations_events AS
    SELECT a.id, a.occurred_at, a.event_type, coalesce(c.name, rc.name) AS company_name,
           CASE a.event_type
               WHEN 'COMPANY_REVIEWED' THEN a.details ->> 'decision'
               WHEN 'FEATURE_FLAG_CHANGED' THEN concat(a.details ->> 'key', ' → ', a.details ->> 'state')
               WHEN 'MAINTENANCE_CHANGED' THEN a.details ->> 'on'
               WHEN 'SESSIONS_REVOKED' THEN a.details ->> 'count'
               WHEN 'JOB_RUN_REQUESTED' THEN a.details ->> 'job'
               WHEN 'ACCOUNT_DELETED' THEN a.details ->> 'orgNumber'
               WHEN 'RECOVERY_STOPPED' THEN a.details ->> 'by'
               WHEN 'RECOVERY_COMPLETED' THEN a.details ->> 'method'
           END AS detail
    FROM audit_log a
    LEFT JOIN companies c ON c.id = a.company_id
    LEFT JOIN account_recoveries r ON a.event_type LIKE 'RECOVERY\_%' AND r.id::text = a.details ->> 'recovery'
    LEFT JOIN companies rc ON rc.owner_user_id = r.user_id
    WHERE a.event_type = ANY (operations_event_types())
       OR a.event_type IN ('RECOVERY_REQUESTED', 'RECOVERY_CONFIRMED', 'RECOVERY_LINK_SENT', 'RECOVERY_COMPLETED',
                           'RECOVERY_STOPPED', 'RECOVERY_EXPIRED')
       OR (a.event_type = 'LOGIN_SUCCEEDED'
           AND EXISTS (SELECT 1 FROM users u WHERE u.id = a.actor_user_id AND u.role = 'OPERATOR'));

INSERT INTO feature_flags (key, description, state)
VALUES ('gjenoppretting', 'Hjelp til brukere som har mistet all innlogging (bare Av og Alle virker)', 'ALL');
