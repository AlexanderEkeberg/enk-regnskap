-- Appens databasebruker. Migreringene kjøres av eieren (migreringsbrukeren), mens appen
-- kobler til som regnskap_app: ingen eierskap, ingen superbruker, kan ikke omgå Row Level Security.
-- Passordet og LOGIN settes etter hver migrering av AppDatabaseUserCallback (fra miljøvariabel),
-- så det aldri står i en migreringsfil.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'regnskap_app') THEN
        CREATE ROLE regnskap_app NOLOGIN;
    END IF;
END
$$;

ALTER ROLE regnskap_app NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS;

-- Ingen andre enn eieren skal kunne lage objekter i skjemaet.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO regnskap_app;

-- Hjelpefunksjon for Row Level Security: foretaket som gjelder for transaksjonen.
-- Appen setter verdien med set_config('app.company_id', ..., true) i starten av hver transaksjon.
-- Ikke satt (eller tom) gir NULL, og da slipper ingen rader gjennom.
CREATE FUNCTION current_company_id() RETURNS uuid
    LANGUAGE sql STABLE
AS $$
    SELECT nullif(current_setting('app.company_id', true), '')::uuid
$$;
