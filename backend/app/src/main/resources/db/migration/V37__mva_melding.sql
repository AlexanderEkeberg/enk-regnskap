-- MVA-meldinger brukeren har levert selv hos Skatteetaten. Hver rad er en hel melding slik den var ved levering.
-- En korrigert melding er en ny versjon. Den siste gjelder, og de gamle blir stående.
CREATE TABLE vat_returns (
    id                uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id        uuid          NOT NULL REFERENCES companies (id),
    year              integer       NOT NULL CHECK (year BETWEEN 2000 AND 2100),
    term              integer       NOT NULL CHECK (term BETWEEN 1 AND 6),
    version           integer       NOT NULL CHECK (version >= 1),
    delivered_on      date          NOT NULL,
    reference         text          CHECK (length(reference) BETWEEN 1 AND 100),
    -- Siste bilagsnummer i året da meldingen ble levert. Alt etter dette er bokført senere.
    last_entry_number integer       NOT NULL CHECK (last_entry_number >= 0),
    created_by        uuid          REFERENCES users (id),
    created_at        timestamptz   NOT NULL DEFAULT now(),
    UNIQUE (company_id, year, term, version),
    UNIQUE (company_id, id),
    -- Terminen må være over før meldingen kan være levert
    CHECK (delivered_on >= make_date(year, term * 2 - 1, 1) + interval '2 months')
);

-- Hele kroner, slik Skatteetaten krever. Øre kuttes på hver linje.
CREATE TABLE vat_return_lines (
    company_id uuid          NOT NULL,
    return_id  uuid          NOT NULL,
    vat_code   text          NOT NULL CHECK (vat_code IN ('3', '31', '33', '5', '6', '1', '11', '13')),
    base       numeric(14,0) NOT NULL,
    vat        numeric(14,0) NOT NULL CHECK (vat = 0 OR vat_code NOT IN ('5', '6')),
    PRIMARY KEY (return_id, vat_code),
    FOREIGN KEY (company_id, return_id) REFERENCES vat_returns (company_id, id)
);

ALTER TABLE vat_returns ENABLE ROW LEVEL SECURITY;
ALTER TABLE vat_return_lines ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON vat_returns TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
CREATE POLICY company_isolation ON vat_return_lines TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON vat_returns, vat_return_lines TO regnskap_app;

-- Leverte meldinger er låst, på samme måte som hovedboken
CREATE TRIGGER vat_returns_locked BEFORE UPDATE OR DELETE ON vat_returns
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER vat_returns_no_truncate BEFORE TRUNCATE ON vat_returns
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER vat_return_lines_locked BEFORE UPDATE OR DELETE ON vat_return_lines
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER vat_return_lines_no_truncate BEFORE TRUNCATE ON vat_return_lines
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

-- Et foretak med leverte meldinger kan ikke slettes fra drift. Samme feilkode som for bokført regnskap (V30).
CREATE FUNCTION company_has_vat_returns() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.vat_returns WHERE company_id = OLD.id) THEN
        RAISE EXCEPTION 'Foretaket har leverte MVA-meldinger og kan ikke slettes' USING ERRCODE = '55000';
    END IF;
    RETURN OLD;
END
$$;
REVOKE ALL ON FUNCTION company_has_vat_returns() FROM PUBLIC;
CREATE TRIGGER company_has_vat_returns BEFORE DELETE ON companies
    FOR EACH ROW EXECUTE FUNCTION company_has_vat_returns();

INSERT INTO feature_flags (key, description, state) VALUES ('mvamelding', 'MVA-melding: se over tallene og marker som levert', 'ALL');
