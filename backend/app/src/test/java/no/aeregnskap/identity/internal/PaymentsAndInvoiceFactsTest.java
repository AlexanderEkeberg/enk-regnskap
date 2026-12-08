package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/** «Marker som betalt» med bokføring, og leveringssted og Foretaksregisteret på fakturaen. */
class PaymentsAndInvoiceFactsTest extends BusinessTestSupport {

    static final String INVOICES = "/api/v1/invoices";
    static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Oslo"));
    static final int YEAR = TODAY.getYear();

    private static String id(ApiClient.Response r) {
        assertThat(r.status()).as(String.valueOf(r.json())).isBetween(200, 201);
        return r.json().get("id").asString();
    }

    private static String customer(ApiClient api) {
        Map<String, Object> c = new HashMap<>();
        c.put("kind", "BUSINESS");
        c.put("name", "Frogn kommune");
        c.put("orgNumber", "964948798");
        c.put("email", "faktura@frogn.example");
        c.put("delivery", "EHF");
        c.put("addressLine", "Postboks 10");
        c.put("postalCode", "1441");
        c.put("city", "Drøbak");
        return id(api.post("/api/v1/customers", c));
    }

    /** 1,5 t × 620 (25 %) + 4 × 900 (unntatt) = 930 + 232,50 + 3 600 = 4 762,50 */
    private static String issued(ApiClient api, String deliveryPlace) {
        return issued(api, customer(api), deliveryPlace);
    }

    private static String issued(ApiClient api, String customerId, String deliveryPlace) {
        Map<String, Object> draft = new HashMap<>();
        draft.put("customerId", customerId);
        draft.put("buyerReference", "Ressurs 4711");
        if (deliveryPlace != null) {
            draft.put("deliveryPlace", deliveryPlace);
        }
        draft.put("lines", List.of(
            Map.of("description", "Personlig trening", "quantity", "1,5", "unitPrice", "620", "vatCode", "3"),
            Map.of("description", "Seniortrim", "quantity", "4", "unitPrice", "900", "vatCode", "6")));
        String invoice = id(api.post(INVOICES, draft));
        assertThat(api.post(INVOICES + "/" + invoice + "/issue").status()).isEqualTo(200);
        return invoice;
    }

    private static BigDecimal balance(ApiClient api, String account) {
        JsonNode trial = api.get("/api/v1/accounting/trial-balance?year=" + YEAR).json();
        for (JsonNode a : trial.get("accounts")) {
            if (a.get("account").asString().equals(account)) {
                return a.get("balance").decimalValue();
            }
        }
        return BigDecimal.ZERO;
    }

    @Test
    void betaltBokføresOgKanAngresMedMotpost() throws SQLException {
        Owner owner = approvedOwner();
        ApiClient api = owner.api();
        String invoice = issued(api, null);
        assertThat(balance(api, "1500")).isEqualByComparingTo("4762.50");

        assertThat(api.post(INVOICES + "/" + invoice + "/paid", Map.of("paidOn", TODAY.plusDays(1).toString())).code())
            .isEqualTo("INVALID_PAID_ON");
        var paid = api.post(INVOICES + "/" + invoice + "/paid", Map.of("paidOn", TODAY.toString()));
        assertThat(paid.status()).as(String.valueOf(paid.json())).isEqualTo(200);
        assertThat(paid.json().get("paidTotal").decimalValue()).isEqualByComparingTo("4762.50");
        assertThat(paid.json().get("paidOn").asString()).isEqualTo(TODAY.toString());
        assertThat(paid.json().get("overdue").asBoolean()).isFalse();
        assertThat(balance(api, "1500")).isEqualByComparingTo("0");
        assertThat(balance(api, "1920")).isEqualByComparingTo("4762.50");

        // Dobbelt klikk gir ikke dobbel betaling
        assertThat(api.post(INVOICES + "/" + invoice + "/paid", Map.of()).code()).isEqualTo("NOTHING_TO_PAY");
        var listed = api.get(INVOICES).json();
        assertThat(listed.get(0).get("paidTotal").decimalValue()).isEqualByComparingTo("4762.50");

        var undone = api.post(INVOICES + "/" + invoice + "/paid/undo");
        assertThat(undone.status()).isEqualTo(200);
        assertThat(undone.json().get("paidTotal").decimalValue()).isEqualByComparingTo("0");
        assertThat(undone.json().get("paidOn").isNull()).isTrue();
        assertThat(balance(api, "1500")).isEqualByComparingTo("4762.50");
        assertThat(balance(api, "1920")).isEqualByComparingTo("0");
        assertThat(api.post(INVOICES + "/" + invoice + "/paid/undo").code()).isEqualTo("NOT_PAID");

        // Kan markeres som betalt igjen
        assertThat(api.post(INVOICES + "/" + invoice + "/paid", Map.of()).status()).isEqualTo(200);
        assertThat(balance(api, "1920")).isEqualByComparingTo("4762.50");

        // Betalingene kan aldri endres eller slettes, heller ikke med databaseinnlogging som eier
        try (var c = ownerConnection(); var st = c.createStatement()) {
            assertThatThrownBy(() -> st.execute("UPDATE invoice_payments SET amount = 1 WHERE invoice_id = '" + invoice + "'"))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> st.execute("DELETE FROM invoice_payments WHERE invoice_id = '" + invoice + "'"))
                .isInstanceOf(SQLException.class);
        }
    }

    @Test
    void betalingGjelderBareDetSomIkkeErKreditert() throws SQLException {
        ApiClient api = approvedOwner().api();
        String invoice = issued(api, null);
        // Krediter seniortrim (linje 2: 3 600, unntatt)
        var credit = api.post(INVOICES + "/" + invoice + "/credit", Map.of("reason", "Avlyst",
            "lines", List.of(Map.of("lineNumber", 2, "quantity", "4"))));
        assertThat(credit.status()).as(String.valueOf(credit.json())).isEqualTo(201);
        var paid = api.post(INVOICES + "/" + invoice + "/paid", Map.of());
        assertThat(paid.json().get("paidTotal").decimalValue()).isEqualByComparingTo("1162.50");
        assertThat(balance(api, "1500")).isEqualByComparingTo("0");
    }

    @Test
    void andreForetakOgUtkastKanIkkeMarkeresSomBetalt() throws SQLException {
        ApiClient a = approvedOwner().api();
        String customer = customer(a);
        String invoice = issued(a, customer, null);
        assertThat(approvedOwner().api().post(INVOICES + "/" + invoice + "/paid", Map.of()).status()).isEqualTo(404);
        assertThat(client().post(INVOICES + "/" + invoice + "/paid", Map.of()).status()).isIn(401, 403);

        String draft = id(a.post(INVOICES, Map.of("customerId", customer, "lines", List.of(
            Map.of("description", "Time", "quantity", "1", "unitPrice", "100", "vatCode", "3")))));
        assertThat(a.post(INVOICES + "/" + draft + "/paid", Map.of()).code()).isEqualTo("NOT_PAYABLE");
    }

    @Test
    void leveringsstedOgForetaksregisteretStårPåFakturaenOgIEhf() throws Exception {
        Owner owner = approvedOwner();
        try (var c = ownerConnection(); var ps = c.prepareStatement("UPDATE companies SET business_registered = true WHERE id = ?")) {
            ps.setObject(1, owner.companyId());
            ps.executeUpdate();
        }
        ApiClient api = owner.api();
        String customer = customer(api);
        assertThat(api.post(INVOICES, Map.of("customerId", customer, "deliveryPlace", "x".repeat(121),
            "lines", List.of(Map.of("description", "Time", "quantity", "1", "unitPrice", "100", "vatCode", "3")))).code())
            .isEqualTo("INVALID_DELIVERY_PLACE");
        String invoice = issued(api, customer, "Treningssenteret, Drøbak");
        assertThat(api.get(INVOICES + "/" + invoice).json().get("deliveryPlace").asString()).isEqualTo("Treningssenteret, Drøbak");

        String text;
        try (var doc = Loader.loadPDF(api.bytes(INVOICES + "/" + invoice + "/pdf"))) {
            text = new PDFTextStripper().getText(doc);
        }
        assertThat(text).contains("Leveringssted: Treningssenteret, Drøbak", "FORETAKSREGISTERET", "MVA");
        assertThat(api.text(INVOICES + "/" + invoice + "/ehf")).contains("<cbc:CompanyLegalForm>Foretaksregisteret</cbc:CompanyLegalForm>");

        // Kreditnotaen beholder leveringsstedet
        var credit = api.post(INVOICES + "/" + invoice + "/credit", Map.of("reason", "Feil"));
        assertThat(credit.json().get("deliveryPlace").asString()).isEqualTo("Treningssenteret, Drøbak");
    }
}
