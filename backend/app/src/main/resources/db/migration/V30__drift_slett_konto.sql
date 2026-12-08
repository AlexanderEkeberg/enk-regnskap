-- Drift: slett en konto med foretak. Bare når ingenting er bokført: ingen posteringer, utstedte fakturaer,
-- betalinger, EHF-filer eller sendinger. Har kontoen regnskap, må den sperres i stedet (oppbevaringsplikt).
-- Ubokførte utkast, opplastede filer (logo, bilag som ikke er bokført), kunder og innstillinger slettes.

-- Sann bare inne i operations_delete_account: foretaket er merket for sletting i denne transaksjonen,
-- og koden kjører som eieren av tabellene (SECURITY DEFINER). Appens databasebruker kan ikke utløse dette.
CREATE FUNCTION company_being_deleted(p_company uuid) RETURNS boolean
    LANGUAGE sql STABLE SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT coalesce(current_setting('app.deleting_company', true), '') = p_company::text
       AND current_user = (SELECT pg_get_userbyid(relowner) FROM pg_class WHERE oid = 'public.companies'::regclass)
$$;

-- Dokumenter kan fortsatt aldri endres, og bare slettes sammen med et foretak uten regnskap
CREATE FUNCTION document_reject_change() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, public, pg_temp AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF public.company_being_deleted(OLD.company_id) THEN
            RETURN OLD;
        END IF;
    END IF;
    RAISE EXCEPTION '% kan ikke endres eller slettes (%). Korriger med en ny post.', TG_TABLE_NAME, TG_OP;
END
$$;
DROP TRIGGER documents_no_change ON documents;
CREATE TRIGGER documents_no_change BEFORE DELETE OR UPDATE ON documents
    FOR EACH ROW EXECUTE FUNCTION document_reject_change();

CREATE OR REPLACE FUNCTION voucher_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.journal_id IS NULL AND public.company_being_deleted(OLD.company_id) THEN
            RETURN OLD;
        END IF;
        RAISE EXCEPTION 'Bilag kan ikke slettes';
    END IF;
    IF TG_OP = 'UPDATE' AND (OLD.journal_id IS NOT NULL OR NEW.document_id <> OLD.document_id) THEN
        RAISE EXCEPTION 'Bokførte bilag og originaldokumenter kan ikke endres';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM documents WHERE id = NEW.document_id
                   AND company_id = NEW.company_id AND purpose = 'VOUCHER') THEN
        RAISE EXCEPTION 'Bilagsfilen må tilhøre samme foretak';
    END IF;
    IF NEW.journal_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM journal_entries WHERE id = NEW.journal_id AND company_id = NEW.company_id
          AND source_type = 'VOUCHER' AND source_id = NEW.id
    ) THEN
        RAISE EXCEPTION 'Posteringen må tilhøre bilaget';
    END IF;
    RETURN NEW;
END
$$;

CREATE OR REPLACE FUNCTION operations_event_types() RETURNS text[]
    LANGUAGE sql IMMUTABLE AS $$ SELECT ARRAY['COMPANY_REVIEWED', 'FEATURE_FLAG_CHANGED', 'ACCOUNT_BLOCKED', 'ACCOUNT_UNBLOCKED',
                   'ACCOUNT_UNLOCKED', 'SESSIONS_REVOKED', 'MAINTENANCE_CHANGED', 'BANNER_CHANGED',
                   'OUTBOX_RETRIED', 'JOB_RUN_REQUESTED', 'ACCOUNT_DELETED'] $$;

CREATE FUNCTION operations_delete_account(p_actor uuid, p_org text)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS $$
DECLARE v record;
BEGIN
    SELECT * INTO v FROM public.operations_account_owner(p_actor, p_org);
    PERFORM 1 FROM public.companies WHERE id = v.company FOR UPDATE;
    IF EXISTS (SELECT 1 FROM public.journal_entries WHERE company_id = v.company)
       OR EXISTS (SELECT 1 FROM public.invoices WHERE company_id = v.company AND status <> 'DRAFT')
       OR EXISTS (SELECT 1 FROM public.invoice_payments WHERE company_id = v.company)
       OR EXISTS (SELECT 1 FROM public.ehf_documents WHERE company_id = v.company)
       OR EXISTS (SELECT 1 FROM public.invoice_delivery_attempts WHERE company_id = v.company)
       OR EXISTS (SELECT 1 FROM public.vouchers WHERE company_id = v.company AND journal_id IS NOT NULL) THEN
        RAISE EXCEPTION 'Kontoen har bokført regnskap og kan ikke slettes. Sperr den i stedet.'
            USING ERRCODE = 'object_not_in_prerequisite_state';
    END IF;

    PERFORM set_config('app.deleting_company', v.company::text, true);
    DELETE FROM public.invoice_deliveries WHERE company_id = v.company;
    DELETE FROM public.invoices WHERE company_id = v.company;
    DELETE FROM public.invoice_sequences WHERE company_id = v.company;
    DELETE FROM public.journal_sequences WHERE company_id = v.company;
    DELETE FROM public.voucher_lines WHERE company_id = v.company;
    DELETE FROM public.vouchers WHERE company_id = v.company;
    DELETE FROM public.company_invoice_settings WHERE company_id = v.company;
    DELETE FROM public.documents WHERE company_id = v.company;
    DELETE FROM public.mail_imported_messages WHERE company_id = v.company;
    DELETE FROM public.company_mail_connections WHERE company_id = v.company;
    DELETE FROM public.company_ehf_connections WHERE company_id = v.company;
    DELETE FROM public.ehf_usage WHERE company_id = v.company;
    DELETE FROM public.customers WHERE company_id = v.company;
    DELETE FROM public.services WHERE company_id = v.company;
    DELETE FROM public.suppliers WHERE company_id = v.company;
    DELETE FROM public.outbox WHERE company_id = v.company;
    DELETE FROM public.feature_flag_companies WHERE company_id = v.company;
    DELETE FROM public.company_setup_guide WHERE company_id = v.company;
    DELETE FROM public.account_approvals WHERE company_id = v.company;
    DELETE FROM public.companies WHERE id = v.company;
    PERFORM set_config('app.deleting_company', '', true);

    DELETE FROM public.spring_session WHERE principal_name = v.owner::text;
    DELETE FROM public.user_entities WHERE name = v.owner::text;
    DELETE FROM public.users WHERE id = v.owner;

    -- Revisjonssporet beholder hendelsen med org.nr.; e-post og navn lagres ikke
    PERFORM public.record_operations_event(p_actor, v.company, 'ACCOUNT_DELETED', jsonb_build_object('orgNumber', p_org));
END
$$;
REVOKE ALL ON FUNCTION operations_delete_account(uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION operations_delete_account(uuid, text) TO regnskap_operations;

-- Driftsloggen viser org.nr. for slettede kontoer (foretaket finnes ikke lenger)
CREATE OR REPLACE VIEW operations_events AS
    SELECT a.id, a.occurred_at, a.event_type, c.name AS company_name,
           CASE a.event_type
               WHEN 'COMPANY_REVIEWED' THEN a.details ->> 'decision'
               WHEN 'FEATURE_FLAG_CHANGED' THEN concat(a.details ->> 'key', ' → ', a.details ->> 'state')
               WHEN 'MAINTENANCE_CHANGED' THEN a.details ->> 'on'
               WHEN 'SESSIONS_REVOKED' THEN a.details ->> 'count'
               WHEN 'JOB_RUN_REQUESTED' THEN a.details ->> 'job'
               WHEN 'ACCOUNT_DELETED' THEN a.details ->> 'orgNumber'
           END AS detail
    FROM audit_log a
    LEFT JOIN companies c ON c.id = a.company_id
    WHERE a.event_type = ANY (operations_event_types())
       OR (a.event_type = 'LOGIN_SUCCEEDED'
           AND EXISTS (SELECT 1 FROM users u WHERE u.id = a.actor_user_id AND u.role = 'OPERATOR'));
