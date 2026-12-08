package no.aeregnskap.accounting;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import no.aeregnskap.identity.CurrentUsers;

/**
 * Bokfører poster i hovedboken. Må kalles i en transaksjon der foretaket er satt (CompanyContext),
 * slik at posten havner hos riktig foretak (RLS) og lagres atomisk sammen med f.eks. fakturaen.
 */
@Component
public class Ledger {

    private final JdbcClient jdbc;

    Ledger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PostedEntry post(JournalDraft draft) {
        validate(draft);
        int year = draft.date().getYear();
        // Neste bilagsnummer. Raden låses til transaksjonen er ferdig, så serien får aldri hull eller dubletter.
        int number = jdbc.sql("""
            INSERT INTO journal_sequences (company_id, fiscal_year, next_number) VALUES (current_company_id(), ?, 2)
            ON CONFLICT (company_id, fiscal_year) DO UPDATE SET next_number = journal_sequences.next_number + 1
            RETURNING next_number - 1
            """).param(year).query(Integer.class).single();
        UUID actor = CurrentUsers.current().map(u -> u.id()).orElse(null);
        UUID id = jdbc.sql("""
            INSERT INTO journal_entries (company_id, fiscal_year, entry_number, entry_date, description, source_type, source_id, created_by)
            VALUES (current_company_id(), ?, ?, ?, ?, ?, ?, ?) RETURNING id
            """).params(year, number, draft.date(), draft.description(), draft.sourceType(), draft.sourceId(), actor)
            .query(UUID.class).single();
        int lineNo = 1;
        for (JournalDraft.Line line : draft.lines()) {
            jdbc.sql("""
                INSERT INTO journal_lines (entry_id, company_id, line_number, account_number, debit, credit, vat_code, customer_id, description)
                VALUES (?, current_company_id(), ?, ?, ?, ?, ?, ?, ?)
                """).params(id, lineNo++, line.account(), line.debit(), line.credit(), line.vatCode(), line.customerId(),
                    line.description()).update();
        }
        return new PostedEntry(id, year, number);
    }

    /** Samme kontroller som databasen gjør ved commit, men med tydelig feil før noe skrives. */
    static void validate(JournalDraft draft) {
        if (draft.date() == null || draft.description() == null || draft.description().isBlank()) {
            throw new IllegalArgumentException("Posten mangler dato eller tekst");
        }
        if (draft.lines().size() < 2) {
            throw new IllegalArgumentException("En post må ha minst to linjer");
        }
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        var accounts = new HashSet<String>();
        for (JournalDraft.Line line : draft.lines()) {
            BigDecimal d = line.debit() == null ? BigDecimal.ZERO : line.debit();
            BigDecimal c = line.credit() == null ? BigDecimal.ZERO : line.credit();
            if (d.signum() < 0 || c.signum() < 0 || (d.signum() == 0) == (c.signum() == 0)) {
                throw new IllegalArgumentException("Hver linje må ha enten debet eller kredit, større enn null");
            }
            if (d.scale() > 2 || c.scale() > 2) {
                throw new IllegalArgumentException("Beløp kan ha maks to desimaler");
            }
            debit = debit.add(d);
            credit = credit.add(c);
            accounts.add(line.account());
        }
        if (debit.compareTo(credit) != 0) {
            throw new IllegalArgumentException("Posten går ikke i null: debet " + debit + ", kredit " + credit);
        }
    }
}
