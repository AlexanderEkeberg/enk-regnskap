CREATE TABLE suppliers (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id uuid NOT NULL REFERENCES companies (id),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    org_number text CHECK (org_number ~ '^[0-9]{9}$'),
    email text CHECK (length(email) <= 254),
    address_line text CHECK (length(address_line) <= 200),
    postal_code text CHECK (postal_code ~ '^[0-9A-Za-z -]{2,10}$'),
    city text CHECK (length(city) <= 100),
    archived_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    version integer NOT NULL DEFAULT 0,
    UNIQUE (company_id, id)
);
CREATE INDEX suppliers_company ON suppliers (company_id, name);
CREATE UNIQUE INDEX suppliers_active_org_number ON suppliers (company_id, org_number)
    WHERE org_number IS NOT NULL AND archived_at IS NULL;

ALTER TABLE suppliers ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON suppliers TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE ON suppliers TO regnskap_app;
INSERT INTO feature_flags (key, description, state) VALUES ('leverandorer', 'Leverandørregister', 'ALL');
