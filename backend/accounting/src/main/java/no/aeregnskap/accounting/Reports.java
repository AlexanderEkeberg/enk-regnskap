package no.aeregnskap.accounting;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

/** Rapporter bygget direkte på hovedboken (ikke på fakturaer), så de også virker for AS senere. */
@Service
class Reports {

    static final String FEATURE = "regnskap";

    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final FeatureService features;

    Reports(CompanyContext context, JdbcClient jdbc, FeatureService features) {
        this.context = context;
        this.jdbc = jdbc;
        this.features = features;
    }

    record Account(String number, String name, String type) {
    }

    /** Saldo = debet − kredit. Positiv for eiendeler og kostnader, negativ for gjeld, egenkapital og inntekter. */
    record Balance(String account, String name, String type, BigDecimal debit, BigDecimal credit, BigDecimal balance) {
    }

    record TrialBalance(int year, List<Balance> accounts, BigDecimal totalDebit, BigDecimal totalCredit) {
    }

    record Summary(int year, BigDecimal income, BigDecimal expenses, BigDecimal result, BigDecimal assets,
                   BigDecimal liabilities, BigDecimal equity, BigDecimal outputVat) {
    }

    /** Én tomånedlig MVA-termin. {@code payable} er utgående minus inngående; negativt betyr til gode. */
    record VatTerm(int term, LocalDate from, LocalDate to, LocalDate deadline, BigDecimal outputVat, BigDecimal inputVat,
                   BigDecimal payable) {
    }

    record VatReport(int year, List<VatTerm> terms, BigDecimal outputVat, BigDecimal inputVat, BigDecimal payable) {
    }

    record Line(int lineNumber, String account, String accountName, BigDecimal debit, BigDecimal credit, String vatCode,
                String description) {
    }

    record Entry(UUID id, String reference, LocalDate date, String description, String sourceType, UUID sourceId,
                 List<Line> lines) {
    }

    List<Account> accounts() {
        return inCompany(id -> jdbc.sql("SELECT number, name, type FROM accounts ORDER BY number")
            .query(Account.class).list());
    }

    TrialBalance trialBalance(int year) {
        return inCompany(id -> {
            List<Balance> rows = balances(year);
            BigDecimal debit = rows.stream().map(Balance::debit).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal credit = rows.stream().map(Balance::credit).reduce(BigDecimal.ZERO, BigDecimal::add);
            return new TrialBalance(year, rows, debit, credit);
        });
    }

    Summary summary(int year) {
        return inCompany(id -> {
            Map<String, BigDecimal> byType = new LinkedHashMap<>();
            for (Balance b : balances(year)) {
                byType.merge(b.type(), b.balance(), BigDecimal::add);
            }
            // MVA på salget i året. Oppgjøret flytter den til 2740, men den er fortsatt lagt på salget.
            // Beregnet MVA på tjenester fra utlandet (2704) gjelder kjøp og holdes utenfor.
            BigDecimal outputVat = jdbc.sql("""
                SELECT coalesce(sum(l.credit - l.debit), 0) FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                WHERE e.fiscal_year = ? AND l.account_number LIKE '270%' AND l.account_number <> '2704'
                  AND e.source_type <> 'VAT_SETTLEMENT'
                """).param(year).query(BigDecimal.class).single();
            BigDecimal income = byType.getOrDefault("INCOME", BigDecimal.ZERO).negate();
            BigDecimal expenses = byType.getOrDefault("EXPENSE", BigDecimal.ZERO);
            return new Summary(year, income, expenses, income.subtract(expenses),
                byType.getOrDefault("ASSET", BigDecimal.ZERO),
                byType.getOrDefault("LIABILITY", BigDecimal.ZERO).negate(),
                byType.getOrDefault("EQUITY", BigDecimal.ZERO).negate(), outputVat);
        });
    }

    /** Utgående (270x) og inngående (271x) MVA per termin, etter bilagsdatoen i hovedboken. */
    VatReport vat(int year) {
        return inCompany(id -> {
            Map<Integer, BigDecimal[]> sums = new LinkedHashMap<>();
            jdbc.sql("""
                SELECT (extract(month FROM e.entry_date)::int - 1) / 2 + 1 AS term,
                       sum(CASE WHEN l.account_number LIKE '270%' THEN l.credit - l.debit ELSE 0 END) AS output_vat,
                       sum(CASE WHEN l.account_number LIKE '271%' THEN l.debit - l.credit ELSE 0 END) AS input_vat
                FROM journal_lines l
                JOIN journal_entries e ON e.id = l.entry_id
                WHERE e.fiscal_year = ? AND e.source_type <> 'VAT_SETTLEMENT'
                GROUP BY 1
                """).param(year).query(rs -> {
                    sums.put(rs.getInt("term"), new BigDecimal[] {rs.getBigDecimal("output_vat"), rs.getBigDecimal("input_vat")});
                });
            List<VatTerm> terms = new ArrayList<>();
            BigDecimal output = BigDecimal.ZERO;
            BigDecimal input = BigDecimal.ZERO;
            for (int term = 1; term <= 6; term++) {
                BigDecimal[] s = sums.getOrDefault(term, new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
                LocalDate from = LocalDate.of(year, term * 2 - 1, 1);
                terms.add(new VatTerm(term, from, from.plusMonths(2).minusDays(1), VatDeadline.of(year, term), s[0], s[1], s[0].subtract(s[1])));
                output = output.add(s[0]);
                input = input.add(s[1]);
            }
            return new VatReport(year, List.copyOf(terms), output, input, output.subtract(input));
        });
    }

    List<Entry> journal(int year, String account) {
        return inCompany(id -> {
            var lines = jdbc.sql("""
                SELECT e.id, e.fiscal_year, e.entry_number, e.entry_date, e.description AS entry_text, e.source_type,
                       e.source_id, l.line_number, l.account_number, a.name, l.debit, l.credit, l.vat_code, l.description
                FROM journal_entries e
                JOIN journal_lines l ON l.entry_id = e.id
                JOIN accounts a ON a.number = l.account_number
                WHERE e.fiscal_year = ?
                  AND (CAST(? AS text) IS NULL OR e.id IN (SELECT entry_id FROM journal_lines WHERE account_number = ?))
                ORDER BY e.entry_number, l.line_number
                """).params(year, account, account).query().listOfRows();
            Map<UUID, Entry> entries = new LinkedHashMap<>();
            for (var row : lines) {
                UUID entryId = (UUID) row.get("id");
                Entry e = entries.computeIfAbsent(entryId, k -> new Entry(k,
                    row.get("fiscal_year") + "-" + row.get("entry_number"),
                    ((java.sql.Date) row.get("entry_date")).toLocalDate(), (String) row.get("entry_text"),
                    (String) row.get("source_type"), (UUID) row.get("source_id"), new ArrayList<>()));
                e.lines().add(new Line((Integer) row.get("line_number"), (String) row.get("account_number"),
                    (String) row.get("name"), (BigDecimal) row.get("debit"), (BigDecimal) row.get("credit"),
                    (String) row.get("vat_code"), (String) row.get("description")));
            }
            return List.copyOf(entries.values());
        });
    }

    /** Hovedboken som CSV (semikolon, desimalkomma), for regnskapsfører og oppbevaring. */
    String journalCsv(int year) {
        StringBuilder csv = new StringBuilder("Bilag;Dato;Tekst;Konto;Kontonavn;Debet;Kredit;MVA-kode\n");
        for (Entry e : journal(year, null)) {
            for (Line l : e.lines()) {
                csv.append(e.reference()).append(';').append(e.date()).append(';').append(clean(e.description())).append(';')
                    .append(l.account()).append(';').append(clean(l.accountName())).append(';')
                    .append(amount(l.debit())).append(';').append(amount(l.credit())).append(';')
                    .append(l.vatCode() == null ? "" : l.vatCode()).append('\n');
            }
        }
        return csv.toString();
    }

    private List<Balance> balances(int year) {
        return jdbc.sql("""
            SELECT l.account_number, a.name, a.type, sum(l.debit) AS debit, sum(l.credit) AS credit
            FROM journal_lines l
            JOIN journal_entries e ON e.id = l.entry_id
            JOIN accounts a ON a.number = l.account_number
            WHERE e.fiscal_year = ?
            GROUP BY l.account_number, a.name, a.type
            ORDER BY l.account_number
            """).param(year).query((rs, i) -> {
                BigDecimal d = rs.getBigDecimal("debit");
                BigDecimal c = rs.getBigDecimal("credit");
                return new Balance(rs.getString("account_number"), rs.getString("name"), rs.getString("type"), d, c, d.subtract(c));
            }).list();
    }

    private <T> T inCompany(Function<UUID, T> work) {
        return context.withApprovedCompany(id -> {
            if (!features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            return work.apply(id);
        });
    }

    private static String amount(BigDecimal value) {
        return value.signum() == 0 ? "" : value.toPlainString().replace('.', ',');
    }

    /** Hindrer at tekst bryter CSV-en eller tolkes som formel i regneark */
    private static String clean(String text) {
        String t = text == null ? "" : text.replace(';', ',').replace('\n', ' ').replace('\r', ' ');
        return !t.isEmpty() && "=+-@".indexOf(t.charAt(0)) >= 0 ? "'" + t : t;
    }
}
