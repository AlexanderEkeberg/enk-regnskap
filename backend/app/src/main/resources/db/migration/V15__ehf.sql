-- Fase B7: EHF (Peppol BIS Billing 3.0) og sporbar sending.

-- EHF krever strukturert adresse (gate, postnummer, sted). Kopieres ved utstedelse, som resten av øyeblikksbildet.
ALTER TABLE invoices
    ADD COLUMN seller_address_line   text,
    ADD COLUMN seller_postal_code    text,
    ADD COLUMN seller_city           text,
    ADD COLUMN customer_address_line text,
    ADD COLUMN customer_postal_code  text,
    ADD COLUMN customer_city         text;

-- Neste automatiske forsøk, når sendingen har feilet og prøves igjen
ALTER TABLE invoice_deliveries ADD COLUMN next_attempt_at timestamptz;

-- EHF-filen slik den ble sendt. Lages én gang og brukes ved nye forsøk, så mottakeren alltid får samme dokument.
CREATE TABLE ehf_documents (
    invoice_id    uuid        PRIMARY KEY REFERENCES invoices (id),
    company_id    uuid        NOT NULL REFERENCES companies (id),
    document_type text        NOT NULL CHECK (document_type IN ('INVOICE', 'CREDIT_NOTE')),
    -- Peppol-ID, f.eks. 0192:964948798
    recipient     text        NOT NULL CHECK (recipient ~ '^0192:[0-9]{9}$'),
    xml           text        NOT NULL,
    sha256        text        NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- Hvert sendeforsøk, vellykket eller ikke (sporbarhet)
CREATE TABLE invoice_delivery_attempts (
    id            bigserial   PRIMARY KEY,
    invoice_id    uuid        NOT NULL REFERENCES invoices (id),
    company_id    uuid        NOT NULL REFERENCES companies (id),
    channel       text        NOT NULL CHECK (channel IN ('EHF', 'EMAIL')),
    outcome       text        NOT NULL CHECK (outcome IN ('SENT', 'FAILED', 'MANUAL')),
    transport_ref text,
    error         text        CHECK (length(error) <= 500),
    attempted_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX invoice_delivery_attempts_invoice ON invoice_delivery_attempts (invoice_id, id);

ALTER TABLE ehf_documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE invoice_delivery_attempts ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON ehf_documents TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
CREATE POLICY company_isolation ON invoice_delivery_attempts TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON ehf_documents, invoice_delivery_attempts TO regnskap_app;
GRANT USAGE ON SEQUENCE invoice_delivery_attempts_id_seq TO regnskap_app;

-- Sendte dokumenter og forsøk endres aldri
CREATE TRIGGER ehf_documents_immutable BEFORE UPDATE OR DELETE ON ehf_documents
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER ehf_documents_no_truncate BEFORE TRUNCATE ON ehf_documents
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER invoice_delivery_attempts_immutable BEFORE UPDATE OR DELETE ON invoice_delivery_attempts
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();

-- Dokumentet må høre til en utstedt faktura i samme foretak
CREATE FUNCTION ehf_document_target() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
DECLARE
    st text;
    owner uuid;
BEGIN
    SELECT status, company_id INTO st, owner FROM invoices WHERE id = NEW.invoice_id;
    IF st IS DISTINCT FROM 'ISSUED' OR owner IS DISTINCT FROM NEW.company_id THEN
        RAISE EXCEPTION 'ehf_documents: bare utstedte fakturaer i samme foretak';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER ehf_document_target BEFORE INSERT ON ehf_documents
    FOR EACH ROW EXECUTE FUNCTION ehf_document_target();

INSERT INTO feature_flags (key, description, state) VALUES ('ehf', 'EHF via Peppol', 'ALL');
