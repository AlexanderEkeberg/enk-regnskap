-- Fakturaen: «Foretaksregisteret» og leveringssted (bokføringsforskriften § 5-1-1, foretaksregisterloven § 10-2),
-- og «Marker som betalt» med bokføring. Bank er ikke koblet til (besluttet 6.12.2026); betaling registreres manuelt.

-- Om foretaket er registrert i Foretaksregisteret. Hentes fra Enhetsregisteret ved registrering.
ALTER TABLE companies ADD COLUMN business_registered boolean NOT NULL DEFAULT false;
-- Kopieres til fakturaen ved utstedelse, som resten av selgerens opplysninger
ALTER TABLE invoices ADD COLUMN seller_business_registered boolean;
-- Hvor tjenesten ble levert. Tomt betyr kundens adresse.
ALTER TABLE invoices ADD COLUMN delivery_place text CHECK (length(delivery_place) BETWEEN 1 AND 120);

-- Betaling bokføres som egen post (debet 1920, kredit 1500)
ALTER TABLE journal_entries DROP CONSTRAINT journal_entries_source_type_check;
ALTER TABLE journal_entries ADD CONSTRAINT journal_entries_source_type_check
    CHECK (source_type IN ('INVOICE', 'CREDIT_NOTE', 'MANUAL', 'PAYMENT'));

-- Betalinger og angrede betalinger. Bare INSERT: en angret betaling får en ny rad som peker på den.
CREATE TABLE invoice_payments (
    id               uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id       uuid          NOT NULL REFERENCES companies (id),
    invoice_id       uuid          NOT NULL REFERENCES invoices (id),
    kind             text          NOT NULL CHECK (kind IN ('PAYMENT', 'REVERSAL')),
    paid_on          date          NOT NULL,
    amount           numeric(14,2) NOT NULL CHECK (amount > 0),
    reverses_id      uuid          UNIQUE REFERENCES invoice_payments (id),
    journal_entry_id uuid          NOT NULL REFERENCES journal_entries (id),
    created_by       uuid          REFERENCES users (id),
    created_at       timestamptz   NOT NULL DEFAULT now(),
    CHECK ((kind = 'REVERSAL') = (reverses_id IS NOT NULL))
);
CREATE INDEX invoice_payments_invoice ON invoice_payments (invoice_id);
ALTER TABLE invoice_payments ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON invoice_payments TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON invoice_payments TO regnskap_app;
CREATE TRIGGER invoice_payments_no_change BEFORE UPDATE OR DELETE ON invoice_payments
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER invoice_payments_no_truncate BEFORE TRUNCATE ON invoice_payments
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

-- Betalingen må gjelde en utstedt faktura (ikke kreditnota) i samme foretak
CREATE FUNCTION invoice_payment_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM invoices i WHERE i.id = NEW.invoice_id AND i.company_id = NEW.company_id
                   AND i.status = 'ISSUED' AND i.kind = 'INVOICE') THEN
        RAISE EXCEPTION 'invoice_payments: betaling må gjelde en utstedt faktura i samme foretak';
    END IF;
    IF NEW.reverses_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM invoice_payments p WHERE p.id = NEW.reverses_id
                   AND p.invoice_id = NEW.invoice_id AND p.kind = 'PAYMENT' AND p.amount = NEW.amount) THEN
        RAISE EXCEPTION 'invoice_payments: angringen må gjelde en betaling av samme faktura og beløp';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER invoice_payment_guard BEFORE INSERT ON invoice_payments
    FOR EACH ROW EXECUTE FUNCTION invoice_payment_guard();
