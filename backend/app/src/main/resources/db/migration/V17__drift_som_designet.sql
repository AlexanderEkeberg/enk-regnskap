-- Drift etter designet: EHF per foretak denne måneden, og søkerens navn og e-post mens kontoen venter.

-- Tellere per foretak. Antall sendte EHF denne måneden (aldri innhold eller beløp).
CREATE OR REPLACE VIEW operations_accounts AS
    SELECT c.org_number,
           u.status AS account_status,
           CASE WHEN u.locked_until > now() THEN u.locked_until END AS locked_until,
           (SELECT max(a.occurred_at) FROM audit_log a
             WHERE a.actor_user_id = u.id AND a.event_type = 'LOGIN_SUCCEEDED') AS last_login_at,
           EXISTS (SELECT 1 FROM user_entities e JOIN user_credentials k ON k.user_entity_user_id = e.id
                    WHERE e.name = u.id::text) AS has_passkey,
           EXISTS (SELECT 1 FROM totp_secrets t WHERE t.user_id = u.id AND t.confirmed_at IS NOT NULL) AS has_totp,
           (SELECT count(*) FROM spring_session s
             WHERE s.principal_name = u.id::text AND s.expiry_time > (extract(epoch FROM now()) * 1000)::bigint) AS active_sessions,
           (SELECT count(*) FROM invoice_deliveries d
             WHERE d.company_id = c.id AND d.channel = 'EHF' AND d.status = 'SENT'
               AND d.sent_at >= date_trunc('month', now() AT TIME ZONE 'Europe/Oslo') AT TIME ZONE 'Europe/Oslo') AS ehf_month
    FROM companies c JOIN users u ON u.id = c.owner_user_id;

-- Søkeren bak en konto som venter: drift må kunne sjekke at personen er innehaver av foretaket
-- (navnet mot Enhetsregisteret) og kunne ta kontakt. Forsvinner fra visningen når kontoen er behandlet.
CREATE VIEW operations_pending_applicants AS
    SELECT c.org_number, u.full_name, u.email, c.legal_form, c.created_at AS registered_at
    FROM companies c JOIN users u ON u.id = c.owner_user_id
    WHERE c.approval_status = 'PENDING';
GRANT SELECT ON operations_pending_applicants TO regnskap_operations;

-- Når en funksjonsbryter sist ble endret
GRANT SELECT (updated_at) ON feature_flags TO regnskap_operations;
