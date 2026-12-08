-- Kvittering fra Recommand: «sendt» betyr bare at aksesspunktet har tatt imot. Levert eller feilet kommer
-- senere (webhook fra Recommand, og kontroll hvert 10. minutt som reserve).
ALTER TABLE invoice_deliveries
    ADD COLUMN confirmation            text CHECK (confirmation IN ('PENDING', 'DELIVERED', 'FAILED')),
    ADD COLUMN confirmation_at         timestamptz,
    ADD COLUMN confirmation_error      text CHECK (length(confirmation_error) <= 500),
    ADD COLUMN confirmation_checked_at timestamptz;
CREATE INDEX invoice_deliveries_pending_confirmation ON invoice_deliveries (company_id) WHERE confirmation = 'PENDING';

-- Webhook per foretak og grensen i Recommand-planen (gratis: 25 dokumenter i måneden)
ALTER TABLE company_ehf_connections
    ADD COLUMN monthly_limit      integer NOT NULL DEFAULT 25 CHECK (monthly_limit BETWEEN 1 AND 100000),
    ADD COLUMN webhook_id         text CHECK (length(webhook_id) <= 200),
    ADD COLUMN webhook_token      text UNIQUE CHECK (webhook_token ~ '^[A-Za-z0-9_-]{32,64}$'),
    ADD COLUMN webhook_secret_enc bytea;

-- Hvert dokument sendt via foretakets egen Recommand-konto (teller mot månedsgrensen). Bare INSERT.
CREATE TABLE ehf_usage (
    company_id  uuid        NOT NULL REFERENCES companies (id),
    document_id text        NOT NULL CHECK (length(document_id) BETWEEN 1 AND 200),
    playground  boolean     NOT NULL,
    sent_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (company_id, document_id)
);
ALTER TABLE ehf_usage ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON ehf_usage TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON ehf_usage TO regnskap_app;

-- Webhooken kommer uten innlogging: tokenet i adressen gir bare foretakets id. Signaturen sjekkes etterpå.
CREATE FUNCTION ehf_webhook_company(token text) RETURNS uuid
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT company_id FROM company_ehf_connections WHERE webhook_token = token
$$;
REVOKE ALL ON FUNCTION ehf_webhook_company(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ehf_webhook_company(text) TO regnskap_app;

-- Foretak med EHF som venter på kvittering (de siste 14 dagene)
CREATE FUNCTION ehf_pending_confirmations() RETURNS SETOF uuid
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT DISTINCT company_id FROM invoice_deliveries
    WHERE confirmation = 'PENDING' AND sent_at > now() - interval '14 days'
$$;
REVOKE ALL ON FUNCTION ehf_pending_confirmations() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ehf_pending_confirmations() TO regnskap_app;
