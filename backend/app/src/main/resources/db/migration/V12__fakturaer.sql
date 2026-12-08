-- Fase B4: fakturaer. Utkast kan endres og slettes; utstedte fakturaer er låst for alltid.

CREATE TABLE invoice_sequences (
    company_id  uuid    NOT NULL REFERENCES companies (id),
    fiscal_year integer NOT NULL CHECK (fiscal_year BETWEEN 2000 AND 2100),
    next_number integer NOT NULL CHECK (next_number >= 1),
    PRIMARY KEY (company_id, fiscal_year)
);

CREATE TABLE invoices (
    id                  uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id          uuid          NOT NULL REFERENCES companies (id),
    -- Klientens nøkkel for «lag utkast», så dobbel innsending gir ett utkast
    request_id          uuid,
    status              text          NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'ISSUED')),
    customer_id         uuid          NOT NULL REFERENCES customers (id),
    issue_date          date          NOT NULL,
    due_date            date          NOT NULL,
    delivery            text          NOT NULL CHECK (delivery IN ('EHF', 'EMAIL')),
    buyer_reference     text          CHECK (length(buyer_reference) <= 100),
    note                text          CHECK (length(note) <= 1000),
    -- Settes ved utstedelse
    fiscal_year         integer,
    invoice_number      integer       CHECK (invoice_number >= 1),
    subtotal            numeric(14,2) NOT NULL DEFAULT 0,
    vat_total           numeric(14,2) NOT NULL DEFAULT 0,
    total               numeric(14,2) NOT NULL DEFAULT 0,
    journal_entry_id    uuid          REFERENCES journal_entries (id),
    -- Kundens opplysninger slik de var da fakturaen ble utstedt
    customer_name       text,
    customer_org_number text,
    customer_email      text,
    customer_address    text,
    issued_at           timestamptz,
    issued_by           uuid          REFERENCES users (id),
    created_at          timestamptz   NOT NULL DEFAULT now(),
    updated_at          timestamptz   NOT NULL DEFAULT now(),
    version             integer       NOT NULL DEFAULT 0,
    CHECK (due_date >= issue_date),
    CHECK (status = 'DRAFT' OR (invoice_number IS NOT NULL AND fiscal_year = extract(year FROM issue_date)
        AND journal_entry_id IS NOT NULL AND issued_at IS NOT NULL AND customer_name IS NOT NULL AND total > 0)),
    UNIQUE (company_id, fiscal_year, invoice_number),
    UNIQUE (company_id, request_id)
);
CREATE INDEX invoices_company_status ON invoices (company_id, status, issue_date DESC);

CREATE TABLE invoice_lines (
    id          uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    invoice_id  uuid          NOT NULL REFERENCES invoices (id) ON DELETE CASCADE,
    company_id  uuid          NOT NULL REFERENCES companies (id),
    line_number integer       NOT NULL CHECK (line_number BETWEEN 1 AND 200),
    service_id  uuid          REFERENCES services (id),
    description text          NOT NULL CHECK (length(description) BETWEEN 1 AND 300),
    quantity    numeric(12,3) NOT NULL CHECK (quantity > 0 AND quantity <= 1000000),
    unit        text          NOT NULL CHECK (unit IN ('time', 'stk', 'km', 'måned', 'dag')),
    unit_price  numeric(14,2) NOT NULL CHECK (unit_price >= 0 AND unit_price <= 10000000),
    vat_code    text          NOT NULL CHECK (vat_code IN ('3', '31', '33', '5', '6')),
    net_amount  numeric(14,2) NOT NULL,
    vat_amount  numeric(14,2) NOT NULL CHECK (vat_amount >= 0),
    UNIQUE (invoice_id, line_number)
);
CREATE INDEX invoice_lines_invoice ON invoice_lines (invoice_id);

-- Sending av utstedte fakturaer (EHF eller e-post). Egen tabell, så fakturaen selv aldri endres.
CREATE TABLE invoice_deliveries (
    invoice_id   uuid        PRIMARY KEY REFERENCES invoices (id),
    company_id   uuid        NOT NULL REFERENCES companies (id),
    channel      text        NOT NULL CHECK (channel IN ('EHF', 'EMAIL')),
    status       text        NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'SENT', 'FAILED', 'MANUAL')),
    attempts     integer     NOT NULL DEFAULT 0,
    last_error   text,
    transport_ref text,
    updated_at   timestamptz NOT NULL DEFAULT now(),
    sent_at      timestamptz
);

ALTER TABLE invoice_sequences ENABLE ROW LEVEL SECURITY;
ALTER TABLE invoices ENABLE ROW LEVEL SECURITY;
ALTER TABLE invoice_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE invoice_deliveries ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON invoice_sequences TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
CREATE POLICY company_isolation ON invoices TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
CREATE POLICY company_isolation ON invoice_lines TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
CREATE POLICY company_isolation ON invoice_deliveries TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE ON invoice_sequences, invoice_deliveries TO regnskap_app;
-- DELETE bare for utkast (triggeren under stopper sletting av utstedte)
GRANT SELECT, INSERT, UPDATE, DELETE ON invoices, invoice_lines TO regnskap_app;

-- Utstedte fakturaer kan aldri endres eller slettes. Overgangen DRAFT → ISSUED er eneste lovlige endring.
CREATE FUNCTION invoice_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'ISSUED' THEN
        RAISE EXCEPTION 'invoices: utstedt faktura kan ikke endres eller slettes (%). Bruk kreditnota.', TG_OP;
    END IF;
    IF TG_OP = 'UPDATE' AND (NEW.company_id <> OLD.company_id OR NEW.id <> OLD.id) THEN
        RAISE EXCEPTION 'invoices: foretak og id kan ikke endres';
    END IF;
    RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END
$$;
CREATE TRIGGER invoice_guard BEFORE UPDATE OR DELETE ON invoices
    FOR EACH ROW EXECUTE FUNCTION invoice_guard();
CREATE TRIGGER invoices_no_truncate BEFORE TRUNCATE ON invoices
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

-- Linjer kan bare endres mens fakturaen er utkast, og må tilhøre samme foretak som fakturaen
CREATE FUNCTION invoice_line_guard() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
DECLARE
    rec invoice_lines := CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
    st text;
    owner uuid;
BEGIN
    SELECT status, company_id INTO st, owner FROM invoices WHERE id = rec.invoice_id;
    -- Fakturaen er allerede slettet (kaskade fra et utkast)
    IF NOT FOUND AND TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    IF st = 'ISSUED' THEN
        RAISE EXCEPTION 'invoice_lines: linjer på utstedt faktura kan ikke endres (%)', TG_OP;
    END IF;
    IF owner IS DISTINCT FROM rec.company_id THEN
        RAISE EXCEPTION 'invoice_lines: linjen tilhører et annet foretak enn fakturaen';
    END IF;
    RETURN rec;
END
$$;
CREATE TRIGGER invoice_line_guard BEFORE INSERT OR UPDATE OR DELETE ON invoice_lines
    FOR EACH ROW EXECUTE FUNCTION invoice_line_guard();
CREATE TRIGGER invoice_lines_no_truncate BEFORE TRUNCATE ON invoice_lines
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

INSERT INTO feature_flags (key, description, state) VALUES ('fakturering', 'Fakturaer', 'ALL');
