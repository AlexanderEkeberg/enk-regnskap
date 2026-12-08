-- Fase B5: kreditnota. Lagres som eget dokument i invoices (kind = CREDIT_NOTE) med egen nummerserie,
-- og bokføres som motpostering. Den opprinnelige fakturaen endres aldri.

ALTER TABLE invoices
    ADD COLUMN kind text NOT NULL DEFAULT 'INVOICE' CHECK (kind IN ('INVOICE', 'CREDIT_NOTE')),
    ADD COLUMN credits_invoice_id uuid REFERENCES invoices (id),
    ADD COLUMN credit_reason text CHECK (length(credit_reason) BETWEEN 1 AND 300),
    ADD CONSTRAINT invoices_credit_note_shape CHECK (
        (kind = 'INVOICE' AND credits_invoice_id IS NULL AND credit_reason IS NULL)
        OR (kind = 'CREDIT_NOTE' AND credits_invoice_id IS NOT NULL AND credit_reason IS NOT NULL));

-- Nummer: fakturaer og kreditnotaer har hver sin serie
ALTER TABLE invoices DROP CONSTRAINT invoices_company_id_fiscal_year_invoice_number_key;
ALTER TABLE invoices ADD CONSTRAINT invoices_number_unique UNIQUE (company_id, kind, fiscal_year, invoice_number);
ALTER TABLE invoice_sequences ADD COLUMN kind text NOT NULL DEFAULT 'INVOICE' CHECK (kind IN ('INVOICE', 'CREDIT_NOTE'));
ALTER TABLE invoice_sequences DROP CONSTRAINT invoice_sequences_pkey;
ALTER TABLE invoice_sequences ADD PRIMARY KEY (company_id, kind, fiscal_year);

-- Hvilken fakturalinje en kreditnotalinje krediterer (for delvis kreditering)
ALTER TABLE invoice_lines ADD COLUMN credits_line_id uuid REFERENCES invoice_lines (id);
CREATE INDEX invoice_lines_credits ON invoice_lines (credits_line_id) WHERE credits_line_id IS NOT NULL;
CREATE INDEX invoices_credits ON invoices (credits_invoice_id) WHERE credits_invoice_id IS NOT NULL;

-- Kreditnotaen må gjelde en utstedt faktura i samme foretak
CREATE FUNCTION invoice_credit_target() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
BEGIN
    IF NEW.kind = 'CREDIT_NOTE' AND NOT EXISTS (
        SELECT 1 FROM invoices o WHERE o.id = NEW.credits_invoice_id AND o.company_id = NEW.company_id
            AND o.kind = 'INVOICE' AND o.status = 'ISSUED') THEN
        RAISE EXCEPTION 'invoices: kreditnota må gjelde en utstedt faktura i samme foretak';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER invoice_credit_target BEFORE INSERT ON invoices
    FOR EACH ROW EXECUTE FUNCTION invoice_credit_target();
