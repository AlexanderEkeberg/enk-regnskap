-- Fase B3: kontoplan og hovedbok (dobbelt bokholderi).
-- Bokførte poster endres aldri: ingen UPDATE/DELETE for noen, og hver post må gå i null ved commit.

-- Kontoplan etter NS 4102 (utvalg for ENK). Felles referansedata, ikke foretaksdata.
CREATE TABLE accounts (
    number text PRIMARY KEY CHECK (number ~ '^[0-9]{4}$'),
    name   text NOT NULL,
    type   text NOT NULL CHECK (type IN ('ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE'))
);
INSERT INTO accounts (number, name, type) VALUES
    ('1500', 'Kundefordringer', 'ASSET'),
    ('1920', 'Bankinnskudd', 'ASSET'),
    ('2000', 'Egenkapital', 'EQUITY'),
    ('2050', 'Annen egenkapital', 'EQUITY'),
    ('2400', 'Leverandørgjeld', 'LIABILITY'),
    ('2700', 'Utgående merverdiavgift, høy sats', 'LIABILITY'),
    ('2701', 'Utgående merverdiavgift, middels sats', 'LIABILITY'),
    ('2702', 'Utgående merverdiavgift, lav sats', 'LIABILITY'),
    ('2710', 'Inngående merverdiavgift, høy sats', 'ASSET'),
    ('2711', 'Inngående merverdiavgift, middels sats', 'ASSET'),
    ('2712', 'Inngående merverdiavgift, lav sats', 'ASSET'),
    ('2740', 'Oppgjørskonto merverdiavgift', 'LIABILITY'),
    ('3000', 'Salgsinntekt, avgiftspliktig', 'INCOME'),
    ('3100', 'Salgsinntekt, avgiftsfri', 'INCOME'),
    ('3200', 'Salgsinntekt, utenfor avgiftsområdet', 'INCOME'),
    ('4300', 'Innkjøp av varer for videresalg', 'EXPENSE'),
    ('6300', 'Leie lokale', 'EXPENSE'),
    ('6540', 'Inventar', 'EXPENSE'),
    ('6800', 'Kontorrekvisita', 'EXPENSE'),
    ('6900', 'Telefon', 'EXPENSE'),
    ('7100', 'Bilgodtgjørelse, oppgavepliktig', 'EXPENSE'),
    ('7140', 'Reise- og diettkostnad', 'EXPENSE'),
    ('7320', 'Reklamekostnad', 'EXPENSE'),
    ('7770', 'Bank- og kortgebyrer', 'EXPENSE'),
    ('8040', 'Renteinntekt', 'INCOME'),
    ('8140', 'Rentekostnad', 'EXPENSE');
GRANT SELECT ON accounts TO regnskap_app;

-- Bilagsnummer i serie per foretak og år. Raden låses ved tildeling, så nummer aldri hopper eller dobles.
CREATE TABLE journal_sequences (
    company_id  uuid    NOT NULL REFERENCES companies (id),
    fiscal_year integer NOT NULL CHECK (fiscal_year BETWEEN 2000 AND 2100),
    next_number integer NOT NULL CHECK (next_number >= 1),
    PRIMARY KEY (company_id, fiscal_year)
);
ALTER TABLE journal_sequences ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON journal_sequences TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT, UPDATE ON journal_sequences TO regnskap_app;

CREATE TABLE journal_entries (
    id           uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    company_id   uuid        NOT NULL REFERENCES companies (id),
    fiscal_year  integer     NOT NULL,
    entry_number integer     NOT NULL CHECK (entry_number >= 1),
    entry_date   date        NOT NULL,
    description  text        NOT NULL CHECK (length(description) BETWEEN 1 AND 300),
    source_type  text        NOT NULL CHECK (source_type IN ('INVOICE', 'CREDIT_NOTE', 'MANUAL')),
    source_id    uuid,
    created_by   uuid        REFERENCES users (id),
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (company_id, fiscal_year, entry_number),
    CHECK (fiscal_year = extract(year FROM entry_date))
);
-- Én bokføring per kilde (f.eks. faktura): hindrer dobbel bokføring ved nye forsøk
CREATE UNIQUE INDEX journal_entries_source ON journal_entries (company_id, source_type, source_id) WHERE source_id IS NOT NULL;

CREATE TABLE journal_lines (
    id             uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    entry_id       uuid          NOT NULL REFERENCES journal_entries (id),
    company_id     uuid          NOT NULL REFERENCES companies (id),
    line_number    integer       NOT NULL CHECK (line_number >= 1),
    account_number text          NOT NULL REFERENCES accounts (number),
    debit          numeric(14,2) NOT NULL DEFAULT 0 CHECK (debit >= 0),
    credit         numeric(14,2) NOT NULL DEFAULT 0 CHECK (credit >= 0),
    vat_code       text          CHECK (vat_code IN ('3', '31', '33', '5', '6')),
    customer_id    uuid          REFERENCES customers (id),
    description    text          CHECK (length(description) <= 300),
    UNIQUE (entry_id, line_number),
    -- Hver linje er enten debet eller kredit, aldri begge og aldri null
    CHECK ((debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0))
);
CREATE INDEX journal_lines_account ON journal_lines (company_id, account_number);
CREATE INDEX journal_lines_entry ON journal_lines (entry_id);

ALTER TABLE journal_entries ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON journal_entries TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
ALTER TABLE journal_lines ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_isolation ON journal_lines TO regnskap_app
    USING (company_id = current_company_id()) WITH CHECK (company_id = current_company_id());
GRANT SELECT, INSERT ON journal_entries, journal_lines TO regnskap_app;

-- Linjen må tilhøre samme foretak som posten
CREATE FUNCTION journal_line_same_company() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM journal_entries e WHERE e.id = NEW.entry_id AND e.company_id = NEW.company_id) THEN
        RAISE EXCEPTION 'journal_lines: linjen tilhører et annet foretak enn posten';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER journal_line_same_company BEFORE INSERT ON journal_lines
    FOR EACH ROW EXECUTE FUNCTION journal_line_same_company();

-- Sjekkes ved commit: hver post har minst to linjer og summen av debet = summen av kredit.
-- SECURITY DEFINER så sjekken ser alle linjer uavhengig av RLS.
CREATE FUNCTION journal_check_balance(entry uuid) RETURNS void
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
DECLARE
    lines integer;
    diff numeric;
BEGIN
    SELECT count(*), coalesce(sum(debit), 0) - coalesce(sum(credit), 0) INTO lines, diff
        FROM journal_lines WHERE entry_id = entry;
    IF lines < 2 THEN
        RAISE EXCEPTION 'journal_entries: posten % har færre enn to linjer', entry;
    END IF;
    IF diff <> 0 THEN
        RAISE EXCEPTION 'journal_entries: posten % går ikke i null (differanse %)', entry, diff;
    END IF;
END
$$;
REVOKE ALL ON FUNCTION journal_check_balance(uuid) FROM PUBLIC;

CREATE FUNCTION journal_entry_balanced() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
BEGIN
    PERFORM journal_check_balance(NEW.id);
    RETURN NULL;
END
$$;
CREATE FUNCTION journal_lines_balanced() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
BEGIN
    PERFORM journal_check_balance(NEW.entry_id);
    RETURN NULL;
END
$$;
CREATE CONSTRAINT TRIGGER journal_entry_balanced AFTER INSERT ON journal_entries
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION journal_entry_balanced();
CREATE CONSTRAINT TRIGGER journal_lines_balanced AFTER INSERT ON journal_lines
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION journal_lines_balanced();

-- Bokførte poster kan aldri endres eller slettes, heller ikke av eieren av tabellene.
CREATE FUNCTION journal_reject_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% kan ikke endres eller slettes (%). Korriger med en ny post.', TG_TABLE_NAME, TG_OP;
END
$$;
CREATE TRIGGER journal_entries_immutable BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER journal_entries_no_truncate BEFORE TRUNCATE ON journal_entries
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER journal_lines_immutable BEFORE UPDATE OR DELETE ON journal_lines
    FOR EACH ROW EXECUTE FUNCTION journal_reject_change();
CREATE TRIGGER journal_lines_no_truncate BEFORE TRUNCATE ON journal_lines
    FOR EACH STATEMENT EXECUTE FUNCTION journal_reject_change();

INSERT INTO feature_flags (key, description, state) VALUES ('regnskap', 'Hovedbok og rapporter', 'ALL');
