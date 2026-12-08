-- Et utkast kan lagres før konto og beløp er valgt på linjene. Bokføring krever at alt er fylt ut.
ALTER TABLE voucher_lines ALTER COLUMN account_number DROP NOT NULL, ALTER COLUMN gross DROP NOT NULL;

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
    IF NEW.journal_id IS NOT NULL AND EXISTS (
        SELECT 1 FROM voucher_lines WHERE voucher_id = NEW.id AND (account_number IS NULL OR gross IS NULL)
    ) THEN
        RAISE EXCEPTION 'Alle linjene må ha konto og beløp før bilaget bokføres';
    END IF;
    RETURN NEW;
END
$$;
