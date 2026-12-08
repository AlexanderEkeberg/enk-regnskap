package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.accounting.JournalDraft;
import no.aeregnskap.accounting.JournalDraft.Line;
import no.aeregnskap.accounting.Ledger;
import no.aeregnskap.accounting.PostedEntry;

/** Fase B3: hovedboken. Dobbelt bokholderi håndheves i både kode og database, og poster kan aldri endres. */
class LedgerTest extends BusinessTestSupport {

    @Autowired
    Ledger ledger;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient jdbc;

    private static BigDecimal kr(String value) {
        return new BigDecimal(value);
    }

    /** Et salg på 1 000 + 250 i MVA, slik fakturaen bokføres i B4 */
    private static JournalDraft sale(LocalDate date, UUID source) {
        return new JournalDraft(date, "Faktura test", "INVOICE", source, List.of(
            Line.debit("1500", kr("1250.00"), "Kundefordring"),
            Line.credit("3000", kr("1000.00"), "Salg").vat("3"),
            Line.credit("2700", kr("250.00"), "Utgående MVA").vat("3")));
    }

    private PostedEntry postAs(UUID companyId, JournalDraft draft) {
        return transaction.execute(status -> {
            jdbc.sql("SELECT set_config('app.company_id', ?, true)").param(companyId.toString()).query().singleRow();
            return ledger.post(draft);
        });
    }

    @Test
    void balansertPostBokføresMedLøpendeBilagsnummer() throws SQLException {
        Owner a = approvedOwner();
        PostedEntry first = postAs(a.companyId(), sale(LocalDate.of(2026, 3, 1), UUID.randomUUID()));
        PostedEntry second = postAs(a.companyId(), sale(LocalDate.of(2026, 3, 2), UUID.randomUUID()));
        PostedEntry nextYear = postAs(a.companyId(), sale(LocalDate.of(2027, 1, 2), UUID.randomUUID()));
        assertThat(first.reference()).isEqualTo("2026-1");
        assertThat(second.reference()).isEqualTo("2026-2");
        assertThat(nextYear.reference()).isEqualTo("2027-1");

        var trial = a.api().get("/api/v1/accounting/trial-balance?year=2026").json();
        assertThat(trial.get("totalDebit").decimalValue()).isEqualByComparingTo("2500.00");
        assertThat(trial.get("totalCredit").decimalValue()).isEqualByComparingTo("2500.00");

        var summary = a.api().get("/api/v1/accounting/summary?year=2026").json();
        assertThat(summary.get("income").decimalValue()).isEqualByComparingTo("2000.00");
        assertThat(summary.get("result").decimalValue()).isEqualByComparingTo("2000.00");
        assertThat(summary.get("outputVat").decimalValue()).isEqualByComparingTo("500.00");
        assertThat(summary.get("assets").decimalValue()).isEqualByComparingTo("2500.00");

        var journal = a.api().get("/api/v1/accounting/journal?year=2026&account=3000").json();
        assertThat(journal.size()).isEqualTo(2);
        assertThat(journal.get(0).get("reference").asString()).isEqualTo("2026-1");
        assertThat(journal.get(0).get("lines").size()).isEqualTo(3);
        assertThat(a.api().get("/api/v1/accounting/journal?account=30").code()).isEqualTo("INVALID_ACCOUNT");
    }

    @Test
    void mvaPerTerminTrekkerFraInngåendeOgHarRiktigFrist() throws SQLException {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        postAs(a.companyId(), sale(LocalDate.of(2026, 2, 28), UUID.randomUUID()));
        postAs(a.companyId(), sale(LocalDate.of(2026, 3, 1), UUID.randomUUID()));
        postAs(a.companyId(), new JournalDraft(LocalDate.of(2026, 4, 30), "Kjøp", "MANUAL", null, List.of(
            Line.debit("6800", kr("2000.00"), null).vat("1"), Line.debit("2710", kr("500.00"), null).vat("1"),
            Line.credit("2400", kr("2500.00"), null))));

        var vat = a.api().get("/api/v1/accounting/vat?year=2026").json();
        assertThat(vat.get("terms").size()).isEqualTo(6);
        var first = vat.get("terms").get(0);
        assertThat(first.get("outputVat").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(first.get("payable").decimalValue()).isEqualByComparingTo("250.00");
        assertThat(first.get("to").asString()).isEqualTo("2026-02-28");
        var second = vat.get("terms").get(1);
        assertThat(second.get("inputVat").decimalValue()).isEqualByComparingTo("500.00");
        assertThat(second.get("payable").decimalValue()).isEqualByComparingTo("-250.00");
        assertThat(vat.get("payable").decimalValue()).isEqualByComparingTo("0.00");

        // Frister 2026: 10.4, 10.6, 31.8, 10.10 (lørdag → mandag 12.), 10.12 og 10.2 året etter
        assertThat(vat.get("terms").valueStream().map(t -> t.get("deadline").asString()).toList()).containsExactly(
            "2026-04-10", "2026-06-10", "2026-08-31", "2026-10-12", "2026-12-10", "2027-02-10");

        // Et annet foretak ser bare sine egne tall
        assertThat(b.api().get("/api/v1/accounting/vat?year=2026").json().get("outputVat").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void postSomIkkeGårINullAvvises() throws SQLException {
        Owner a = approvedOwner();
        var unbalanced = new JournalDraft(LocalDate.of(2026, 1, 5), "Feil", "MANUAL", null, List.of(
            Line.debit("1500", kr("100.00"), null), Line.credit("3000", kr("99.99"), null)));
        assertThatThrownBy(() -> postAs(a.companyId(), unbalanced)).hasMessageContaining("går ikke i null");
        var both = new JournalDraft(LocalDate.of(2026, 1, 5), "Feil", "MANUAL", null, List.of(
            new Line("1500", kr("1.00"), kr("1.00"), null, null, null), Line.credit("3000", kr("1.00"), null)));
        assertThatThrownBy(() -> postAs(a.companyId(), both)).hasMessageContaining("enten debet eller kredit");

        // Databasen stopper det samme selv om koden omgås
        assertThatThrownBy(() -> rawEntry(a.companyId(), a.companyId(), "100.00", "50.00")).hasMessageContaining("går ikke i null");
        assertThatThrownBy(() -> rawEntry(a.companyId(), a.companyId(), "100.00", null)).hasMessageContaining("færre enn to linjer");
        // Ingenting ble lagret, og nummerserien fikk ikke hull
        assertThat(a.api().get("/api/v1/accounting/journal?year=2026").json().size()).isZero();
        assertThat(postAs(a.companyId(), sale(LocalDate.of(2026, 1, 6), null)).entryNumber()).isEqualTo(1);
    }

    @Test
    void bokførtePosterKanAldriEndresEllerSlettes() throws SQLException {
        Owner a = approvedOwner();
        UUID entry = postAs(a.companyId(), sale(LocalDate.of(2026, 5, 1), UUID.randomUUID())).id();
        for (String sql : List.of(
                "UPDATE journal_lines SET debit = 1 WHERE entry_id = '" + entry + "' AND debit > 0",
                "DELETE FROM journal_lines WHERE entry_id = '" + entry + "'",
                "UPDATE journal_entries SET description = 'x' WHERE id = '" + entry + "'",
                "DELETE FROM journal_entries WHERE id = '" + entry + "'",
                "TRUNCATE journal_lines CASCADE")) {
            assertThatThrownBy(() -> {
                try (var c = ownerConnection(); var st = c.createStatement()) {
                    st.execute(sql);
                }
            }).as(sql).hasMessageContaining("kan ikke endres eller slettes");
        }
        assertThatThrownBy(() -> {
            try (var c = appConnection(); var st = c.createStatement()) {
                st.execute("UPDATE journal_lines SET debit = 1");
            }
        }).hasMessageContaining("permission denied");
    }

    @Test
    void sammeFakturaKanIkkeBokføresToGanger() throws SQLException {
        Owner a = approvedOwner();
        UUID invoice = UUID.randomUUID();
        postAs(a.companyId(), sale(LocalDate.of(2026, 6, 1), invoice));
        assertThatThrownBy(() -> postAs(a.companyId(), sale(LocalDate.of(2026, 6, 1), invoice)))
            .hasMessageContaining("journal_entries_source");
    }

    @Test
    void etForetakSerAldriEtAnnetsHovedbok() throws SQLException {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        UUID entry = postAs(a.companyId(), sale(LocalDate.of(2026, 7, 1), UUID.randomUUID())).id();
        assertThat(b.api().get("/api/v1/accounting/journal?year=2026").json().size()).isZero();
        assertThat(b.api().get("/api/v1/accounting/trial-balance?year=2026").json().get("accounts").size()).isZero();
        assertThat(countAs(b.companyId(), "journal_entries", entry)).isZero();
        assertThat(countAs(a.companyId(), "journal_entries", entry)).isEqualTo(1);
        // B kan ikke henge linjer på A sin post, og ikke lage poster for A
        assertThatThrownBy(() -> rawEntry(b.companyId(), a.companyId(), "1.00", "1.00")).hasMessageContaining("row-level security");
        // B sin første post får nummer 1 (egen serie)
        assertThat(postAs(b.companyId(), sale(LocalDate.of(2026, 7, 1), null)).entryNumber()).isEqualTo(1);
    }

    @Test
    void samtidigBokføringGirUnikeNummerUtenHull() throws Exception {
        Owner a = approvedOwner();
        int count = 8;
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(count);
        List<Future<PostedEntry>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return postAs(a.companyId(), sale(LocalDate.of(2026, 8, 1), UUID.randomUUID()));
            }));
        }
        start.countDown();
        List<Integer> numbers = new ArrayList<>();
        for (var f : futures) {
            numbers.add(f.get().entryNumber());
        }
        pool.shutdown();
        Collections.sort(numbers);
        assertThat(numbers).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
    }

    @Test
    void hovedbokenKanLastesNedSomCsv() throws SQLException {
        Owner a = approvedOwner();
        postAs(a.companyId(), new JournalDraft(LocalDate.of(2026, 9, 1), "=HYPERLINK(\"x\")", "MANUAL", null, List.of(
            Line.debit("1920", kr("10.50"), null), Line.credit("2050", kr("10.50"), null))));
        String csv = a.api().text("/api/v1/accounting/journal.csv?year=2026");
        assertThat(csv).startsWith("200\n\uFEFFBilag;Dato;Tekst;Konto;Kontonavn;Debet;Kredit;MVA-kode\n");
        // Tekst som starter med = tolkes ikke som formel i regneark
        assertThat(csv).contains("2026-1;2026-09-01;'=HYPERLINK(\"x\");1920;Bankinnskudd;10,50;;");
        assertThat(csv).contains(";2050;Annen egenkapital;;10,50;");
    }

    /** Lager en post direkte som appens databasebruker, utenom Ledger (for å prøve databasens egne sperrer). */
    private void rawEntry(UUID sessionCompany, UUID rowCompany, String debit, String credit) throws SQLException {
        try (var c = appConnection()) {
            c.setAutoCommit(false);
            try (var set = c.prepareStatement("SELECT set_config('app.company_id', ?, true)")) {
                set.setString(1, sessionCompany.toString());
                set.execute();
            }
            UUID id = UUID.randomUUID();
            try (var ps = c.prepareStatement("""
                    INSERT INTO journal_entries (id, company_id, fiscal_year, entry_number, entry_date, description, source_type)
                    VALUES (?, ?, 2026, 900 + floor(random() * 1000)::int, DATE '2026-01-01', 'rå', 'MANUAL')""")) {
                ps.setObject(1, id);
                ps.setObject(2, rowCompany);
                ps.executeUpdate();
            }
            try (var ps = c.prepareStatement(
                    "INSERT INTO journal_lines (entry_id, company_id, line_number, account_number, debit) VALUES (?, ?, 1, '1500', ?)")) {
                ps.setObject(1, id);
                ps.setObject(2, rowCompany);
                ps.setBigDecimal(3, new BigDecimal(debit));
                ps.executeUpdate();
            }
            if (credit != null) {
                try (var ps = c.prepareStatement(
                        "INSERT INTO journal_lines (entry_id, company_id, line_number, account_number, credit) VALUES (?, ?, 2, '3000', ?)")) {
                    ps.setObject(1, id);
                    ps.setObject(2, rowCompany);
                    ps.setBigDecimal(3, new BigDecimal(credit));
                    ps.executeUpdate();
                }
            }
            c.commit();
        }
    }
}
