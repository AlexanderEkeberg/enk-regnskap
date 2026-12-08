-- Foretaket. Én bruker = ett ENK (owner_user_id er unik).
-- Alle tabeller med foretaksdata har Row Level Security: appen ser bare rader for
-- current_company_id(), som settes per transaksjon ut fra innlogget bruker.

CREATE TABLE companies (
    id                   uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_user_id        uuid        NOT NULL UNIQUE REFERENCES users (id),
    org_number           char(9)     NOT NULL UNIQUE CHECK (org_number ~ '^[0-9]{9}$'),
    name                 text        NOT NULL,
    legal_form           text        NOT NULL CHECK (legal_form = 'ENK'),   -- bare ENK i første versjon
    approval_status      text        NOT NULL DEFAULT 'PENDING'
                                     CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    vat_registered       boolean     NOT NULL DEFAULT false,
    register_data        jsonb,                                  -- svaret fra Enhetsregisteret
    register_fetched_at  timestamptz,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE companies ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON companies
    TO regnskap_app
    USING (id = current_company_id())
    WITH CHECK (id = current_company_id());

-- Brukes ved innlogging for å finne brukerens foretak før company_id er satt.
-- Kjører som eier (SECURITY DEFINER) og gir bare ut id-en, ingen andre data.
CREATE FUNCTION company_id_for_user(p_user_id uuid) RETURNS uuid
    LANGUAGE sql STABLE SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
    SELECT id FROM companies WHERE owner_user_id = p_user_id
$$;
REVOKE ALL ON FUNCTION company_id_for_user(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION company_id_for_user(uuid) TO regnskap_app;

-- Ikke DELETE: foretak slettes ikke fra appen (oppbevaringsplikt).
GRANT SELECT, INSERT, UPDATE ON companies TO regnskap_app;
