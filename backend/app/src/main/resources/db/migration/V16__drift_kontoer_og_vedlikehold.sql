-- Drift steg 2: kontohandlinger, sikkerhetstall, vedlikeholdsmodus og melding til brukerne.
-- Driftsrollen får fortsatt ingen tilgang til regnskapsdata: bare visninger med tellere og
-- statusfelt, og funksjoner som gjør én avgrenset handling og skriver den i revisjonssporet.

-- Vedlikehold og melding til alle brukere. Én rad.
CREATE TABLE system_settings (
    id           boolean     PRIMARY KEY DEFAULT true CHECK (id),
    maintenance  boolean     NOT NULL DEFAULT false,
    banner       text        CHECK (banner IS NULL OR char_length(banner) BETWEEN 1 AND 300),
    updated_by   uuid        REFERENCES users (id),
    updated_at   timestamptz NOT NULL DEFAULT now()
);
INSERT INTO system_settings DEFAULT VALUES;
GRANT SELECT ON system_settings TO regnskap_app;
GRANT SELECT ON system_settings TO regnskap_operations;
GRANT UPDATE (maintenance, banner, updated_by, updated_at) ON system_settings TO regnskap_operations;

-- Kontostatus per foretak: aldri e-post, passord eller regnskapstall.
CREATE VIEW operations_accounts AS
    SELECT c.org_number,
           u.status AS account_status,
           CASE WHEN u.locked_until > now() THEN u.locked_until END AS locked_until,
           (SELECT max(a.occurred_at) FROM audit_log a
             WHERE a.actor_user_id = u.id AND a.event_type = 'LOGIN_SUCCEEDED') AS last_login_at,
           EXISTS (SELECT 1 FROM user_entities e JOIN user_credentials k ON k.user_entity_user_id = e.id
                    WHERE e.name = u.id::text) AS has_passkey,
           EXISTS (SELECT 1 FROM totp_secrets t WHERE t.user_id = u.id AND t.confirmed_at IS NOT NULL) AS has_totp,
           (SELECT count(*) FROM spring_session s
             WHERE s.principal_name = u.id::text AND s.expiry_time > (extract(epoch FROM now()) * 1000)::bigint) AS active_sessions
    FROM companies c JOIN users u ON u.id = c.owner_user_id;
GRANT SELECT ON operations_accounts TO regnskap_operations;

-- Sikkerhetstall: bare tellere.
CREATE VIEW operations_security_stats AS
    SELECT
        (SELECT count(*) FROM audit_log
          WHERE event_type = 'LOGIN_FAILED'
            AND occurred_at >= date_trunc('day', now() AT TIME ZONE 'Europe/Oslo') AT TIME ZONE 'Europe/Oslo') AS failed_logins_today,
        (SELECT count(*) FROM audit_log
          WHERE event_type = 'ACCOUNT_LOCKED' AND occurred_at >= now() - interval '24 hours') AS lockouts_24h,
        (SELECT count(*) FROM users WHERE locked_until > now()) AS locked_now,
        (SELECT count(*) FROM users WHERE status = 'DISABLED') AS blocked_now;
GRANT SELECT ON operations_security_stats TO regnskap_operations;

-- Hendelsestypene drift kan skrive og se.
CREATE OR REPLACE FUNCTION operations_event_types() RETURNS text[] LANGUAGE sql IMMUTABLE
AS $$ SELECT ARRAY['COMPANY_REVIEWED', 'FEATURE_FLAG_CHANGED', 'ACCOUNT_BLOCKED', 'ACCOUNT_UNBLOCKED',
                   'ACCOUNT_UNLOCKED', 'SESSIONS_REVOKED', 'MAINTENANCE_CHANGED', 'BANNER_CHANGED',
                   'OUTBOX_RETRIED', 'JOB_RUN_REQUESTED'] $$;

CREATE OR REPLACE FUNCTION record_operations_event(p_actor uuid, p_company uuid, p_type text, p_details jsonb)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
BEGIN
    IF NOT (p_type = ANY (public.operations_event_types()))
        OR NOT EXISTS (SELECT 1 FROM public.users WHERE id = p_actor AND role = 'OPERATOR' AND status = 'ACTIVE') THEN
        RAISE EXCEPTION 'Ugyldig driftshendelse' USING ERRCODE = 'insufficient_privilege';
    END IF;
    INSERT INTO public.audit_log (actor_user_id, company_id, event_type, details)
    VALUES (p_actor, p_company, p_type, p_details);
END
$$;

-- Driftsloggen: drifts egne handlinger og driftskontoens innlogginger. Bare utvalgte detaljer.
DROP VIEW operations_events;
CREATE VIEW operations_events AS
    SELECT a.id, a.occurred_at, a.event_type, c.name AS company_name,
           CASE a.event_type
               WHEN 'COMPANY_REVIEWED' THEN a.details ->> 'decision'
               WHEN 'FEATURE_FLAG_CHANGED' THEN concat(a.details ->> 'key', ' → ', a.details ->> 'state')
               WHEN 'MAINTENANCE_CHANGED' THEN a.details ->> 'on'
               WHEN 'SESSIONS_REVOKED' THEN a.details ->> 'count'
               WHEN 'JOB_RUN_REQUESTED' THEN a.details ->> 'job'
           END AS detail
    FROM audit_log a
    LEFT JOIN companies c ON c.id = a.company_id
    WHERE a.event_type = ANY (operations_event_types())
       OR (a.event_type = 'LOGIN_SUCCEEDED'
           AND EXISTS (SELECT 1 FROM users u WHERE u.id = a.actor_user_id AND u.role = 'OPERATOR'));
GRANT SELECT ON operations_events TO regnskap_operations;

-- Felles sjekk: aktiv driftskonto, og eieren av et godkjent eller ventende foretak (aldri en driftskonto).
CREATE FUNCTION operations_account_owner(p_actor uuid, p_org text, OUT owner uuid, OUT company uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM public.users WHERE id = p_actor AND role = 'OPERATOR' AND status = 'ACTIVE') THEN
        RAISE EXCEPTION 'Krever driftskonto' USING ERRCODE = 'insufficient_privilege';
    END IF;
    SELECT c.owner_user_id, c.id INTO owner, company
    FROM public.companies c JOIN public.users u ON u.id = c.owner_user_id
    WHERE c.org_number = p_org AND u.role = 'USER';
    IF owner IS NULL THEN
        RAISE EXCEPTION 'Fant ikke kontoen' USING ERRCODE = 'no_data_found';
    END IF;
END
$$;
REVOKE ALL ON FUNCTION operations_account_owner(uuid, text) FROM PUBLIC;

-- Sperr eller opphev sperring. Sperring logger også ut alle økter. Data slettes ikke.
CREATE FUNCTION operations_set_blocked(p_actor uuid, p_org text, p_blocked boolean)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
DECLARE v record;
BEGIN
    SELECT * INTO v FROM public.operations_account_owner(p_actor, p_org);
    UPDATE public.users SET status = CASE WHEN p_blocked THEN 'DISABLED' ELSE 'ACTIVE' END, updated_at = now()
    WHERE id = v.owner AND status <> CASE WHEN p_blocked THEN 'DISABLED' ELSE 'ACTIVE' END;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Kontoen har allerede denne statusen' USING ERRCODE = 'check_violation';
    END IF;
    IF p_blocked THEN
        DELETE FROM public.spring_session WHERE principal_name = v.owner::text;
    END IF;
    PERFORM public.record_operations_event(p_actor, v.company,
        CASE WHEN p_blocked THEN 'ACCOUNT_BLOCKED' ELSE 'ACCOUNT_UNBLOCKED' END, '{}'::jsonb);
END
$$;

-- Opphev låsing etter for mange feil passord.
CREATE FUNCTION operations_unlock(p_actor uuid, p_org text)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
DECLARE v record;
BEGIN
    SELECT * INTO v FROM public.operations_account_owner(p_actor, p_org);
    UPDATE public.users SET locked_until = NULL, failed_login_count = 0, updated_at = now()
    WHERE id = v.owner AND locked_until > now();
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Kontoen er ikke låst' USING ERRCODE = 'check_violation';
    END IF;
    PERFORM public.record_operations_event(p_actor, v.company, 'ACCOUNT_UNLOCKED', '{}'::jsonb);
END
$$;

-- Logg ut overalt: sletter alle økter for eieren.
CREATE FUNCTION operations_revoke_sessions(p_actor uuid, p_org text)
RETURNS integer LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
DECLARE v record; n integer;
BEGIN
    SELECT * INTO v FROM public.operations_account_owner(p_actor, p_org);
    DELETE FROM public.spring_session WHERE principal_name = v.owner::text;
    GET DIAGNOSTICS n = ROW_COUNT;
    PERFORM public.record_operations_event(p_actor, v.company, 'SESSIONS_REVOKED', jsonb_build_object('count', n));
    RETURN n;
END
$$;

REVOKE ALL ON FUNCTION operations_set_blocked(uuid, text, boolean), operations_unlock(uuid, text),
    operations_revoke_sessions(uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION operations_set_blocked(uuid, text, boolean), operations_unlock(uuid, text),
    operations_revoke_sessions(uuid, text) TO regnskap_operations;

-- Utsending: tellere per kanal og en liste over sendinger som feiler. Ingen fakturainnhold,
-- fakturanummer eller beløp; bare foretak, kanal, antall forsøk og tidspunkt.
CREATE VIEW operations_delivery_stats AS
    SELECT
        count(*) FILTER (WHERE status = 'SENT' AND sent_at >= date_trunc('day', now() AT TIME ZONE 'Europe/Oslo') AT TIME ZONE 'Europe/Oslo') AS sent_today,
        count(*) FILTER (WHERE status = 'SENT' AND channel = 'EHF'
                          AND sent_at >= date_trunc('month', now() AT TIME ZONE 'Europe/Oslo') AT TIME ZONE 'Europe/Oslo') AS ehf_sent_month,
        count(*) FILTER (WHERE status = 'SENT' AND channel = 'EMAIL'
                          AND sent_at >= date_trunc('day', now() AT TIME ZONE 'Europe/Oslo') AT TIME ZONE 'Europe/Oslo') AS email_sent_today,
        count(*) FILTER (WHERE status = 'QUEUED') AS queued,
        count(*) FILTER (WHERE status = 'FAILED') AS failed,
        count(*) FILTER (WHERE status = 'MANUAL') AS manual
    FROM invoice_deliveries;
GRANT SELECT ON operations_delivery_stats TO regnskap_operations;

CREATE VIEW operations_failed_deliveries AS
    SELECT c.name AS company_name, d.channel, d.attempts, d.updated_at, d.next_attempt_at
    FROM invoice_deliveries d JOIN companies c ON c.id = d.company_id
    WHERE d.status = 'FAILED'
    ORDER BY d.updated_at DESC
    LIMIT 20;
GRANT SELECT ON operations_failed_deliveries TO regnskap_operations;

-- Utboksen: tellere og hendelser som venter på nytt forsøk etter en feil. Aldri payload.
CREATE VIEW operations_outbox AS
    SELECT o.id, o.event_type, c.name AS company_name, o.created_at, o.attempts, o.last_error AS error_reference,
           o.available_at
    FROM outbox o LEFT JOIN companies c ON c.id = o.company_id
    WHERE o.processed_at IS NULL AND o.attempts > 0
    ORDER BY o.id
    LIMIT 20;
GRANT SELECT ON operations_outbox TO regnskap_operations;

CREATE VIEW operations_outbox_stats AS
    SELECT
        count(*) FILTER (WHERE processed_at IS NULL) AS pending,
        count(*) FILTER (WHERE processed_at IS NULL AND attempts > 0) AS retrying,
        count(*) FILTER (WHERE processed_at >= date_trunc('day', now() AT TIME ZONE 'Europe/Oslo') AT TIME ZONE 'Europe/Oslo') AS processed_today
    FROM outbox;
GRANT SELECT ON operations_outbox_stats TO regnskap_operations;

-- «Prøv nå»: neste forsøk med en gang i stedet for å vente. Endrer ikke hva som sendes.
CREATE FUNCTION operations_retry_outbox(p_actor uuid, p_id bigint)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
DECLARE v_company uuid;
BEGIN
    UPDATE public.outbox SET available_at = now() WHERE id = p_id AND processed_at IS NULL
    RETURNING company_id INTO v_company;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Hendelsen venter ikke lenger' USING ERRCODE = 'no_data_found';
    END IF;
    PERFORM public.record_operations_event(p_actor, v_company, 'OUTBOX_RETRIED', jsonb_build_object('id', p_id));
END
$$;
REVOKE ALL ON FUNCTION operations_retry_outbox(uuid, bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION operations_retry_outbox(uuid, bigint) TO regnskap_operations;

-- Databaseendringer som er kjørt (versjonsnummer og tidspunkt).
GRANT SELECT (installed_rank, version, installed_on, success) ON flyway_schema_history TO regnskap_operations;
