ALTER TABLE company_invoice_settings
    ADD COLUMN letterhead_document_id uuid REFERENCES documents (id),
    ADD COLUMN pdf_template text NOT NULL DEFAULT 'CLASSIC' CHECK (pdf_template IN ('CLASSIC', 'MODERN', 'COMPACT', 'LETTERHEAD')),
    ADD COLUMN pdf_font text NOT NULL DEFAULT 'SANS' CHECK (pdf_font IN ('SANS', 'SERIF', 'MONO')),
    ADD COLUMN logo_right boolean NOT NULL DEFAULT false,
    ADD COLUMN margin_top integer NOT NULL DEFAULT 48 CHECK (margin_top BETWEEN 12 AND 60),
    ADD COLUMN margin_bottom integer NOT NULL DEFAULT 24 CHECK (margin_bottom BETWEEN 12 AND 45),
    ADD COLUMN margin_left integer NOT NULL DEFAULT 17 CHECK (margin_left BETWEEN 12 AND 35),
    ADD COLUMN margin_right integer NOT NULL DEFAULT 17 CHECK (margin_right BETWEEN 12 AND 35),
    ADD CHECK (pdf_template <> 'LETTERHEAD' OR letterhead_document_id IS NOT NULL);

ALTER TABLE invoices
    ADD COLUMN seller_letterhead_document_id uuid REFERENCES documents (id),
    ADD COLUMN seller_pdf_template text NOT NULL DEFAULT 'CLASSIC' CHECK (seller_pdf_template IN ('CLASSIC', 'MODERN', 'COMPACT', 'LETTERHEAD')),
    ADD COLUMN seller_pdf_font text NOT NULL DEFAULT 'SANS' CHECK (seller_pdf_font IN ('SANS', 'SERIF', 'MONO')),
    ADD COLUMN seller_logo_right boolean NOT NULL DEFAULT false,
    ADD COLUMN seller_margin_top integer NOT NULL DEFAULT 48 CHECK (seller_margin_top BETWEEN 12 AND 60),
    ADD COLUMN seller_margin_bottom integer NOT NULL DEFAULT 24 CHECK (seller_margin_bottom BETWEEN 12 AND 45),
    ADD COLUMN seller_margin_left integer NOT NULL DEFAULT 17 CHECK (seller_margin_left BETWEEN 12 AND 35),
    ADD COLUMN seller_margin_right integer NOT NULL DEFAULT 17 CHECK (seller_margin_right BETWEEN 12 AND 35),
    ADD CHECK (seller_pdf_template <> 'LETTERHEAD' OR seller_letterhead_document_id IS NOT NULL);

CREATE FUNCTION invoice_letterhead_same_company() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    file_id uuid := (to_jsonb(NEW) ->> TG_ARGV[0])::uuid;
BEGIN
    IF file_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM documents WHERE id = file_id AND company_id = NEW.company_id AND purpose = 'LETTERHEAD'
    ) THEN
        RAISE EXCEPTION 'Brevarket må tilhøre det samme foretaket';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER settings_letterhead_same_company BEFORE INSERT OR UPDATE OF letterhead_document_id ON company_invoice_settings
    FOR EACH ROW EXECUTE FUNCTION invoice_letterhead_same_company('letterhead_document_id');
CREATE TRIGGER invoice_letterhead_same_company BEFORE INSERT OR UPDATE OF seller_letterhead_document_id ON invoices
    FOR EACH ROW EXECUTE FUNCTION invoice_letterhead_same_company('seller_letterhead_document_id');

INSERT INTO feature_flags (key, description, state) VALUES ('fakturamaler', 'Fakturamaler og eget brevark', 'ALL');
