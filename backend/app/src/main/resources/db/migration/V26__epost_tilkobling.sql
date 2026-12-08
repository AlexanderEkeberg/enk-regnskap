-- Foretakets egen e-post: hente fakturaer inn som bilag (IMAP) og sende PDF-fakturaer (SMTP).
-- Passordet (helst app-passord) lagres kryptert med AES-256-GCM; nøkkelen står i miljøet, aldri i databasen.

CREATE TABLE company_mail_connections (
    company_id      uuid        PRIMARY KEY REFERENCES companies (id),
    provider        text        NOT NULL CHECK (provider IN ('ONE_COM', 'GMAIL', 'ZOHO_EU', 'OTHER')),
    email           text        NOT NULL CHECK (length(email) BETWEEN 3 AND 254),
    username        text        NOT NULL CHECK (length(username) BETWEEN 1 AND 254),
    password_enc    bytea       NOT NULL,
    imap_host       text        NOT NULL CHECK (length(imap_host) BETWEEN 1 AND 253),
    imap_port       integer     NOT NULL CHECK (imap_port BETWEEN 1 AND 65535),
    smtp_host       text        NOT NULL CHECK (length(smtp_host) BETWEEN 1 AND 253),
    smtp_port       integer     NOT NULL CHECK (smtp_port BETWEEN 1 AND 65535),
    use_tls         boolean     NOT NULL DEFAULT true,
    fetch_enabled   boolean     NOT NULL DEFAULT true,
    fetch_mode      text        NOT NULL DEFAULT 'KNOWN_SUPPLIERS' CHECK (fetch_mode IN ('ALL', 'KNOWN_SUPPLIERS')),
    send_enabled    boolean     NOT NULL DEFAULT false,
    uid_validity    bigint,
    last_uid        bigint,
    last_checked_at timestamptz,
    last_result     text        CHECK (length(last_result) <= 300),
    last_ok         boolean,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         integer     NOT NULL DEFAULT 1
);
ALTER TABLE company_mail_connections ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON company_mail_connections TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE, DELETE ON company_mail_connections TO regnskap_app;

-- Hver e-post hentes bare én gang, selv om den flyttes eller jobben kjører to ganger
CREATE TABLE mail_imported_messages (
    company_id   uuid        NOT NULL REFERENCES companies (id),
    message_key  text        NOT NULL CHECK (length(message_key) BETWEEN 1 AND 500),
    imported_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (company_id, message_key)
);
ALTER TABLE mail_imported_messages ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON mail_imported_messages TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON mail_imported_messages TO regnskap_app;

-- Hvor bilaget kom fra
ALTER TABLE vouchers
    ADD COLUMN source text NOT NULL DEFAULT 'UPLOAD' CHECK (source IN ('UPLOAD', 'EMAIL')),
    ADD COLUMN received_from text CHECK (length(received_from) <= 254);

-- Jobben finner foretakene som skal hentes for, uten å se noe annet (ingen passord, ingen innhold)
CREATE FUNCTION mail_fetch_due() RETURNS SETOF uuid
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT m.company_id FROM company_mail_connections m JOIN companies c ON c.id = m.company_id
    WHERE m.fetch_enabled AND c.approval_status = 'APPROVED'
    ORDER BY m.last_checked_at NULLS FIRST
$$;
REVOKE ALL ON FUNCTION mail_fetch_due() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION mail_fetch_due() TO regnskap_app;

INSERT INTO feature_flags (key, description, state) VALUES ('epost', 'Koble til egen e-post: hent bilag og send PDF-fakturaer', 'ALL');
