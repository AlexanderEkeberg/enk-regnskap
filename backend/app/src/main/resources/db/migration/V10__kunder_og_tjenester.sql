-- Fase B1 og B2: kunder og «Mine tjenester». Foretaksdata: company_id + RLS som alle andre.

CREATE TABLE customers (
    id                 uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id         uuid        NOT NULL REFERENCES companies (id),
    kind               text        NOT NULL CHECK (kind IN ('BUSINESS', 'PERSON')),
    name               text        NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    org_number         text        CHECK (org_number ~ '^[0-9]{9}$'),
    email              text        CHECK (email IS NULL OR (length(email) <= 254 AND email ~ '^[^@\s]+@[^@\s]+$')),
    address_line       text        CHECK (length(address_line) <= 200),
    postal_code        text        CHECK (postal_code ~ '^[0-9A-Za-z -]{2,10}$'),
    city               text        CHECK (length(city) <= 100),
    delivery           text        NOT NULL CHECK (delivery IN ('EHF', 'EMAIL')),
    payment_terms_days integer     NOT NULL DEFAULT 14 CHECK (payment_terms_days BETWEEN 0 AND 120),
    reference          text        CHECK (length(reference) <= 100),
    archived_at        timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    version            integer     NOT NULL DEFAULT 0,
    -- Privatpersoner har ikke org.nr., og EHF krever org.nr.
    CHECK (kind = 'BUSINESS' OR org_number IS NULL),
    CHECK (delivery = 'EMAIL' OR org_number IS NOT NULL)
);
CREATE INDEX customers_company ON customers (company_id, name);
CREATE UNIQUE INDEX customers_org_number ON customers (company_id, org_number)
    WHERE org_number IS NOT NULL AND archived_at IS NULL;

ALTER TABLE customers ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON customers
    TO regnskap_app
    USING (company_id = current_company_id())
    WITH CHECK (company_id = current_company_id());
-- Ingen DELETE: kunder med fakturaer må finnes i 5 år. De arkiveres i stedet.
GRANT SELECT, INSERT, UPDATE ON customers TO regnskap_app;

-- MVA-koder etter SAF-T. «Unntatt» (6) og «0 %» (5) er forskjellige koder og kontoer.
CREATE TABLE services (
    id          uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id  uuid          NOT NULL REFERENCES companies (id),
    name        text          NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    unit        text          NOT NULL CHECK (unit IN ('time', 'stk', 'km', 'måned', 'dag')),
    unit_price  numeric(14,2) NOT NULL CHECK (unit_price >= 0 AND unit_price <= 10000000),
    vat_code    text          NOT NULL CHECK (vat_code IN ('3', '31', '33', '5', '6')),
    archived_at timestamptz,
    created_at  timestamptz   NOT NULL DEFAULT now(),
    updated_at  timestamptz   NOT NULL DEFAULT now(),
    version     integer       NOT NULL DEFAULT 0
);
CREATE INDEX services_company ON services (company_id, name);

ALTER TABLE services ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON services
    TO regnskap_app
    USING (company_id = current_company_id())
    WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE ON services TO regnskap_app;

-- Funksjonsbrytere for fase B. På for alle fordi systemet ikke er i produksjon ennå (se byggeplan fase B).
INSERT INTO feature_flags (key, description, state) VALUES
    ('kunder', 'Kunder', 'ALL'),
    ('tjenester', 'Mine tjenester', 'ALL');
