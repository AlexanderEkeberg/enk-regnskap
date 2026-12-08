-- C1: filer (logo nå, brevark og bilag senere). C2: logo og farge på fakturaen.
-- Filene ligger i databasen, så de er med i backupen. Bilag skal oppbevares i 5 år (bokføringsloven § 13):
-- derfor bare INSERT. En ny logo er en ny fil; den gamle blir liggende for fakturaer som bruker den.

CREATE TABLE documents (
    id           uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id   uuid        NOT NULL REFERENCES companies (id),
    purpose      text        NOT NULL CHECK (purpose IN ('LOGO', 'LETTERHEAD', 'VOUCHER')),
    filename     text        NOT NULL CHECK (length(filename) BETWEEN 1 AND 200),
    content_type text        NOT NULL CHECK (content_type IN ('application/pdf', 'image/png', 'image/jpeg', 'application/xml')),
    size_bytes   integer     NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    sha256       text        NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    content      bytea       NOT NULL,
    uploaded_by  uuid        REFERENCES users (id),
    uploaded_at  timestamptz NOT NULL DEFAULT now(),
    CHECK (octet_length(content) = size_bytes)
);
CREATE INDEX documents_company ON documents (company_id, purpose, uploaded_at DESC);
ALTER TABLE documents ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON documents TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON documents TO regnskap_app;
CREATE TRIGGER documents_no_change BEFORE UPDATE OR DELETE ON documents
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER documents_no_truncate BEFORE TRUNCATE ON documents
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

-- Utseendet på PDF-fakturaen
ALTER TABLE company_invoice_settings
    ADD COLUMN logo_document_id uuid REFERENCES documents (id),
    ADD COLUMN accent_color text CHECK (accent_color ~ '^#[0-9A-F]{6}$');
-- Kopieres ved utstedelse, så en utstedt faktura beholder utseendet sitt
ALTER TABLE invoices
    ADD COLUMN seller_logo_document_id uuid REFERENCES documents (id),
    ADD COLUMN seller_accent_color text CHECK (seller_accent_color ~ '^#[0-9A-F]{6}$');

-- Logoen må tilhøre samme foretak og være en logo
CREATE FUNCTION invoice_logo_same_company() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.logo_document_id IS NOT NULL AND NOT EXISTS (
            SELECT 1 FROM documents d WHERE d.id = NEW.logo_document_id AND d.company_id = NEW.company_id
              AND d.purpose = 'LOGO') THEN
        RAISE EXCEPTION 'company_invoice_settings: logoen tilhører et annet foretak eller er ikke en logo';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER invoice_logo_same_company BEFORE INSERT OR UPDATE ON company_invoice_settings
    FOR EACH ROW EXECUTE FUNCTION invoice_logo_same_company();
