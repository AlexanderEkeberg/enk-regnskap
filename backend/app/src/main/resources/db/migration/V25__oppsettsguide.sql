CREATE TABLE company_setup_guide (
    company_id uuid PRIMARY KEY REFERENCES companies (id),
    status text NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'HIDDEN', 'DONE')),
    step integer NOT NULL CHECK (step BETWEEN 1 AND 3),
    version integer NOT NULL CHECK (version > 0)
);
ALTER TABLE company_setup_guide ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON company_setup_guide TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE ON company_setup_guide TO regnskap_app;
INSERT INTO feature_flags (key, description, state) VALUES ('oppsettsguide', 'Oppsettsguide for foretaket', 'ALL');
