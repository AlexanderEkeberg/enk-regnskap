-- A4: e-postbekreftelse, kjente enheter og vern mot gjenbruk av TOTP-koder.

-- 6-sifrede koder for å bekrefte e-post. Lagres bare hashet, gyldig i 15 minutter, maks 5 forsøk.
CREATE TABLE email_verifications (
    id           uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash    text        NOT NULL,
    expires_at   timestamptz NOT NULL,
    attempts     integer     NOT NULL DEFAULT 0,
    consumed_at  timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX email_verifications_user ON email_verifications (user_id, created_at DESC);

-- Enheter brukeren har logget inn fra (hash av en tilfeldig cookie). Ny enhet gir e-postvarsel.
CREATE TABLE known_devices (
    id             uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id        uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    device_hash    text        NOT NULL,
    user_agent     text,
    first_seen_at  timestamptz NOT NULL DEFAULT now(),
    last_seen_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (user_id, device_hash)
);

-- Siste brukte 30-sekunders tidssteg: samme TOTP-kode kan ikke brukes to ganger.
ALTER TABLE totp_secrets ADD COLUMN last_used_step bigint NOT NULL DEFAULT 0;

GRANT SELECT, INSERT, UPDATE, DELETE ON email_verifications, known_devices TO regnskap_app;
