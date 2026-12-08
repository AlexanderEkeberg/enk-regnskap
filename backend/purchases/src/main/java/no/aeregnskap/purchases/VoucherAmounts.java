package no.aeregnskap.purchases;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import no.aeregnskap.accounting.JournalDraft;
import no.aeregnskap.platform.web.ApiProblem;

final class VoucherAmounts {
    private VoucherAmounts() { }

    /** Satsen for tjenester fra utlandet. MVA-en står ikke på bilaget, så vi regner den ut. */
    private static final BigDecimal FOREIGN_RATE = new BigDecimal("0.25");
    private static final String FOREIGN_CODE = "86";

    /** @param foreignService tjeneste kjøpt fra utlandet uten MVA på fakturaen. Sats og MVA-beløp er da 0. */
    record Input(String description, String account, BigDecimal gross, int vatRate, BigDecimal vatAmount, Boolean foreignService) {
        Input {
            foreignService = Boolean.TRUE.equals(foreignService);
        }
    }

    /** @param complete {@code true} ved bokføring. Et utkast kan mangle konto og beløp, og MVA-en trenger ikke å stemme ennå. */
    static List<Input> verify(List<Input> raw, Set<String> accounts, boolean vatRegistered, boolean complete) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > 200) {
            throw ApiProblem.invalid("TOO_MANY_LINES", "Et bilag kan inneholde maks 200 linjer.");
        }
        return raw.stream().map(line -> {
            String account = line == null ? null : Vouchers.text(line.account(), 10);
            if (line == null || (account == null ? complete : !accounts.contains(account))) {
                throw ApiProblem.invalid("INVALID_EXPENSE_ACCOUNT", "Velg en kostnadskonto på hver linje.");
            }
            var gross = line.gross() == null && !complete ? null : amount(line.gross(), false);
            var vat = amount(line.vatAmount() == null ? BigDecimal.ZERO : line.vatAmount(), true);
            int rate = line.vatRate();
            if ((rate != 0 || line.foreignService()) && !vatRegistered) {
                throw ApiProblem.invalid("VAT_NOT_REGISTERED", "Foretaket er ikke registrert for MVA. Bruk ingen fradrag.");
            }
            if (line.foreignService() && (rate != 0 || vat.signum() != 0)) {
                throw ApiProblem.invalid("FOREIGN_WITH_VAT", "Tjenester fra utlandet føres uten MVA på bilaget. Appen beregner MVA-en.");
            }
            if (rate != 0) {
                vatAccount(rate);
            }
            if (!complete && (gross == null || vat.compareTo(gross) < 0)) {
                return new Input(Vouchers.text(line.description(), 200), account, gross, rate, vat, line.foreignService());
            }
            var net = gross.subtract(vat);
            var expected = net.multiply(BigDecimal.valueOf(rate, 2)).setScale(2, RoundingMode.HALF_UP);
            if (net.signum() <= 0 || (rate == 0 && vat.signum() != 0)
                || vat.subtract(expected).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw ApiProblem.invalid("VAT_MISMATCH", "MVA-beløpet må stemme med satsen og beløpet på samme linje.");
            }
            return new Input(Vouchers.text(line.description(), 200), account, gross, rate, vat, line.foreignService());
        }).toList();
    }

    static BigDecimal amount(BigDecimal value, boolean zero) {
        if (value == null || value.scale() > 2 || value.compareTo(new BigDecimal("999999999999.99")) > 0
            || value.signum() < 0 || (!zero && value.signum() == 0)) {
            throw ApiProblem.invalid("INVALID_AMOUNT", "Oppgi et gyldig kronebeløp med inntil to desimaler.");
        }
        return value.setScale(2);
    }

    /** Betaling av leverandørgjeld. Forskjellen mellom bokført og trukket beløp er valutagevinst eller valutatap. */
    static List<JournalDraft.Line> payment(BigDecimal debt, BigDecimal paid) {
        var lines = new ArrayList<JournalDraft.Line>();
        lines.add(JournalDraft.Line.debit("2400", debt, "Leverandørgjeld"));
        var loss = paid.subtract(debt);
        if (loss.signum() > 0) lines.add(JournalDraft.Line.debit("8160", loss, "Valutatap"));
        if (loss.signum() < 0) lines.add(JournalDraft.Line.credit("8060", loss.negate(), "Valutagevinst"));
        lines.add(JournalDraft.Line.credit("1920", paid, "Bankinnskudd"));
        return lines;
    }

    static List<JournalDraft.Line> postings(List<Input> lines, BigDecimal gross, boolean paid) {
        var postings = new ArrayList<JournalDraft.Line>();
        for (var line : lines) {
            var expense = JournalDraft.Line.debit(line.account(), line.gross().subtract(line.vatAmount()), line.description());
            if (line.vatRate() != 0) {
                expense = expense.vat(vatCode(line.vatRate()));
            }
            if (line.foreignService()) {
                expense = expense.vat(FOREIGN_CODE);
            }
            postings.add(expense);
            var calculated = line.gross().multiply(FOREIGN_RATE).setScale(2, RoundingMode.HALF_UP);
            if (line.foreignService() && calculated.signum() > 0) {
                // Beregnet MVA og fradraget er like store, så det blir ingenting å betale
                postings.add(JournalDraft.Line.debit("2714", calculated, "Fradrag, tjeneste fra utlandet").vat(FOREIGN_CODE));
                postings.add(JournalDraft.Line.credit("2704", calculated, "Beregnet MVA, tjeneste fra utlandet").vat(FOREIGN_CODE));
            }
            if (line.vatAmount().signum() > 0) {
                postings.add(JournalDraft.Line.debit(vatAccount(line.vatRate()), line.vatAmount(), "Inngående MVA")
                    .vat(vatCode(line.vatRate())));
            }
        }
        postings.add(JournalDraft.Line.credit(paid ? "1920" : "2400", gross, paid ? "Bankinnskudd" : "Leverandørgjeld"));
        return postings;
    }

    private static String vatAccount(int rate) {
        return switch (rate) {
            case 25 -> "2710";
            case 15 -> "2711";
            case 12 -> "2712";
            default -> throw ApiProblem.invalid("INVALID_VAT_RATE", "Velg en gyldig MVA-sats.");
        };
    }

    private static String vatCode(int rate) {
        return switch (rate) {
            case 25 -> "1";
            case 15 -> "11";
            case 12 -> "13";
            default -> throw new IllegalArgumentException("Ukjent MVA-sats");
        };
    }
}
