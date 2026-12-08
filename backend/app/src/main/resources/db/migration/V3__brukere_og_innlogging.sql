-- Brukere og alt som hører til innlogging. Disse tabellene tilhører en bruker, ikke et foretak,
-- og må kunne leses før vi vet hvilket foretak brukeren har (ved innlogging). Derfor ikke RLS her.

CREATE TABLE users (
    id                  uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    email               text        NOT NULL,
    full_name           text        NOT NULL,
    password_hash       text,                                   -- null når bare passkey brukes
    email_verified_at   timestamptz,
    role                text        NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'OPERATOR')),
    status              text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'LOCKED', 'DISABLED')),
    failed_login_count  integer     NOT NULL DEFAULT 0,
    locked_until        timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT users_email_format CHECK (email ~ '^[^@\s]+@[^@\s]+$')
);
CREATE UNIQUE INDEX users_email_unique ON users (lower(email));

-- Passkeys: samme skjema som Spring Securitys JdbcPublicKeyCredentialUserEntityRepository
-- og JdbcUserCredentialRepository, så A4 kan bruke dem direkte.
-- user_entities.name er users.id som tekst (fast, endres ikke om e-posten endres).
CREATE TABLE user_entities (
    id              varchar(1000) PRIMARY KEY,                   -- WebAuthn user handle (base64url)
    name            varchar(100)  NOT NULL UNIQUE,
    display_name    varchar(200)
);

CREATE TABLE user_credentials (
    credential_id                varchar(1000) PRIMARY KEY,
    user_entity_user_id          varchar(1000) NOT NULL REFERENCES user_entities (id) ON DELETE CASCADE,
    public_key                   bytea         NOT NULL,
    signature_count              bigint,
    uv_initialized               boolean,
    backup_eligible              boolean       NOT NULL,
    authenticator_transports     varchar(1000),
    public_key_credential_type   varchar(100),
    backup_state                 boolean       NOT NULL,
    attestation_object           bytea,
    attestation_client_data_json bytea,
    created                      timestamp,
    last_used                    timestamp,
    label                        varchar(1000) NOT NULL
);
CREATE INDEX user_credentials_user ON user_credentials (user_entity_user_id);

-- TOTP-hemmeligheten krypteres i appen (AES-GCM) før den lagres. key_version gjør nøkkelbytte mulig.
CREATE TABLE totp_secrets (
    user_id           uuid        PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    secret_encrypted  bytea       NOT NULL,
    key_version       integer     NOT NULL,
    confirmed_at      timestamptz,
    created_at        timestamptz NOT NULL DEFAULT now()
);

-- Gjenopprettingskoder lagres bare hashet og kan brukes én gang.
CREATE TABLE recovery_codes (
    id          uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash   text        NOT NULL,
    used_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX recovery_codes_user ON recovery_codes (user_id) WHERE used_at IS NULL;

-- Spring Session JDBC (standardskjemaet for PostgreSQL).
CREATE TABLE spring_session (
    primary_id            char(36)     NOT NULL,
    session_id            char(36)     NOT NULL,
    creation_time         bigint       NOT NULL,
    last_access_time      bigint       NOT NULL,
    max_inactive_interval integer      NOT NULL,
    expiry_time           bigint       NOT NULL,
    principal_name        varchar(100),
    CONSTRAINT spring_session_pk PRIMARY KEY (primary_id)
);
CREATE UNIQUE INDEX spring_session_ix1 ON spring_session (session_id);
CREATE INDEX spring_session_ix2 ON spring_session (expiry_time);
CREATE INDEX spring_session_ix3 ON spring_session (principal_name);

CREATE TABLE spring_session_attributes (
    session_primary_id char(36)     NOT NULL,
    attribute_name     varchar(200) NOT NULL,
    attribute_bytes    bytea        NOT NULL,
    CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name),
    CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id)
        REFERENCES spring_session (primary_id) ON DELETE CASCADE
);

-- Appen får bare det den trenger. Ingen TRUNCATE, ingen REFERENCES, ingen TRIGGER.
GRANT SELECT, INSERT, UPDATE, DELETE ON
    users, user_entities, user_credentials, totp_secrets, recovery_codes,
    spring_session, spring_session_attributes
TO regnskap_app;
