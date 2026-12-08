-- Årstermin: hvor ofte foretaket leverer MVA-melding, fra og med et år. Uten rad gjelder tomånedlige terminer.
CREATE TABLE vat_term_choices (
    company_id uuid        NOT NULL REFERENCES companies (id) ON DELETE CASCADE,
    from_year  integer     NOT NULL CHECK (from_year BETWEEN 2000 AND 2100),
    annual     boolean     NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (company_id, from_year)
);
ALTER TABLE vat_term_choices ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON vat_term_choices TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, DELETE ON vat_term_choices TO regnskap_app;

-- Termin 0 er hele året
ALTER TABLE vat_returns DROP CONSTRAINT vat_returns_term_check;
ALTER TABLE vat_returns ADD CONSTRAINT vat_returns_term_check CHECK (term BETWEEN 0 AND 6);
ALTER TABLE vat_returns DROP CONSTRAINT vat_returns_check;
ALTER TABLE vat_returns ADD CONSTRAINT vat_returns_check CHECK (delivered_on >= CASE WHEN term = 0
    THEN make_date(year + 1, 1, 1) ELSE (make_date(year, term * 2 - 1, 1) + interval '2 months')::date END);

-- Samme år kan aldri ha både årsmelding og terminmeldinger. Da ville MVA blitt meldt to ganger.
CREATE FUNCTION vat_returns_one_kind() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, public, pg_temp AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.vat_returns WHERE company_id = NEW.company_id AND year = NEW.year
               AND (term = 0) <> (NEW.term = 0)) THEN
        RAISE EXCEPTION 'Året har allerede meldinger med en annen terminlengde';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER vat_returns_one_kind BEFORE INSERT ON vat_returns
    FOR EACH ROW EXECUTE FUNCTION vat_returns_one_kind();
