package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/** Fase B5: kreditnota som eget dokument i egen serie, bokført som motpostering. */
class CreditNoteTest extends BusinessTestSupport {

    static final String INVOICES = "/api/v1/invoices";
    static final int YEAR = LocalDate.now(ZoneId.of("Europe/Oslo")).getYear();

    private record Issued(Owner owner, String id, JsonNode json) {
    }

    private static Map<String, Object> line(String description, String quantity, String price, String vat) {
        return Map.of("description", description, "quantity", quantity, "unitPrice", price, "vatCode", vat);
    }

    private static String id(ApiClient.Response r) {
        assertThat(r.status()).as(String.valueOf(r.json())).isBetween(200, 201);
        return r.json().get("id").asString();
    }

    /** Faktura: 1,5 t × 620 (25 %) + 4 × 900 (unntatt) = 930 + 232,50 + 3 600 = 4 762,50 */
    private Issued issued(Owner owner) {
        Map<String, Object> customer = new HashMap<>();
        customer.put("kind", "BUSINESS");
        customer.put("name", "Frogn kommune");
        customer.put("orgNumber", "964948798");
        customer.put("email", "faktura@frogn.example");
        customer.put("delivery", "EHF");
        customer.put("paymentTermsDays", 30);
        String customerId = id(owner.api().post("/api/v1/customers", customer));
        String invoice = id(owner.api().post(INVOICES, Map.of("customerId", customerId, "buyerReference", "Ressurs 4711", "lines", List.of(
            line("Personlig trening", "1,5", "620", "3"), line("Seniortrim", "4", "900", "6")))));
        var issued = owner.api().post(INVOICES + "/" + invoice + "/issue");
        assertThat(issued.status()).isEqualTo(200);
        return new Issued(owner, invoice, issued.json());
    }

    private static BigDecimal balance(JsonNode trial, String account) {
        for (JsonNode a : trial.get("accounts")) {
            if (a.get("account").asString().equals(account)) {
                return a.get("balance").decimalValue();
            }
        }
        return BigDecimal.ZERO;
    }

    @Test
    void helKreditnotaOppheverFakturaenIRegnskapet() throws SQLException {
        Issued inv = issued(approvedOwner());
        ApiClient api = inv.owner().api();
        var credit = api.post(INVOICES + "/" + inv.id() + "/credit", Map.of("reason", "Feil kunde"));
        assertThat(credit.status()).as(String.valueOf(credit.json())).isEqualTo(201);
        JsonNode cn = credit.json();
        assertThat(cn.get("kind").asString()).isEqualTo("CREDIT_NOTE");
        assertThat(cn.get("number").asString()).isEqualTo("K" + YEAR + "-001");
        assertThat(cn.get("creditsNumber").asString()).isEqualTo(YEAR + "-001");
        assertThat(cn.get("creditReason").asString()).isEqualTo("Feil kunde");
        assertThat(cn.get("total").decimalValue()).isEqualByComparingTo("4762.50");
        assertThat(cn.get("customerName").asString()).isEqualTo("Frogn kommune");

        // Motposteringen nuller ut kundefordring, salg og MVA
        var trial = api.get("/api/v1/accounting/trial-balance?year=" + YEAR).json();
        for (String account : List.of("1500", "3000", "2700", "3200")) {
            assertThat(balance(trial, account)).as(account).isEqualByComparingTo("0");
        }
        var journal = api.get("/api/v1/accounting/journal?year=" + YEAR).json();
        assertThat(journal.size()).isEqualTo(2);
        assertThat(journal.get(1).get("sourceType").asString()).isEqualTo("CREDIT_NOTE");

        // Fakturaen er urørt, men viser kreditnotaen og er ikke lenger utestående
        JsonNode original = api.get(INVOICES + "/" + inv.id()).json();
        assertThat(original.get("total").decimalValue()).isEqualByComparingTo("4762.50");
        assertThat(original.get("creditedTotal").decimalValue()).isEqualByComparingTo("4762.50");
        assertThat(original.get("creditNotes").get(0).get("number").asString()).isEqualTo("K" + YEAR + "-001");
        assertThat(original.get("lines").get(0).get("remainingQuantity").decimalValue()).isEqualByComparingTo("0");

        // Ingenting mer å kreditere, og en kreditnota kan ikke krediteres
        assertThat(api.post(INVOICES + "/" + inv.id() + "/credit", Map.of("reason", "Igjen")).code()).isEqualTo("NOTHING_TO_CREDIT");
        assertThat(api.post(INVOICES + "/" + cn.get("id").asString() + "/credit", Map.of("reason", "X")).code()).isEqualTo("NOT_CREDITABLE");
        // Neste faktura får fortsatt neste fakturanummer (egen serie)
        String next = id(api.post(INVOICES, Map.of("buyerReference", "Ressurs 4711", "customerId", inv.json().get("customerId").asString(),
            "lines", List.of(line("Ny time", "1", "620", "3")))));
        assertThat(api.post(INVOICES + "/" + next + "/issue").json().get("number").asString()).isEqualTo(YEAR + "-002");
    }

    @Test
    void delvisKrediteringKanIkkeOverstigeFakturaen() throws SQLException {
        Issued inv = issued(approvedOwner());
        ApiClient api = inv.owner().api();
        String path = INVOICES + "/" + inv.id() + "/credit";
        var part = api.post(path, Map.of("reason", "En halv time for mye", "lines", List.of(Map.of("lineNumber", 1, "quantity", "0,5"))));
        assertThat(part.status()).isEqualTo(201);
        assertThat(part.json().get("subtotal").decimalValue()).isEqualByComparingTo("310.00");
        assertThat(part.json().get("vatTotal").decimalValue()).isEqualByComparingTo("77.50");

        assertThat(api.post(path, Map.of("reason", "For mye", "lines", List.of(Map.of("lineNumber", 1, "quantity", "1,5")))).code())
            .isEqualTo("INVALID_CREDIT_QUANTITY");
        assertThat(api.post(path, Map.of("reason", "Finnes ikke", "lines", List.of(Map.of("lineNumber", 9, "quantity", "1")))).code())
            .isEqualTo("INVALID_CREDIT_QUANTITY");
        assertThat(api.post(path, Map.of("reason", " ")).code()).isEqualTo("REASON_REQUIRED");

        // Resten krediteres: til sammen nøyaktig fakturabeløpet
        var rest = api.post(path, Map.of("reason", "Avlyst"));
        assertThat(rest.json().get("number").asString()).isEqualTo("K" + YEAR + "-002");
        assertThat(rest.json().get("total").decimalValue()).isEqualByComparingTo("4375.00");
        assertThat(api.get(INVOICES + "/" + inv.id()).json().get("creditedTotal").decimalValue()).isEqualByComparingTo("4762.50");
        var trial = api.get("/api/v1/accounting/trial-balance?year=" + YEAR).json();
        assertThat(balance(trial, "1500")).isEqualByComparingTo("0");
        assertThat(balance(trial, "2700")).isEqualByComparingTo("0");
    }

    @Test
    void toSamtidigeKreditnotaerKreditererBareEnGang() throws Exception {
        Issued inv = issued(approvedOwner());
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        List<Future<ApiClient.Response>> results = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return inv.owner().api().post(INVOICES + "/" + inv.id() + "/credit", Map.of("reason", "Dobbeltklikk"));
            }));
        }
        start.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (var f : results) {
            statuses.add(f.get().status());
        }
        pool.shutdown();
        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
    }

    @Test
    void utkastOgAndreForetaksFakturaerKanIkkeKrediteres() throws SQLException {
        Issued inv = issued(approvedOwner());
        Owner other = approvedOwner();
        assertThat(other.api().post(INVOICES + "/" + inv.id() + "/credit", Map.of("reason", "Tyveri")).status()).isEqualTo(404);
        String draft = id(inv.owner().api().post(INVOICES, Map.of("buyerReference", "Ressurs 4711", "customerId", inv.json().get("customerId").asString(),
            "lines", List.of(line("X", "1", "10", "3")))));
        assertThat(inv.owner().api().post(INVOICES + "/" + draft + "/credit", Map.of("reason", "X")).code()).isEqualTo("NOT_CREDITABLE");
        assertThat(inv.owner().api().get(INVOICES + "/" + inv.id()).json().get("creditedTotal").decimalValue()).isEqualByComparingTo("0");
    }
}
