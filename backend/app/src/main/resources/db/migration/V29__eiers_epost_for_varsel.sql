-- Varsler til foretakets eier (f.eks. «EHF ble ikke levert»). Gir bare e-postadressen til eieren av
-- foretaket som allerede er satt i transaksjonen (RLS-konteksten), ikke andres.
CREATE FUNCTION company_owner_email() RETURNS text
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT u.email FROM companies c JOIN users u ON u.id = c.owner_user_id WHERE c.id = current_company_id()
$$;
REVOKE ALL ON FUNCTION company_owner_email() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION company_owner_email() TO regnskap_app;
