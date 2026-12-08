-- Fase B6: opplysninger som må stå på fakturaen (bokføringsforskriften § 5-1-1) og leveringsdato.

CREATE TABLE company_invoice_settings (
    company_id    uuid        PRIMARY KEY REFERENCES companies (id),
    address_line  text        NOT NULL CHECK (length(address_line) BETWEEN 1 AND 200),
    postal_code   text        NOT NULL CHECK (postal_code ~ '^[0-9]{4}$'),
    city          text        NOT NULL CHECK (length(city) BETWEEN 1 AND 100),
    -- Norsk kontonummer, 11 sifre med kontrollsiffer (sjekkes i koden)
    bank_account  text        NOT NULL CHECK (bank_account ~ '^[0-9]{11}$'),
    email         text        CHECK (length(email) <= 254),
    phone         text        CHECK (length(phone) <= 30),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       integer     NOT NULL DEFAULT 0
);
ALTER TABLE company_invoice_settings ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON company_invoice_settings TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE ON company_invoice_settings TO regnskap_app;

-- Selgerens opplysninger kopieres til fakturaen ved utstedelse, som kundens
ALTER TABLE invoices
    ADD COLUMN delivery_date date,
    ADD COLUMN seller_name text,
    ADD COLUMN seller_org_number text,
    ADD COLUMN seller_vat_registered boolean,
    ADD COLUMN seller_address text,
    ADD COLUMN seller_bank_account text,
    ADD COLUMN seller_email text,
    ADD COLUMN seller_phone text;
