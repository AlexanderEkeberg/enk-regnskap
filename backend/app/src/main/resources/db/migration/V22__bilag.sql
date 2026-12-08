ALTER TABLE journal_entries DROP CONSTRAINT journal_entries_source_type_check;
ALTER TABLE journal_entries ADD CONSTRAINT journal_entries_source_type_check
    CHECK (source_type IN ('INVOICE', 'CREDIT_NOTE', 'MANUAL', 'PAYMENT', 'VOUCHER', 'VOUCHER_PAYMENT', 'VOUCHER_REVERSAL', 'VOUCHER_PAYMENT_REVERSAL'));

ALTER TABLE journal_lines DROP CONSTRAINT journal_lines_vat_code_check;
ALTER TABLE journal_lines ADD CONSTRAINT journal_lines_vat_code_check
    CHECK (vat_code IN ('3', '31', '33', '5', '6', '1', '11', '13'));

CREATE TABLE vouchers (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id uuid NOT NULL REFERENCES companies (id),
    document_id uuid NOT NULL REFERENCES documents (id),
    supplier_id uuid,
    supplier_name text,
    invoice_number text CHECK (length(invoice_number) <= 100),
    invoice_date date,
    due_date date,
    bank_account text CHECK (bank_account ~ '^[0-9]{11}$'),
    kid text CHECK (kid ~ '^[0-9]{2,25}$'),
    gross_total numeric(14,2) CHECK (gross_total > 0),
    paid_at_purchase boolean NOT NULL DEFAULT false,
    journal_id uuid REFERENCES journal_entries (id),
    updated_at timestamptz NOT NULL DEFAULT now(),
    created_at timestamptz NOT NULL DEFAULT now(),
    version integer NOT NULL DEFAULT 0,
    UNIQUE (company_id, id),
    UNIQUE (document_id),
    FOREIGN KEY (company_id, supplier_id) REFERENCES suppliers (company_id, id),
    CHECK (due_date IS NULL OR invoice_date IS NULL OR due_date >= invoice_date),
    CHECK (journal_id IS NULL OR (supplier_id IS NOT NULL AND supplier_name IS NOT NULL
        AND invoice_date IS NOT NULL AND gross_total IS NOT NULL))
);
CREATE INDEX vouchers_company ON vouchers (company_id, created_at DESC);
CREATE INDEX vouchers_supplier_invoice ON vouchers (company_id, supplier_id, lower(invoice_number)) WHERE journal_id IS NOT NULL;

CREATE TABLE voucher_lines (
    company_id uuid NOT NULL,
    voucher_id uuid NOT NULL,
    position integer NOT NULL CHECK (position BETWEEN 1 AND 200),
    description text CHECK (length(description) <= 200),
    account_number text NOT NULL REFERENCES accounts (number),
    gross numeric(14,2) NOT NULL CHECK (gross > 0),
    vat_rate integer NOT NULL CHECK (vat_rate IN (0, 12, 15, 25)),
    vat_amount numeric(14,2) NOT NULL CHECK (vat_amount >= 0 AND vat_amount < gross),
    PRIMARY KEY (voucher_id, position),
    FOREIGN KEY (company_id, voucher_id) REFERENCES vouchers (company_id, id)
);

ALTER TABLE vouchers ENABLE ROW LEVEL SECURITY;
ALTER TABLE voucher_lines ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON vouchers TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
CREATE POLICY company_isolation ON voucher_lines TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE ON vouchers TO regnskap_app;
GRANT SELECT, INSERT, DELETE ON voucher_lines TO regnskap_app;

CREATE FUNCTION voucher_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Bilag kan ikke slettes';
    END IF;
    IF TG_OP = 'UPDATE' AND (OLD.journal_id IS NOT NULL OR NEW.document_id <> OLD.document_id) THEN
        RAISE EXCEPTION 'Bokførte bilag og originaldokumenter kan ikke endres';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM documents WHERE id = NEW.document_id
                   AND company_id = NEW.company_id AND purpose = 'VOUCHER') THEN
        RAISE EXCEPTION 'Bilagsfilen må tilhøre samme foretak';
    END IF;
    IF NEW.journal_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM journal_entries WHERE id = NEW.journal_id AND company_id = NEW.company_id
          AND source_type = 'VOUCHER' AND source_id = NEW.id
    ) THEN
        RAISE EXCEPTION 'Posteringen må tilhøre bilaget';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER voucher_guard BEFORE INSERT OR UPDATE OR DELETE ON vouchers
    FOR EACH ROW EXECUTE FUNCTION voucher_guard();

CREATE FUNCTION voucher_line_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE posted uuid;
BEGIN
    SELECT journal_id INTO posted FROM vouchers WHERE id = coalesce(NEW.voucher_id, OLD.voucher_id) FOR UPDATE;
    IF posted IS NOT NULL THEN
        RAISE EXCEPTION 'Linjer på bokførte bilag kan ikke endres';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER voucher_line_guard BEFORE INSERT OR UPDATE OR DELETE ON voucher_lines
    FOR EACH ROW EXECUTE FUNCTION voucher_line_guard();
CREATE TRIGGER vouchers_no_truncate BEFORE TRUNCATE ON vouchers
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER voucher_lines_no_truncate BEFORE TRUNCATE ON voucher_lines
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

INSERT INTO feature_flags (key, description, state) VALUES ('bilag', 'Opplasting og bokføring av bilag', 'ALL');
