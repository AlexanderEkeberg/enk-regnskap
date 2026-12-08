-- Revisjonsspor som ikke kan endres.
--  * Appen har bare INSERT og SELECT.
--  * En trigger stopper UPDATE, DELETE og TRUNCATE for alle, også eieren.
--  * Hver rad har hash av forrige rad (hash-kjede). audit_log_verify() finner brudd.
--  * id, tidspunkt og hasher settes av databasen, ikke av appen.
-- Ikke RLS: tabellen har også hendelser uten foretak (mislykket innlogging, drift).
-- Lesing for brukeren går gjennom audit-modulen, som filtrerer på foretak.

CREATE TABLE audit_log (
    id             bigint      PRIMARY KEY,
    occurred_at    timestamptz NOT NULL,
    actor_user_id  uuid,
    company_id     uuid,
    event_type     text        NOT NULL CHECK (event_type ~ '^[A-Z][A-Z0-9_]*$'),
    details        jsonb       NOT NULL DEFAULT '{}'::jsonb,
    ip_address     inet,
    prev_hash      bytea       NOT NULL,
    hash           bytea       NOT NULL
);
CREATE INDEX audit_log_company ON audit_log (company_id, id);
CREATE INDEX audit_log_actor ON audit_log (actor_user_id, id);

-- Hashen regnes ut fra forrige hash og radens innhold i et fast tekstformat.
CREATE FUNCTION audit_log_hash(
    p_prev bytea, p_id bigint, p_occurred_at timestamptz, p_actor uuid, p_company uuid,
    p_event_type text, p_details jsonb, p_ip inet
) RETURNS bytea
    LANGUAGE sql IMMUTABLE
AS $$
    SELECT sha256(convert_to(concat_ws('|',
        encode(p_prev, 'hex'),
        p_id::text,
        to_char(p_occurred_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        coalesce(p_actor::text, ''),
        coalesce(p_company::text, ''),
        p_event_type,
        p_details::text,
        coalesce(host(p_ip), '')
    ), 'UTF8'))
$$;

CREATE FUNCTION audit_log_before_insert() RETURNS trigger
    LANGUAGE plpgsql
AS $$
DECLARE
    last_row audit_log%ROWTYPE;
BEGIN
    -- Én skriver om gangen, så kjeden blir lineær og uten hull. Låsen slippes ved commit.
    PERFORM pg_advisory_xact_lock(hashtext('audit_log'));

    SELECT * INTO last_row FROM audit_log ORDER BY id DESC LIMIT 1;

    NEW.id          := coalesce(last_row.id, 0) + 1;
    NEW.occurred_at := clock_timestamp();
    NEW.prev_hash   := coalesce(last_row.hash, '\x0000000000000000000000000000000000000000000000000000000000000000'::bytea);
    NEW.hash        := audit_log_hash(NEW.prev_hash, NEW.id, NEW.occurred_at, NEW.actor_user_id,
                                      NEW.company_id, NEW.event_type, NEW.details, NEW.ip_address);
    RETURN NEW;
END
$$;

CREATE FUNCTION audit_log_reject_change() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'audit_log kan ikke endres eller slettes (%)', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END
$$;

CREATE TRIGGER audit_log_chain BEFORE INSERT ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_before_insert();
CREATE TRIGGER audit_log_no_update_delete BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_reject_change();
CREATE TRIGGER audit_log_no_truncate BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_reject_change();

-- Går gjennom hele kjeden og returnerer id-en til første rad som ikke stemmer (NULL = alt i orden).
CREATE FUNCTION audit_log_verify() RETURNS bigint
    LANGUAGE plpgsql STABLE
AS $$
DECLARE
    r audit_log%ROWTYPE;
    expected_prev bytea := '\x0000000000000000000000000000000000000000000000000000000000000000'::bytea;
    expected_id bigint := 1;
BEGIN
    FOR r IN SELECT * FROM audit_log ORDER BY id LOOP
        IF r.id <> expected_id
           OR r.prev_hash <> expected_prev
           OR r.hash <> audit_log_hash(r.prev_hash, r.id, r.occurred_at, r.actor_user_id,
                                       r.company_id, r.event_type, r.details, r.ip_address) THEN
            RETURN r.id;
        END IF;
        expected_prev := r.hash;
        expected_id := r.id + 1;
    END LOOP;
    RETURN NULL;
END
$$;

GRANT SELECT, INSERT ON audit_log TO regnskap_app;
GRANT EXECUTE ON FUNCTION audit_log_verify() TO regnskap_app;
