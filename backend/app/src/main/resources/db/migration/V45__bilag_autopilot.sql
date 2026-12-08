-- Bilag leses og sorteres når de kommer inn. Avlesingen er bare et forslag: kolonnene brukeren bokfører fra,
-- fylles først når brukeren lagrer. «kind» erstatter det grove hintet fra V32.
ALTER TABLE vouchers
    ADD COLUMN kind text CHECK (kind IN ('INVOICE', 'RECEIPT', 'CREDIT_NOTE', 'REMINDER', 'UNSURE', 'OTHER')),
    ADD COLUMN reading jsonb CHECK (octet_length(reading::text) <= 200000),
    -- Satt: vedlegget ligger i «Andre vedlegg» og slettes etter 30 dager hvis brukeren ikke flytter det
    ADD COLUMN set_aside_at timestamptz,
    ADD CONSTRAINT vouchers_set_aside CHECK (set_aside_at IS NULL
        OR (journal_id IS NULL AND rejected_at IS NULL AND source = 'EMAIL'));
UPDATE vouchers SET kind = 'OTHER' WHERE hint = 'NOT_INVOICE' AND journal_id IS NULL;
ALTER TABLE vouchers DROP COLUMN hint, DROP COLUMN hint_checked;

-- Sletting er fortsatt sperret for appens databasebruker. Unntakene krever at koden kjører som eieren av tabellene:
-- et foretak uten regnskap som slettes (V30), og «Andre vedlegg» som har ligget i 30 dager.
CREATE OR REPLACE FUNCTION voucher_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.journal_id IS NULL AND (public.company_being_deleted(OLD.company_id)
            OR (public.purging_attachments() AND OLD.set_aside_at < now() - interval '30 days')) THEN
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

CREATE FUNCTION purging_attachments() RETURNS boolean
    LANGUAGE sql STABLE SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT coalesce(current_setting('app.purging_attachments', true), '') = 'on'
       AND current_user = (SELECT pg_get_userbyid(relowner) FROM pg_class WHERE oid = 'public.companies'::regclass)
$$;

CREATE OR REPLACE FUNCTION document_reject_change() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, public, pg_temp AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF public.company_being_deleted(OLD.company_id)
            OR (public.purging_attachments() AND OLD.purpose = 'VOUCHER' AND OLD.uploaded_at < now() - interval '30 days') THEN
            RETURN OLD;
        END IF;
    END IF;
    RAISE EXCEPTION '% kan ikke endres eller slettes (%). Korriger med en ny post.', TG_TABLE_NAME, TG_OP;
END
$$;

-- Sletter vedlegg som har ligget i «Andre vedlegg» i mer enn 30 dager. Gir antallet per foretak til revisjonssporet.
-- Jobben kan ikke velge hva som slettes, og får ikke se innholdet.
CREATE FUNCTION purge_other_attachments() RETURNS TABLE (company uuid, deleted bigint)
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp AS $$
DECLARE
    v_vouchers uuid[];
    v_documents uuid[];
BEGIN
    SELECT array_agg(o.id), array_agg(o.document_id) INTO v_vouchers, v_documents FROM (
        SELECT v.id, v.document_id FROM public.vouchers v
        WHERE v.set_aside_at < now() - interval '30 days' AND v.journal_id IS NULL
        ORDER BY v.set_aside_at LIMIT 500 FOR UPDATE SKIP LOCKED) o;
    IF v_vouchers IS NULL THEN
        RETURN;
    END IF;
    PERFORM set_config('app.purging_attachments', 'on', true);
    DELETE FROM public.voucher_lines l WHERE l.voucher_id = ANY (v_vouchers);
    DELETE FROM public.vouchers v WHERE v.id = ANY (v_vouchers);
    RETURN QUERY
        WITH files AS (DELETE FROM public.documents d WHERE d.id = ANY (v_documents) RETURNING d.company_id)
        SELECT f.company_id, count(*) FROM files f GROUP BY f.company_id;
    PERFORM set_config('app.purging_attachments', '', true);
END
$$;
REVOKE ALL ON FUNCTION purge_other_attachments() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION purge_other_attachments() TO regnskap_app;
CREATE INDEX vouchers_set_aside_at ON vouchers (set_aside_at) WHERE set_aside_at IS NOT NULL;

-- E-posten som forbindelsen falt ut på, og hvor mange ganger på rad. Etter tre forsøk hoppes den over.
ALTER TABLE company_mail_connections
    ADD COLUMN failed_uid bigint,
    ADD COLUMN failed_count integer NOT NULL DEFAULT 0;

INSERT INTO feature_flags (key, description, state)
VALUES ('bilagsautopilot', 'Les og sorter bilag når de kommer inn, med «Andre vedlegg»', 'ALL');
