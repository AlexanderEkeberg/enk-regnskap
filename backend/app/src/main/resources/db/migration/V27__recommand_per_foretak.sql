-- Hvert foretak kobler til sin egen Recommand-konto (egen gratiskvote). Nøkkel og hemmelighet lagres kryptert
-- sammen (AES-256-GCM, CONNECTIONS_ENCRYPTION_KEY). Recommand-foretaket må ha samme org.nr. som foretaket her.

CREATE TABLE company_ehf_connections (
    company_id            uuid        PRIMARY KEY REFERENCES companies (id),
    credentials_enc       bytea       NOT NULL,
    api_key_hint          text        NOT NULL CHECK (length(api_key_hint) BETWEEN 1 AND 40),
    recommand_company_id  text        NOT NULL CHECK (recommand_company_id ~ '^[A-Za-z0-9_-]{1,100}$'),
    recommand_company     text        NOT NULL CHECK (length(recommand_company) BETWEEN 1 AND 300),
    playground            boolean     NOT NULL,
    verified              boolean     NOT NULL,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer     NOT NULL DEFAULT 1
);
ALTER TABLE company_ehf_connections ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON company_ehf_connections TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE, DELETE ON company_ehf_connections TO regnskap_app;
