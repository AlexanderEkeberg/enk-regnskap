DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'regnskap_operations') THEN
        CREATE ROLE regnskap_operations NOLOGIN;
    END IF;
END
$$;
ALTER ROLE regnskap_operations NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS;
GRANT USAGE ON SCHEMA public TO regnskap_operations;

CREATE TABLE operator_enrollments (
    user_id uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    token_hash text NOT NULL UNIQUE CHECK (token_hash ~ '^[a-f0-9]{64}$'),
    expires_at timestamptz NOT NULL,
    used_at timestamptz
);
GRANT SELECT, UPDATE (used_at) ON operator_enrollments TO regnskap_app;

-- Drift kan lese godkjenningsmetadata, mens RLS fortsatt gjelder for begge roller.
CREATE POLICY operations_company_read ON companies FOR SELECT TO regnskap_operations USING (true);
CREATE POLICY operations_company_review ON companies FOR UPDATE TO regnskap_operations
    USING (approval_status = 'PENDING') WITH CHECK (approval_status IN ('APPROVED', 'REJECTED'));
GRANT SELECT (id, org_number, name, approval_status, created_at) ON companies TO regnskap_operations;
GRANT UPDATE (approval_status, updated_at) ON companies TO regnskap_operations;

CREATE POLICY operations_review_insert ON account_approvals FOR INSERT TO regnskap_operations WITH CHECK (true);
GRANT INSERT (company_id, decision, decided_by) ON account_approvals TO regnskap_operations;

CREATE POLICY operations_flag_companies ON feature_flag_companies TO regnskap_operations USING (true) WITH CHECK (true);
GRANT SELECT ON feature_flags TO regnskap_operations;
GRANT UPDATE (state, updated_by, updated_at) ON feature_flags TO regnskap_operations;
GRANT SELECT, INSERT, DELETE ON feature_flag_companies TO regnskap_operations;

INSERT INTO feature_flags (key, description) VALUES ('aktivitetsoversikt', 'Aktivitetsoversikt for foretaket');

-- Drift ser kun egne hendelsestyper og utvalgte felt. Resten av revisjonssporet er utilgjengelig.
CREATE VIEW operations_events AS
    SELECT id, occurred_at, event_type FROM audit_log
    WHERE event_type IN ('COMPANY_REVIEWED', 'FEATURE_FLAG_CHANGED');
GRANT SELECT ON operations_events TO regnskap_operations;

CREATE FUNCTION record_operations_event(p_actor uuid, p_company uuid, p_type text, p_details jsonb)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
BEGIN
    IF p_type NOT IN ('COMPANY_REVIEWED', 'FEATURE_FLAG_CHANGED')
        OR NOT EXISTS (SELECT 1 FROM public.users WHERE id = p_actor AND role = 'OPERATOR' AND status = 'ACTIVE') THEN
        RAISE EXCEPTION 'Ugyldig driftshendelse' USING ERRCODE = 'insufficient_privilege';
    END IF;
    INSERT INTO public.audit_log (actor_user_id, company_id, event_type, details)
    VALUES (p_actor, p_company, p_type, p_details);
END
$$;
REVOKE ALL ON FUNCTION record_operations_event(uuid, uuid, text, jsonb) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION record_operations_event(uuid, uuid, text, jsonb) TO regnskap_operations;
