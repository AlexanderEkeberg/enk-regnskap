-- Godkjenning av nye kontoer (gjøres av driftskontoen i A6).
CREATE TABLE account_approvals (
    id           uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id   uuid        NOT NULL REFERENCES companies (id),
    decision     text        NOT NULL CHECK (decision IN ('APPROVED', 'REJECTED')),
    decided_by   uuid        NOT NULL REFERENCES users (id),
    reason       text,
    decided_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX account_approvals_company ON account_approvals (company_id);

ALTER TABLE account_approvals ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON account_approvals
    TO regnskap_app
    USING (company_id = current_company_id())
    WITH CHECK (company_id = current_company_id());

GRANT SELECT ON account_approvals TO regnskap_app;

-- Funksjonsbrytere. Selve bryteren er global; listen over utvalgte foretak er foretaksdata.
CREATE TABLE feature_flags (
    key          text        PRIMARY KEY CHECK (key ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    state        text        NOT NULL DEFAULT 'OFF' CHECK (state IN ('OFF', 'ONLY_ME', 'SELECTED', 'ALL')),
    description  text        NOT NULL,
    updated_by   uuid        REFERENCES users (id),
    updated_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE feature_flag_companies (
    flag_key     text NOT NULL REFERENCES feature_flags (key) ON DELETE CASCADE,
    company_id   uuid NOT NULL REFERENCES companies (id),
    PRIMARY KEY (flag_key, company_id)
);

ALTER TABLE feature_flag_companies ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON feature_flag_companies
    TO regnskap_app
    USING (company_id = current_company_id());

-- Appen leser bryterne. Endringer gjøres av driftssiden (A6), som får egen databasetilgang.
GRANT SELECT ON feature_flags, feature_flag_companies TO regnskap_app;
