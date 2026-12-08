-- MVA-oppgjør: ved levering flyttes terminens MVA fra 270x/271x til 2740. Betaling føres mellom 2740 og 1920.
INSERT INTO accounts (number, name, type) VALUES ('7740', 'Øreavrunding', 'EXPENSE');

ALTER TABLE journal_entries DROP CONSTRAINT journal_entries_source_type_check;
ALTER TABLE journal_entries ADD CONSTRAINT journal_entries_source_type_check
    CHECK (source_type IN ('INVOICE', 'CREDIT_NOTE', 'MANUAL', 'PAYMENT', 'VOUCHER', 'VOUCHER_PAYMENT', 'VOUCHER_REVERSAL',
                           'VOUCHER_PAYMENT_REVERSAL', 'VAT_SETTLEMENT', 'VAT_PAYMENT'));

-- Betalt til Skatteetaten (positivt) eller mottatt fra dem (negativt). En angret betaling er en ny rad med motsatt beløp.
CREATE TABLE vat_payments (
    id               uuid          PRIMARY KEY,
    company_id       uuid          NOT NULL REFERENCES companies (id),
    year             integer       NOT NULL CHECK (year BETWEEN 2000 AND 2100),
    term             integer       NOT NULL CHECK (term BETWEEN 0 AND 6),
    paid_on          date          NOT NULL,
    amount           numeric(14,0) NOT NULL CHECK (amount <> 0),
    reverses_id      uuid          UNIQUE REFERENCES vat_payments (id),
    journal_entry_id uuid          NOT NULL REFERENCES journal_entries (id),
    created_by       uuid          REFERENCES users (id),
    created_at       timestamptz   NOT NULL DEFAULT now()
);
CREATE INDEX vat_payments_term ON vat_payments (company_id, year, term);
ALTER TABLE vat_payments ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON vat_payments TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON vat_payments TO regnskap_app;
CREATE TRIGGER vat_payments_locked BEFORE UPDATE OR DELETE ON vat_payments
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER vat_payments_no_truncate BEFORE TRUNCATE ON vat_payments
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

-- Fremmednøkler går utenom RLS, så foretaket sjekkes her
CREATE FUNCTION vat_payment_guard() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, public, pg_temp AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM public.vat_returns r WHERE r.company_id = NEW.company_id AND r.year = NEW.year AND r.term = NEW.term)
       OR NOT EXISTS (SELECT 1 FROM public.journal_entries e WHERE e.id = NEW.journal_entry_id AND e.company_id = NEW.company_id
                      AND e.source_type = 'VAT_PAYMENT' AND e.source_id = NEW.id) THEN
        RAISE EXCEPTION 'vat_payments: betalingen må gjelde en levert melding og en post i samme foretak';
    END IF;
    IF NEW.reverses_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM public.vat_payments p WHERE p.id = NEW.reverses_id
            AND p.company_id = NEW.company_id AND p.year = NEW.year AND p.term = NEW.term
            AND p.reverses_id IS NULL AND p.amount = -NEW.amount) THEN
        RAISE EXCEPTION 'vat_payments: angringen må gjelde en betaling for samme termin og beløp';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER vat_payment_guard BEFORE INSERT ON vat_payments
    FOR EACH ROW EXECUTE FUNCTION vat_payment_guard();
