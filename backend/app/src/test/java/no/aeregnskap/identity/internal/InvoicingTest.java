package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.platform.outbox.OutboxHandler;
import no.aeregnskap.platform.outbox.OutboxMessage;
import tools.jackson.databind.JsonNode;

/** Fase B4: fakturautkast, utstedelse med nummer uten hull, bokføring og låsing. */
class InvoicingTest extends BusinessTestSupport {

    static final String INVOICES = "/api/v1/invoices";
    static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Oslo"));

    @Autowired
    List<OutboxHandler> handlers;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient jdbc;

    private static Map<String, Object> customer(String name, String org, String delivery) {
        Map<String, Object> m = new HashMap<>();
        m.put("kind", org == null ? "PERSON" : "BUSINESS");
        m.put("name", name);
        m.put("orgNumber", org);
        m.put("email", "faktura@kunde.example");
        m.put("delivery", delivery);
        m.put("paymentTermsDays", 14);
        return m;
    }

    private static Map<String, Object> service(String name, String price, String vat) {
        return Map.of("name", name, "unit", "time", "unitPrice", price, "vatCode", vat);
    }

    private static Map<String, Object> line(String serviceId, String description, String quantity, String price, String vat) {
        Map<String, Object> m = new HashMap<>();
        m.put("serviceId", serviceId);
        m.put("description", description);
        m.put("quantity", quantity);
        m.put("unitPrice", price);
        m.put("vatCode", vat);
        return m;
    }

    private static Map<String, Object> draft(String customerId, List<Map<String, Object>> lines) {
        Map<String, Object> m = new HashMap<>();
        m.put("customerId", customerId);
        m.put("buyerReference", "Ressurs 4711");
        m.put("lines", lines);
        return m;
    }

    private static String id(ApiClient.Response r) {
        assertThat(r.status()).as(String.valueOf(r.json())).isBetween(200, 201);
        return r.json().get("id").asString();
    }

    private record Setup(Owner owner, String customer, String training, String senior) {
    }

    private Setup setup() throws SQLException {
        Owner a = approvedOwner();
        String customer = id(a.api().post("/api/v1/customers", customer("Frogn kommune", "964948798", "EHF")));
        String training = id(a.api().post("/api/v1/services", service("Personlig trening", "620", "3")));
        String senior = id(a.api().post("/api/v1/services", service("Seniortrim", "900", "6")));
        return new Setup(a, customer, training, senior);
    }

    private String simpleDraft(Setup s) {
        return id(s.owner().api().post(INVOICES, draft(s.customer(), List.of(line(s.training(), null, "1", null, null)))));
    }

    @Test
    void utkastMedBlandetMvaUtstedesOgBokføres() throws SQLException {
        Setup s = setup();
        ApiClient api = s.owner().api();
        var created = api.post(INVOICES, draft(s.customer(), List.of(
            line(s.training(), null, "1,5", null, null),                     // 1,5 × 620 = 930, MVA 232,50
            line(null, "Kostholdsplan", "1", "99,99", "31"),                 // 99,99, MVA 15 % = 15,00 (14,9985)
            line(s.senior(), "Seniortrim november", "4", null, null),        // 3 600, unntatt
            line(null, "Treningsprogram til eksport", "1", "500", "5"))));   // 500, 0 %
        assertThat(created.status()).isEqualTo(201);
        JsonNode inv = created.json();
        String id = inv.get("id").asString();
        assertThat(inv.get("status").asString()).isEqualTo("DRAFT");
        assertThat(inv.get("number").isNull()).isTrue();
        assertThat(inv.get("dueDate").asString()).isEqualTo(TODAY.plusDays(14).toString());
        assertThat(inv.get("lines").get(0).get("description").asString()).isEqualTo("Personlig trening");
        assertThat(inv.get("lines").get(0).get("netAmount").decimalValue()).isEqualByComparingTo("930.00");
        assertThat(inv.get("lines").get(0).get("vatAmount").decimalValue()).isEqualByComparingTo("232.50");
        assertThat(inv.get("lines").get(1).get("vatAmount").decimalValue()).isEqualByComparingTo("15.00");
        assertThat(inv.get("lines").get(2).get("vatCode").asString()).isEqualTo("6");
        assertThat(inv.get("subtotal").decimalValue()).isEqualByComparingTo("5129.99");
        assertThat(inv.get("vatTotal").decimalValue()).isEqualByComparingTo("247.50");
        assertThat(inv.get("total").decimalValue()).isEqualByComparingTo("5377.49");

        var issued = api.post(INVOICES + "/" + id + "/issue", Map.of("version", inv.get("version").asInt()));
        assertThat(issued.status()).as(String.valueOf(issued.json())).isEqualTo(200);
        assertThat(issued.json().get("status").asString()).isEqualTo("ISSUED");
        assertThat(issued.json().get("number").asString()).isEqualTo(TODAY.getYear() + "-001");
        assertThat(issued.json().get("customerName").asString()).isEqualTo("Frogn kommune");
        assertThat(issued.json().get("deliveryStatus").asString()).isEqualTo("QUEUED");
        String journalRef = issued.json().get("journalReference").asString();

        // Bokført: 1500 debet hele beløpet, salgskonto og MVA-konto per kode
        var journal = api.get("/api/v1/accounting/journal?year=" + TODAY.getYear()).json();
        assertThat(journal.size()).isEqualTo(1);
        assertThat(journal.get(0).get("reference").asString()).isEqualTo(journalRef);
        Map<String, BigDecimal> credit = new HashMap<>();
        BigDecimal debit = BigDecimal.ZERO;
        for (JsonNode l : journal.get(0).get("lines")) {
            debit = debit.add(l.get("debit").decimalValue());
            credit.merge(l.get("account").asString(), l.get("credit").decimalValue(), BigDecimal::add);
        }
        assertThat(debit).isEqualByComparingTo("5377.49");
        assertThat(credit.get("3000")).isEqualByComparingTo("1029.99");
        assertThat(credit.get("2700")).isEqualByComparingTo("232.50");
        assertThat(credit.get("2701")).isEqualByComparingTo("15.00");
        assertThat(credit.get("3200")).isEqualByComparingTo("3600.00");
        assertThat(credit.get("3100")).isEqualByComparingTo("500.00");
        var trial = api.get("/api/v1/accounting/trial-balance?year=" + TODAY.getYear()).json();
        assertThat(trial.get("totalDebit").decimalValue()).isEqualByComparingTo(trial.get("totalCredit").decimalValue());

        // Dobbeltklikk på «Utsted» gir samme faktura og ingen ny bokføring
        var again = api.post(INVOICES + "/" + id + "/issue", Map.of("version", inv.get("version").asInt()));
        assertThat(again.json().get("number").asString()).isEqualTo(TODAY.getYear() + "-001");
        assertThat(api.get("/api/v1/accounting/journal?year=" + TODAY.getYear()).json().size()).isEqualTo(1);

        // Utstedt faktura kan ikke endres eller slettes, verken via API eller i databasen
        Map<String, Object> change = draft(s.customer(), List.of(line(s.training(), null, "9", null, null)));
        change.put("version", issued.json().get("version").asInt());
        assertThat(api.put(INVOICES + "/" + id, change).code()).isEqualTo("INVOICE_ISSUED");
        assertThat(api.delete(INVOICES + "/" + id).code()).isEqualTo("INVOICE_ISSUED");
        for (String sql : List.of("UPDATE invoices SET total = 1 WHERE id = '" + id + "'",
                "DELETE FROM invoices WHERE id = '" + id + "'",
                "UPDATE invoice_lines SET quantity = 9 WHERE invoice_id = '" + id + "'",
                "DELETE FROM invoice_lines WHERE invoice_id = '" + id + "'")) {
            assertThatThrownBy(() -> {
                try (var c = ownerConnection(); var st = c.createStatement()) {
                    st.execute(sql);
                }
            }).as(sql).hasMessageContaining("utstedt faktura kan ikke endres");
        }
        assertThat(auditTypes(s.owner().companyId())).contains("INVOICE_DRAFT_CREATED", "INVOICE_ISSUED");
    }

    @Test
    void dobbelInnsendingAvUtkastGirEttUtkast() throws SQLException {
        Setup s = setup();
        Map<String, Object> body = draft(s.customer(), List.of(line(s.training(), null, "1", null, null)));
        body.put("requestId", UUID.randomUUID().toString());
        String first = id(s.owner().api().post(INVOICES, body));
        String second = id(s.owner().api().post(INVOICES, body));
        assertThat(second).isEqualTo(first);
        assertThat(s.owner().api().get(INVOICES).json().size()).isEqualTo(1);
    }

    @Test
    void utkastKanEndresMedVersjonOgSlettes() throws SQLException {
        Setup s = setup();
        ApiClient api = s.owner().api();
        String id = simpleDraft(s);
        Map<String, Object> change = draft(s.customer(), List.of(line(s.training(), "Trening, 2 timer", "2", null, null)));
        change.put("version", 0);
        var updated = api.put(INVOICES + "/" + id, change);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.json().get("total").decimalValue()).isEqualByComparingTo("1550.00");
        assertThat(api.put(INVOICES + "/" + id, change).code()).isEqualTo("STALE_VERSION");
        assertThat(api.delete(INVOICES + "/" + id).status()).isEqualTo(204);
        assertThat(api.get(INVOICES + "/" + id).status()).isEqualTo(404);
    }

    @Test
    void samtidigeUtstedelserGirNummerUtenHullOgSammeFakturaBareEnGang() throws Exception {
        Setup s = setup();
        List<String> drafts = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            drafts.add(simpleDraft(s));
        }
        // Fire fakturaer utstedes samtidig, og den første også fra to faner samtidig
        List<String> targets = new ArrayList<>(drafts);
        targets.add(drafts.get(0));
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(targets.size());
        List<Future<ApiClient.Response>> results = new ArrayList<>();
        for (String id : targets) {
            results.add(pool.submit(() -> {
                start.await();
                return s.owner().api().post(INVOICES + "/" + id + "/issue");
            }));
        }
        start.countDown();
        var numbers = new HashSet<String>();
        for (var f : results) {
            var r = f.get();
            assertThat(r.status()).as(String.valueOf(r.json())).isEqualTo(200);
            numbers.add(r.json().get("number").asString());
        }
        pool.shutdown();
        int y = TODAY.getYear();
        assertThat(numbers).containsExactlyInAnyOrder(y + "-001", y + "-002", y + "-003", y + "-004");
        assertThat(s.owner().api().get("/api/v1/accounting/journal?year=" + y).json().size()).isEqualTo(4);
    }

    @Test
    void ugyldigeFakturaerStoppes() throws SQLException {
        Setup s = setup();
        ApiClient api = s.owner().api();
        assertThat(api.post(INVOICES, draft(null, List.of())).code()).isEqualTo("CUSTOMER_REQUIRED");
        assertThat(api.post(INVOICES, draft(s.customer(), List.of(line(null, "X", "0", "10", "3")))).code()).isEqualTo("INVALID_QUANTITY");
        assertThat(api.post(INVOICES, draft(s.customer(), List.of(line(null, "X", "1", "1,234", "3")))).code()).isEqualTo("INVALID_PRICE");
        assertThat(api.post(INVOICES, draft(s.customer(), List.of(line(null, "X", "1", "-5", "3")))).code()).isEqualTo("INVALID_PRICE");
        assertThat(api.post(INVOICES, draft(s.customer(), List.of(line(null, "X", "1", "10", "7")))).code()).isEqualTo("INVALID_VAT_CODE");
        assertThat(api.post(INVOICES, draft(s.customer(), List.of(line(null, "", "1", "10", "3")))).code()).isEqualTo("INVALID_DESCRIPTION");

        String person = id(api.post("/api/v1/customers", customer("Ola Olsen", null, "EMAIL")));
        Map<String, Object> ehfToPerson = draft(person, List.of(line(s.training(), null, "1", null, null)));
        ehfToPerson.put("delivery", "EHF");
        assertThat(api.post(INVOICES, ehfToPerson).code()).isEqualTo("EHF_NEEDS_ORG_NUMBER");

        String empty = id(api.post(INVOICES, draft(s.customer(), List.of())));
        assertThat(api.post(INVOICES + "/" + empty + "/issue").code()).isEqualTo("NO_LINES");

        Map<String, Object> future = draft(s.customer(), List.of(line(s.training(), null, "1", null, null)));
        future.put("issueDate", TODAY.plusDays(3).toString());
        String later = id(api.post(INVOICES, future));
        assertThat(api.post(INVOICES + "/" + later + "/issue").code()).isEqualTo("FUTURE_DATE");

        Map<String, Object> backwards = draft(s.customer(), List.of(line(s.training(), null, "1", null, null)));
        backwards.put("issueDate", TODAY.toString());
        backwards.put("dueDate", TODAY.minusDays(1).toString());
        assertThat(api.post(INVOICES, backwards).code()).isEqualTo("INVALID_DUE_DATE");
        // Ingen av forsøkene ble bokført eller fikk nummer
        assertThat(api.get("/api/v1/accounting/journal?year=" + TODAY.getYear()).json().size()).isZero();
    }

    @Test
    void etForetakKanIkkeRøreEtAnnetsFakturaer() throws SQLException {
        Setup a = setup();
        Setup b = setup();
        String invoice = simpleDraft(a);
        ApiClient other = b.owner().api();
        assertThat(other.get(INVOICES).json().size()).isZero();
        assertThat(other.get(INVOICES + "/" + invoice).status()).isEqualTo(404);
        assertThat(other.post(INVOICES + "/" + invoice + "/issue").status()).isEqualTo(404);
        assertThat(other.delete(INVOICES + "/" + invoice).status()).isEqualTo(404);
        Map<String, Object> change = draft(b.customer(), List.of(line(b.training(), null, "1", null, null)));
        change.put("version", 0);
        assertThat(other.put(INVOICES + "/" + invoice, change).status()).isEqualTo(404);
        // B kan ikke bruke A sin kunde eller tjeneste på sin egen faktura
        assertThat(other.post(INVOICES, draft(a.customer(), List.of(line(b.training(), null, "1", null, null)))).code())
            .isEqualTo("INVALID_CUSTOMER");
        assertThat(other.post(INVOICES, draft(b.customer(), List.of(line(a.training(), null, "1", null, null)))).code())
            .isEqualTo("INVALID_SERVICE");
        assertThat(countAs(b.owner().companyId(), "invoices", UUID.fromString(invoice))).isZero();
        assertThat(countAs(a.owner().companyId(), "invoices", UUID.fromString(invoice))).isEqualTo(1);
        // A sitt utkast er fortsatt urørt
        assertThat(a.owner().api().get(INVOICES + "/" + invoice).json().get("status").asString()).isEqualTo("DRAFT");
    }

    @Test
    void ehfSendesBareÉnGangSelvOmHendelsenKommerToGanger() throws Exception {
        Setup s = setup();
        String id = simpleDraft(s);
        assertThat(s.owner().api().post(INVOICES + "/" + id + "/issue").status()).isEqualTo(200);
        OutboxHandler handler = handlers.stream().filter(h -> h.eventType().equals("invoice.issued")).findFirst().orElseThrow();
        long outboxId = jdbc.sql("SELECT id FROM outbox WHERE event_type = 'invoice.issued' AND aggregate_id = ?")
            .param(id).query(Long.class).single();
        var message = new OutboxMessage(outboxId, "invoice.issued", id, s.owner().companyId(), "{}", 0);
        // To ganger: mottakeren må tåle samme hendelse flere ganger
        for (int i = 0; i < 2; i++) {
            transaction.executeWithoutResult(t -> {
                try {
                    handler.handle(message);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        var view = s.owner().api().get(INVOICES + "/" + id).json();
        assertThat(view.get("deliveryStatus").asString()).isEqualTo("SENT");
        assertThat(view.get("sending").get("history")).hasSize(1);
    }

    @Test
    void funksjonsbryterAvSkjulerFakturaer() throws SQLException {
        Owner a = approvedOwner();
        setFlag("fakturering", "OFF");
        try {
            assertThat(a.api().get(INVOICES).code()).isEqualTo("FEATURE_UNAVAILABLE");
            assertThat(a.api().get("/api/v1/company/features").json().get("invoices").asBoolean()).isFalse();
        } finally {
            setFlag("fakturering", "ALL");
        }
    }

    private List<String> auditTypes(UUID companyId) {
        return jdbc.sql("SELECT event_type FROM audit_log WHERE company_id = ? ORDER BY id").param(companyId)
            .query(String.class).list();
    }
}
