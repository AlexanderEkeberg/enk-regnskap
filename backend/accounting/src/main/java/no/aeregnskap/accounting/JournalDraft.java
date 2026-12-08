package no.aeregnskap.accounting;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * En post som skal bokføres.
 *
 * @param sourceType hva posten kommer fra, for eksempel {@code INVOICE}, {@code VOUCHER} eller {@code VAT_SETTLEMENT}
 * @param sourceId   faktura/kreditnota posten gjelder. Samme kilde kan bare bokføres én gang.
 */
public record JournalDraft(LocalDate date, String description, String sourceType, UUID sourceId, List<Line> lines) {

    public JournalDraft {
        lines = List.copyOf(lines);
    }

    /** Én linje: enten debet eller kredit (det andre er null). */
    public record Line(String account, BigDecimal debit, BigDecimal credit, String vatCode, UUID customerId, String description) {

        public static Line debit(String account, BigDecimal amount, String description) {
            return new Line(account, amount, BigDecimal.ZERO, null, null, description);
        }

        public static Line credit(String account, BigDecimal amount, String description) {
            return new Line(account, BigDecimal.ZERO, amount, null, null, description);
        }

        public Line vat(String code) {
            return new Line(account, debit, credit, code, customerId, description);
        }

        public Line customer(UUID id) {
            return new Line(account, debit, credit, vatCode, id, description);
        }
    }
}
