package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.accounting.JournalDraft;
import no.aeregnskap.accounting.JournalDraft.Line;
import no.aeregnskap.accounting.Ledger;
import tools.jackson.databind.JsonNode;

/** MVA-meldingen: hele kroner fra hovedboken, låst ved levering, og ny melding når noe er bokført etterpå. */
class VatReturnTest extends BusinessTestSupport {

    private static final ZoneId OSLO = ZoneId.of("Europe/Oslo");

    @Autowired
    Ledger ledger;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    TransactionTemplate tx;

    private LocalDate today;
    private LocalDate from;
    private String url;

    /** Testene kjører den 5. i måneden etter en termin, så terminen er over og fristen ikke passert, uansett dagens dato. */
    @BeforeEach
    void rightAfterATerm() {
        LocalDate now = LocalDate.ofInstant(clock.instant(), OSLO);
        today = now.withDayOfMonth(5);
        while (today.isBefore(now) || today.getMonthValue() % 2 == 0) {
            today = today.plusMonths(1);
        }
        clock.advance(Duration.ofDays(today.toEpochDay() - now.toEpochDay()));
        from = today.withDayOfMonth(1).minusMonths(2);
        url = "/api/v1/accounting/vat-returns/" + from.getYear() + "/" + (from.getMonthValue() + 1) / 2;
    }

    @Test
    void øreKuttesPerLinjeOgSummenErSummenAvLinjene() throws SQLException {
        Owner a = approvedOwner();
        post(a, sale("1000.60", "250.15", "3"));
        post(a, sale("1000.60", "250.15", "3"));
        post(a, sale("100.90", "15.14", "31"));
        post(a, new JournalDraft(from, "Unntatt", "MANUAL", null, List.of(
            Line.debit("1500", kr("900.99"), null), Line.credit("3200", kr("900.99"), null).vat("6"))));
        post(a, new JournalDraft(from, "Fritatt", "MANUAL", null, List.of(
            Line.debit("1500", kr("70.00"), null), Line.credit("3100", kr("70.00"), null).vat("5"))));
        post(a, purchase("400.00", "100.00"));
        // Utenfor terminen: dagen før og dagen etter
        post(a, sale(from.minusDays(1), "5000.00", "1250.00", "3"));
        post(a, sale(from.plusMonths(2), "5000.00", "1250.00", "3"));

        JsonNode d = a.api().get(url).json();
        assertThat(line(d, "3")).isEqualTo("2001/500");
        assertThat(line(d, "31")).isEqualTo("100/15");
        assertThat(line(d, "5")).as("0 % og unntatt er hver sin linje").isEqualTo("70/0");
        assertThat(line(d, "6")).isEqualTo("900/0");
        assertThat(line(d, "1")).isEqualTo("400/100");
        assertThat(d.get("amounts").get("outputVat").intValue()).isEqualTo(515);
        assertThat(d.get("amounts").get("payable").intValue()).isEqualTo(415);
        assertThat(d.get("status").asString()).isEqualTo("READY");
        assertThat(d.get("controls").get("ratesMatch").asBoolean()).isTrue();
        assertThat(d.get("controls").get("ledgerMatches").asBoolean()).isTrue();
    }

    @Test
    void tjenesterFraUtlandetGårINullOgKanLeveres() throws SQLException {
        Owner a = approvedOwner();
        post(a, sale("1000.00", "250.00", "3"));
        post(a, foreign("1000.50", "250.13", "250.13"));
        JsonNode d = a.api().get(url).json();
        assertThat(line(d, "86")).isEqualTo("1000/250");
        assertThat(d.get("amounts").get("outputVat").intValue()).isEqualTo(500);
        assertThat(d.get("amounts").get("inputVat").intValue()).isEqualTo(250);
        assertThat(d.get("amounts").get("payable").intValue()).isEqualTo(250);
        assertThat(d.get("controls").get("ratesMatch").asBoolean()).isTrue();
        assertThat(d.get("controls").get("ledgerMatches").asBoolean()).isTrue();

        JsonNode delivered = deliver(a, 1, today, 200);
        assertThat(delivered.get("changed").asBoolean()).isFalse();
        assertThat(delivered.get("payment").get("outstanding").intValue()).isEqualTo(250);
        assertThat(line(delivered, "86")).as("oppgjøret endrer ikke meldingen").isEqualTo("1000/250");

        Owner b = approvedOwner();
        post(b, foreign("1000.00", "250.00", "200.00"));
        assertThat(b.api().get(url).json().get("controls").get("ledgerMatches").asBoolean()).as("fradraget er et annet beløp").isFalse();
    }

    private JournalDraft foreign(String net, String output, String input) {
        return new JournalDraft(from, "Tjeneste fra utlandet", "MANUAL", null, List.of(Line.debit("7320", kr(net), null).vat("86"),
            Line.debit("2714", kr(input), null).vat("86"), Line.credit("2704", kr(output), null).vat("86"),
            Line.credit("2400", kr(net).add(kr(input)).subtract(kr(output)), null)));
    }

    @Test
    void negativtBeløpKreverMerknadSomLåsesMedMeldingen() throws SQLException {
        Owner a = approvedOwner();
        post(a, new JournalDraft(from, "Kreditnota", "CREDIT_NOTE", UUID.randomUUID(), List.of(Line.debit("3000", kr("1000.00"), null).vat("3"),
            Line.debit("2700", kr("250.00"), null).vat("3"), Line.credit("1500", kr("1250.00"), null))));
        post(a, purchase("400.00", "100.00"));
        JsonNode d = a.api().get(url).json();
        for (JsonNode l : d.get("lines")) {
            boolean sale = l.get("code").asString().equals("3");
            assertThat(l.get("remarkRequired").asBoolean()).isEqualTo(sale);
            assertThat(l.get("suggestedRemark").isNull()).isEqualTo(!sale);
        }
        assertThat(a.api().post(url + "/delivered", body(d, 1, today)).code()).isEqualTo("REMARK_REQUIRED");
        var unknown = body(d, 1, today);
        unknown.put("remarks", Map.of("3", "FINNES_IKKE"));
        assertThat(a.api().post(url + "/delivered", unknown).status()).isEqualTo(400);
        var valid = body(d, 1, today);
        // Merknad på en linje som ikke trenger det, lagres ikke
        valid.put("remarks", Map.of("3", "CREDIT_NOTE", "1", "ACCRUAL"));
        assertThat(a.api().post(url + "/delivered", valid).status()).isEqualTo(200);
        assertThat(jdbcOwner("SELECT string_agg(vat_code || ':' || remark, ',') FROM vat_return_lines WHERE company_id = '" + a.companyId() + "'"))
            .isEqualTo("3:CREDIT_NOTE");
    }

    @Test
    void kontrolleneFinnerBilagUtenBokføringOgFeilIHovedboken() throws SQLException {
        Owner a = approvedOwner();
        VoucherTest.upload(a.api());
        post(a, sale("1000.00", "150.00", "3"));
        post(a, new JournalDraft(from, "MVA uten kode", "MANUAL", null, List.of(
            Line.debit("1500", kr("10.00"), null), Line.credit("2700", kr("10.00"), null))));
        JsonNode d = a.api().get(url).json();
        assertThat(d.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(d.get("controls").get("unposted").size()).isEqualTo(1);
        assertThat(d.get("controls").get("ratesMatch").asBoolean()).isFalse();
        assertThat(d.get("controls").get("ledgerMatches").asBoolean()).isFalse();
    }

    @Test
    void levertMeldingErLåstOgSenereBilagGirKorrigertMelding() throws SQLException {
        Owner a = approvedOwner();
        post(a, sale("1000.00", "250.00", "3"));
        JsonNode first = deliver(a, 1, today, 200);
        assertThat(first.get("status").asString()).isEqualTo("DELIVERED");
        assertThat(first.get("changed").asBoolean()).isFalse();
        assertThat(a.api().post(url + "/delivered", body(first, 2, today)).code()).isEqualTo("NOT_CHANGED");

        post(a, purchase("400.00", "100.00"));
        JsonNode changed = a.api().get(url).json();
        assertThat(changed.get("status").asString()).isEqualTo("DELIVERED");
        assertThat(changed.get("changed").asBoolean()).isTrue();
        assertThat(changed.get("late").size()).isEqualTo(1);
        assertThat(changed.get("late").get(0).get("description").asString()).isEqualTo("Kjøp");
        assertThat(changed.get("delivered").get(0).get("amounts").get("payable").intValue()).as("den leverte står som før").isEqualTo(250);
        assertThat(changed.get("amounts").get("payable").intValue()).isEqualTo(150);

        JsonNode corrected = deliver(a, 2, today, 200);
        assertThat(corrected.get("changed").asBoolean()).isFalse();
        assertThat(corrected.get("delivered").size()).isEqualTo(2);
        // Verken appen eller eieren av databasen kan endre det som er levert
        for (String sql : List.of("UPDATE vat_returns SET reference = 'x'", "DELETE FROM vat_return_lines", "TRUNCATE vat_return_lines")) {
            try (var c = ownerConnection(); var st = c.createStatement()) {
                assertThatThrownBy(() -> st.execute(sql)).hasMessageContaining("kan ikke endres");
            }
        }
    }

    @Test
    void leveringAvvisesNårTalleneErAndreEnnBrukerenSå() throws SQLException {
        Owner a = approvedOwner();
        post(a, sale("1000.00", "250.00", "3"));
        JsonNode seen = a.api().get(url).json();
        post(a, sale("1000.00", "250.00", "3"));
        assertThat(a.api().post(url + "/delivered", body(seen, 1, today)).code()).isEqualTo("NUMBERS_CHANGED");
        assertThat(a.api().get(url).json().get("delivered").size()).isZero();
        // To klikk gir ikke to meldinger
        deliver(a, 1, today, 200);
        assertThat(a.api().post(url + "/delivered", body(a.api().get(url).json(), 1, today)).code()).isEqualTo("ALREADY_DELIVERED");
    }

    @Test
    void datoTerminOgRegistreringKontrolleres() throws SQLException {
        Owner a = approvedOwner();
        JsonNode d = a.api().get(url).json();
        assertThat(a.api().post(url + "/delivered", body(d, 1, today.plusDays(1))).code()).isEqualTo("INVALID_DATE");
        assertThat(a.api().post(url + "/delivered", body(d, 1, from.plusMonths(2).minusDays(1))).code()).isEqualTo("INVALID_DATE");
        String running = "/api/v1/accounting/vat-returns/" + today.getYear() + "/" + (today.getMonthValue() + 1) / 2;
        JsonNode next = a.api().get(running).json();
        assertThat(next.get("status").asString()).isEqualTo("NOT_STARTED");
        assertThat(a.api().post(running + "/delivered", body(next, 1, today)).code()).isEqualTo("TERM_NOT_ENDED");
        assertThat(a.api().get("/api/v1/accounting/vat-returns/2026/7").code()).isEqualTo("INVALID_TERM");
        // Uten omsetning skal meldingen også kunne leveres
        assertThat(deliver(a, 1, today, 200).get("amounts").get("payable").intValue()).isZero();

        Owner b = approvedOwner();
        jdbcOwner("UPDATE companies SET vat_registered = false WHERE id = '" + b.companyId() + "'");
        assertThat(b.api().post(url + "/delivered", body(b.api().get(url).json(), 1, today)).code()).isEqualTo("VAT_NOT_REGISTERED");
    }

    @Test
    void oversiktenSkillerMellomPassertFristOgTerminerFørAppenBleTattIBruk() throws SQLException {
        Owner a = approvedOwner();
        int lastYear = today.getYear() - 2;
        post(a, sale(LocalDate.of(lastYear, 3, 10), "1000.00", "250.00", "3"));
        JsonNode terms = a.api().get("/api/v1/accounting/vat-returns?year=" + lastYear).json().get("terms");
        assertThat(terms.get(0).get("status").asString()).isEqualTo("OUTSIDE");
        assertThat(terms.get(1).get("status").asString()).isEqualTo("OVERDUE");
    }

    @Test
    void andreForetakOgUinnloggedeFårIngenTilgang() throws SQLException {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        post(a, sale("1000.00", "250.00", "3"));
        deliver(a, 1, today, 200);
        JsonNode other = b.api().get(url).json();
        assertThat(other.get("delivered").size()).isZero();
        assertThat(other.get("amounts").get("payable").intValue()).isZero();
        assertThat(client().get(url).status()).isEqualTo(401);
        assertThat(client().post(url + "/delivered", body(other, 1, today)).status()).isIn(401, 403);
        // Revisjonssporet har hendelsen, men ingen beløp
        assertThat(jdbcOwner("SELECT details::text FROM audit_log WHERE event_type = 'VAT_RETURN_DELIVERED' AND company_id = '" + a.companyId() + "'"))
            .contains("version").doesNotContain("250", "1000");

        setFlag("mvamelding", "OFF");
        try {
            assertThat(a.api().get(url).status()).isEqualTo(404);
        } finally {
            setFlag("mvamelding", "ALL");
        }
    }

    @Test
    void foretakMedLevertMeldingKanIkkeSlettes() throws SQLException {
        Owner a = approvedOwner();
        deliver(a, 1, today, 200);
        assertThatThrownBy(() -> jdbcOwner("DELETE FROM companies WHERE id = '" + a.companyId() + "'"))
            .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("55000"));
    }

    @Test
    void årsterminSamlerHeleÅretIÉnMelding() throws SQLException {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        int year = today.getYear() - 1;
        post(a, sale(LocalDate.of(year, 1, 1), "1000.60", "250.15", "3"));
        post(a, sale(LocalDate.of(year, 12, 31), "1000.60", "250.15", "3"));
        post(a, sale(LocalDate.of(year + 1, 1, 1), "5000.00", "1250.00", "3"));
        assertThat(terms(a, true, year).status()).isEqualTo(200);

        String base = "/api/v1/accounting/vat-returns";
        JsonNode overview = a.api().get(base + "?year=" + year).json();
        assertThat(overview.get("annual").asBoolean()).isTrue();
        assertThat(overview.get("terms").size()).isEqualTo(1);
        assertThat(a.api().get(base + "?year=" + (year - 1)).json().get("terms").size()).as("tidligere år står som før").isEqualTo(6);
        assertThat(b.api().get(base + "?year=" + year).json().get("annual").asBoolean()).as("gjelder bare eget foretak").isFalse();
        assertThat(a.api().get(base + "/" + year + "/1").code()).isEqualTo("INVALID_TERM");
        assertThat(b.api().get(base + "/" + year + "/0").code()).isEqualTo("INVALID_TERM");

        url = base + "/" + year + "/0";
        JsonNode d = a.api().get(url).json();
        assertThat(line(d, "3")).as("øre kuttes én gang for hele året").isEqualTo("2001/500");
        assertThat(d.get("deadline").asString()).startsWith((year + 1) + "-03-1");
        assertThat(deliver(a, 1, today, 200).get("status").asString()).isEqualTo("DELIVERED");
        JsonNode running = a.api().get(base + "/" + (year + 1) + "/0").json();
        assertThat(a.api().post(base + "/" + (year + 1) + "/0/delivered", body(running, 1, today)).code()).isEqualTo("TERM_NOT_ENDED");
        // Databasen nekter også å blande årsmelding og terminmelding i samme år
        assertThatThrownBy(() -> jdbcOwner("INSERT INTO vat_returns (company_id, year, term, version, delivered_on, last_entry_number) VALUES ('"
            + a.companyId() + "', " + year + ", 6, 1, '" + today + "', 0)")).hasMessageContaining("annen terminlengde");
        assertThat(terms(a, false, year).code()).as("levert år er låst").isEqualTo("TERMS_LOCKED");
        assertThat(terms(a, false, year + 1).status()).isEqualTo(200);
        assertThat(a.api().get(base + "?year=" + (year + 1)).json().get("terms").size()).isEqualTo(6);
        assertThat(terms(a, true, year + 5).code()).isEqualTo("INVALID_TERMS");
        assertThat(client().put("/api/v1/accounting/vat-terms", Map.of("annual", true, "fromYear", year)).status()).isIn(401, 403);
    }

    @Test
    void oppgjørOgBetalingGårINullOgKanAngres() throws SQLException {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        post(a, sale("1000.60", "250.15", "3"));
        post(a, sale("100.90", "15.14", "31"));
        post(a, purchase("400.00", "100.00"));
        deliver(a, 1, today, 200);
        // 250,15 + 15,14 − 100 = 165,29 i hovedboken og 165 i meldingen
        assertThat(balances(a)).isEqualTo(Map.of("2740", "165.00", "7740", "0.29"));
        JsonNode d = a.api().get(url).json();
        assertThat(d.get("changed").asBoolean()).as("oppgjøret er ikke en endring").isFalse();
        assertThat(d.get("controls").get("ledgerMatches").asBoolean()).isTrue();
        assertThat(d.get("payment").get("outstanding").intValue()).isEqualTo(165);
        assertThat(a.api().get("/api/v1/accounting/summary?year=" + from.getYear()).json().get("outputVat").decimalValue())
            .as("utgående MVA i året er den samme etter oppgjøret").isEqualByComparingTo("265.29");

        assertThat(pay(a, 100, today).code()).isEqualTo("AMOUNT_CHANGED");
        assertThat(pay(a, 165, today.plusDays(1)).code()).isEqualTo("INVALID_PAID_ON");
        assertThat(pay(b, 165, today).code()).as("andre foretak har ingenting å betale").isEqualTo("NOTHING_TO_PAY");
        assertThat(pay(a, 165, today).json().get("payment").get("outstanding").intValue()).isZero();
        assertThat(pay(a, 165, today).code()).isEqualTo("NOTHING_TO_PAY");
        assertThat(balances(a)).isEqualTo(Map.of("1920", "165.00", "7740", "0.29"));

        assertThat(a.api().post(url + "/paid/undo", Map.of()).json().get("payment").get("outstanding").intValue()).isEqualTo(165);
        assertThat(a.api().post(url + "/paid/undo", Map.of()).code()).isEqualTo("NOT_PAID");
        pay(a, 165, today);

        // Korrigert melding flytter bare forskjellen. 165 er betalt og 200 kommer tilbake, så banken er 35 i pluss.
        post(a, purchase("800.00", "200.00"));
        deliver(a, 2, today, 200);
        assertThat(a.api().get(url).json().get("payment").get("outstanding").intValue()).isEqualTo(-200);
        assertThat(pay(a, -200, today).status()).isEqualTo(200);
        assertThat(balances(a)).isEqualTo(Map.of("1920", "-35.00", "7740", "0.29"));
        assertThatThrownBy(() -> jdbcOwner("UPDATE vat_payments SET amount = 1")).hasMessageContaining("kan ikke endres");
        assertThat(client().post(url + "/paid", Map.of()).status()).isIn(401, 403);
        assertThat(jdbcOwner("SELECT string_agg(details::text, '') FROM audit_log WHERE event_type LIKE 'VAT_%PA%' AND company_id = '" + a.companyId() + "'"))
            .contains("journalEntry").doesNotContain("165", "\"200\"");
    }

    /* ---------- Hjelpere ---------- */

    private ApiClient.Response pay(Owner owner, int outstanding, LocalDate date) {
        return owner.api().post(url + "/paid", Map.of("paidOn", date.toString(), "outstanding", outstanding));
    }

    /** Saldo (kredit minus debet) på MVA-kontoene, bank og øreavrunding, uten kontoer som er i null */
    private static Map<String, String> balances(Owner owner) throws SQLException {
        Map<String, String> result = new HashMap<>();
        try (var c = ownerConnection(); var st = c.createStatement(); var rs = st.executeQuery("""
            SELECT account_number, sum(credit - debit) FROM journal_lines WHERE company_id = '%s'
              AND (account_number LIKE '27%%' OR account_number IN ('1920', '7740'))
            GROUP BY 1 HAVING sum(credit - debit) <> 0""".formatted(owner.companyId()))) {
            while (rs.next()) {
                result.put(rs.getString(1), rs.getBigDecimal(2).toPlainString());
            }
        }
        return result;
    }

    private static ApiClient.Response terms(Owner owner, boolean annual, int fromYear) {
        return owner.api().put("/api/v1/accounting/vat-terms", Map.of("annual", annual, "fromYear", fromYear));
    }

    private JsonNode deliver(Owner owner, int version, LocalDate date, int status) {
        var result = owner.api().post(url + "/delivered", body(owner.api().get(url).json(), version, date));
        assertThat(result.status()).as(String.valueOf(result.json())).isEqualTo(status);
        return result.json();
    }

    private static Map<String, Object> body(JsonNode detail, int version, LocalDate date) {
        Map<String, Object> b = new HashMap<>();
        b.put("deliveredOn", date.toString());
        b.put("reference", "AR123");
        b.put("fingerprint", detail.get("fingerprint").asString());
        b.put("version", version);
        return b;
    }

    private static String line(JsonNode detail, String code) {
        return detail.get("lines").valueStream().filter(l -> l.get("code").asString().equals(code))
            .map(l -> l.get("base").bigIntegerValue() + "/" + l.get("vat").bigIntegerValue()).findFirst().orElse(null);
    }

    private JournalDraft sale(String net, String vat, String code) {
        return sale(from, net, vat, code);
    }

    private static JournalDraft sale(LocalDate date, String net, String vat, String code) {
        return new JournalDraft(date, "Salg", "MANUAL", null, List.of(Line.debit("1500", kr(net).add(kr(vat)), null),
            Line.credit("3000", kr(net), null).vat(code), Line.credit("3".equals(code) ? "2700" : "2701", kr(vat), null).vat(code)));
    }

    private JournalDraft purchase(String net, String vat) {
        return new JournalDraft(from, "Kjøp", "MANUAL", null, List.of(Line.debit("6800", kr(net), null).vat("1"),
            Line.debit("2710", kr(vat), null).vat("1"), Line.credit("2400", kr(net).add(kr(vat)), null)));
    }

    private static BigDecimal kr(String value) {
        return new BigDecimal(value);
    }

    private void post(Owner owner, JournalDraft draft) {
        UUID company = owner.companyId();
        tx.executeWithoutResult(s -> {
            jdbc.sql("SELECT set_config('app.company_id', ?, true)").param(company.toString()).query(String.class).single();
            ledger.post(draft);
        });
    }

    private static String jdbcOwner(String sql) throws SQLException {
        try (var c = ownerConnection(); var st = c.createStatement()) {
            if (!st.execute(sql)) {
                return null;
            }
            var rs = st.getResultSet();
            return rs.next() ? rs.getString(1) : null;
        }
    }
}
