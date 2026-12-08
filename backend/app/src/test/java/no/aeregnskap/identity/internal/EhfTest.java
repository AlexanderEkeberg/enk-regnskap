package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.helger.diagnostics.error.level.EErrorLevel;
import com.helger.schematron.sch.SchematronResourceSCH;
import com.helger.schematron.svrl.SVRLHelper;

import no.aeregnskap.platform.outbox.OutboxHandler;
import no.aeregnskap.platform.outbox.OutboxMessage;

/**
 * Fase B7: EHF (Peppol BIS Billing 3.0). Dokumentene valideres mot de offisielle Schematron-reglene
 * (CEN EN 16931 og Peppol, versjon 3.0.22) i {@code src/test/resources/peppol}.
 */
@TestPropertySource(properties = "regnskap.ehf.demo.unknown-recipients=0192:974760673")
class EhfTest extends BusinessTestSupport {

    static final String INVOICES = "/api/v1/invoices";
    static final String UNKNOWN_ORG = "974760673";

    static SchematronResourceSCH cen;
    static SchematronResourceSCH peppol;

    @Autowired
    List<OutboxHandler> handlers;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient jdbc;

    @BeforeAll
    static void loadRules() {
        cen = SchematronResourceSCH.builderFromClassPath("peppol/CEN-EN16931-UBL.sch").build();
        peppol = SchematronResourceSCH.builderFromClassPath("peppol/PEPPOL-EN16931-UBL.sch").build();
        assertThat(cen.isValidSchematron()).isTrue();
        assertThat(peppol.isValidSchematron()).isTrue();
    }

    /** Regler med flagg «fatal» (feil) som brytes. Advarsler godtas. */
    static List<String> errors(String xml) throws Exception {
        List<String> all = new java.util.ArrayList<>();
        for (SchematronResourceSCH rules : List.of(cen, peppol)) {
            var svrl = rules.applySchematronValidationToSVRL(new StreamSource(new StringReader(xml)));
            assertThat(svrl).isNotNull();
            SVRLHelper.getAllFailedAssertionsMoreOrEqualSevereThan(svrl, EErrorLevel.ERROR)
                .forEach(f -> all.add(f.getID() + ": " + f.getText()));
        }
        return all;
    }

    /** EHF-filen; {@code ApiClient.text} gir statuskoden på første linje */
    private static String xml(ApiClient api, String invoice) {
        String text = api.text(INVOICES + "/" + invoice + "/ehf");
        assertThat(text).startsWith("200\n");
        return text.substring(4);
    }

    /** Kjører SQL som appens databasebruker med RLS for foretaket, og gir første kolonne i første rad */
    private long asCompany(UUID companyId, String sql) throws java.sql.SQLException {
        try (var c = appConnection()) {
            c.setAutoCommit(false);
            try (var set = c.prepareStatement("SELECT set_config('app.company_id', ?, true)")) {
                set.setString(1, companyId.toString());
                set.execute();
            }
            try (var ps = c.createStatement(); var rs = ps.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            } finally {
                c.rollback();
            }
        }
    }

    private static String id(ApiClient.Response r) {
        assertThat(r.status()).as(String.valueOf(r.json())).isBetween(200, 201);
        return r.json().get("id").asString();
    }

    private static String customer(ApiClient api, String name, String orgNumber) {
        Map<String, Object> c = new HashMap<>();
        c.put("kind", "BUSINESS");
        c.put("name", name);
        c.put("orgNumber", orgNumber);
        c.put("delivery", "EHF");
        c.put("addressLine", "Postboks 10");
        c.put("postalCode", "1441");
        c.put("city", "Drøbak");
        return id(api.post("/api/v1/customers", c));
    }

    private static Map<String, Object> line(String description, String quantity, String price, String vat) {
        return Map.of("description", description, "quantity", quantity, "unitPrice", price, "vatCode", vat);
    }

    private static Map<String, Object> draft(String customer, List<Map<String, Object>> lines) {
        return Map.of("customerId", customer, "buyerReference", "Ressurs 4711", "lines", lines);
    }

    private void deliver(String invoiceId, UUID companyId) {
        OutboxHandler handler = handlers.stream().filter(h -> h.eventType().equals("invoice.issued")).findFirst().orElseThrow();
        transaction.executeWithoutResult(t -> {
            try {
                handler.handle(new OutboxMessage(1, "invoice.issued", invoiceId, companyId, "{}", 0));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @Test
    void reglenePlukkerOppFeil() throws Exception {
        String example = new String(getClass().getResourceAsStream("/peppol/peppol-eksempel-faktura.xml").readAllBytes(),
            java.nio.charset.StandardCharsets.UTF_8);
        assertThat(errors(example)).isEmpty();
        String broken = example.replaceAll("<cbc:BuyerReference>[^<]*</cbc:BuyerReference>", "");
        assertThat(errors(broken)).anyMatch(e -> e.startsWith("PEPPOL-EN16931-R003"));
    }

    @Test
    void fakturaOgKreditnotaMedBlandetMvaErGyldigEhf() throws Exception {
        Owner a = approvedOwner();
        ApiClient api = a.api();
        String c = customer(api, "Frogn kommune", "964948798");
        String invoice = id(api.post(INVOICES, draft(c, List.of(
            Map.of("description", "Personlig trening", "quantity", "1,5", "unit", "time", "unitPrice", "620", "vatCode", "3"),
            line("Mat på kurs", "3", "99,90", "33"),
            line("Bok (fritatt)", "1", "350", "5"),
            line("Seniortrim – unntatt", "6", "900", "6")))));
        assertThat(api.get(INVOICES + "/" + invoice + "/ehf").status()).isEqualTo(404); // utkast
        assertThat(api.post(INVOICES + "/" + invoice + "/issue").status()).isEqualTo(200);

        String xml = xml(api, invoice);
        assertThat(xml).contains("<cbc:EndpointID schemeID=\"0192\">964948798</cbc:EndpointID>",
            "<cbc:CompanyID>NO", "MVA</cbc:CompanyID>", "unitCode=\"HUR\"", "<cbc:BuyerReference>Ressurs 4711",
            "<cbc:ID>S</cbc:ID>", "<cbc:ID>Z</cbc:ID>", "<cbc:ID>E</cbc:ID>", "<cbc:StreetName>Storgata 1</cbc:StreetName>",
            "<cbc:PostalZone>1441</cbc:PostalZone>");
        assertThat(errors(xml)).isEmpty();

        var credit = api.post(INVOICES + "/" + invoice + "/credit", Map.of("reason", "Feil antall"));
        String creditXml = xml(api, id(credit));
        assertThat(creditXml).contains("<CreditNote", "<cbc:CreditNoteTypeCode>381", "<cac:InvoiceDocumentReference>");
        assertThat(errors(creditXml)).isEmpty();

        // Et annet foretak får ikke filen
        assertThat(approvedOwner().api().get(INVOICES + "/" + invoice + "/ehf").status()).isEqualTo(404);
    }

    @Test
    void rabattPerLinjeGirGyldigEhfOgRiktigeBeløp() throws Exception {
        Owner a = approvedOwner();
        ApiClient api = a.api();
        String c = customer(api, "Frogn kommune", "964948798");
        Map<String, Object> discounted = new HashMap<>(line("Personlig trening", "3", "333,33", "3"));
        discounted.put("discountPercent", "12,5");
        assertThat(api.post(INVOICES, draft(c, List.of(Map.of("description", "X", "quantity", "1", "unitPrice", "1",
            "vatCode", "3", "discountPercent", "100")))).code()).isEqualTo("INVALID_DISCOUNT");
        var created = api.post(INVOICES, draft(c, List.of(discounted, line("Bok (fritatt)", "1", "350", "5"))));
        String invoice = id(created);
        // 3 × 333,33 = 999,99; minus 12,5 % = 874,99125 → 874,99. MVA 25 % = 218,75.
        var first = created.json().get("lines").get(0);
        assertThat(first.get("netAmount").decimalValue()).isEqualByComparingTo("874.99");
        assertThat(first.get("vatAmount").decimalValue()).isEqualByComparingTo("218.75");
        assertThat(first.get("discountPercent").decimalValue()).isEqualByComparingTo("12.5");
        assertThat(created.json().get("total").decimalValue()).isEqualByComparingTo("1443.74");
        assertThat(api.post(INVOICES + "/" + invoice + "/issue").status()).isEqualTo(200);

        String xml = xml(api, invoice);
        assertThat(xml).contains("<cbc:AllowanceChargeReasonCode>95</cbc:AllowanceChargeReasonCode>",
            "<cbc:Amount currencyID=\"NOK\">125.00</cbc:Amount>", "<cbc:LineExtensionAmount currencyID=\"NOK\">874.99");
        assertThat(errors(xml)).isEmpty();

        // Kreditnotaen arver rabatten og går i null
        var credit = api.post(INVOICES + "/" + invoice + "/credit", Map.of("reason", "Feil pris"));
        assertThat(credit.json().get("total").decimalValue()).isEqualByComparingTo("1443.74");
        assertThat(errors(xml(api, id(credit)))).isEmpty();
    }

    @Test
    void foretakUtenforMvaRegisteretFårKategoriO() throws Exception {
        Owner a = approvedOwnerWithoutInvoiceSetup();
        ApiClient api = a.api();
        assertThat(api.put(INVOICES + "/settings", Map.of("addressLine", "Storgata 1", "postalCode", "1440", "city", "Drøbak",
            "bankAccount", "12345678903", "version", -1)).status()).isEqualTo(200);
        String invoice = id(api.post(INVOICES, draft(customer(api, "Frogn kommune", "964948798"),
            List.of(line("Trening", "2", "500", "6")))));
        api.post(INVOICES + "/" + invoice + "/issue");
        String xml = xml(api, invoice);
        assertThat(xml).contains("<cbc:ID>O</cbc:ID>").doesNotContain("MVA</cbc:CompanyID>");
        assertThat(errors(xml)).isEmpty();
    }

    @Test
    void sendesViaTransportenÉnGangOgLagresSlikDenBleSendt() throws Exception {
        Owner a = approvedOwner();
        ApiClient api = a.api();
        String c = customer(api, "Frogn kommune", "964948798");

        // EHF krever kjøperreferanse
        String noReference = id(api.post(INVOICES, Map.of("customerId", c, "lines", List.of(line("Trening", "1", "500", "3")))));
        assertThat(api.post(INVOICES + "/" + noReference + "/issue").code()).isEqualTo("EHF_NEEDS_BUYER_REFERENCE");

        String invoice = id(api.post(INVOICES, draft(c, List.of(line("Trening", "1", "500", "3")))));
        api.post(INVOICES + "/" + invoice + "/issue");
        deliver(invoice, a.companyId());
        deliver(invoice, a.companyId());

        var sending = api.get(INVOICES + "/" + invoice).json().get("sending");
        assertThat(sending.get("status").asString()).isEqualTo("SENT");
        assertThat(sending.get("transportReference").asString()).startsWith("demo-");
        assertThat(sending.get("history")).hasSize(1);
        assertThat(asCompany(a.companyId(), "SELECT count(*) FROM ehf_documents WHERE invoice_id = '" + invoice + "'::uuid"))
            .isEqualTo(1);
        // Den lagrede filen kan ikke endres, og et annet foretak ser den ikke
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> asCompany(a.companyId(),
            "UPDATE ehf_documents SET xml = 'x' WHERE invoice_id = '" + invoice + "'::uuid RETURNING 1"))
            .hasMessageContaining("permission denied"); // appen har ikke UPDATE, og en trigger stopper alle andre
        assertThat(asCompany(approvedOwner().companyId(),
            "SELECT count(*) FROM ehf_documents WHERE invoice_id = '" + invoice + "'::uuid")).isZero();
        assertThat(api.post(INVOICES + "/" + invoice + "/resend").code()).isEqualTo("NOT_RESENDABLE");
    }

    @Test
    void mottakerUtenforPeppolGirSynligFeilUtenNyeForsøk() throws Exception {
        Owner a = approvedOwner();
        ApiClient api = a.api();
        String invoice = id(api.post(INVOICES, draft(customer(api, "Brønnøysund", UNKNOWN_ORG),
            List.of(line("Kurs", "1", "1000", "3")))));
        api.post(INVOICES + "/" + invoice + "/issue");
        long before = jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = ?").param(invoice).query(Long.class).single();
        deliver(invoice, a.companyId());

        var view = api.get(INVOICES + "/" + invoice).json();
        assertThat(view.get("deliveryStatus").asString()).isEqualTo("FAILED");
        var sending = view.get("sending");
        assertThat(sending.get("lastError").asString()).contains("ikke registrert i Peppol");
        assertThat(sending.get("nextAttemptAt").isNull()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = ?").param(invoice).query(Long.class).single())
            .isEqualTo(before);

        // «Send på nytt» legger den i kø igjen
        var resent = api.post(INVOICES + "/" + invoice + "/resend");
        assertThat(resent.status()).isEqualTo(200);
        assertThat(resent.json().get("deliveryStatus").asString()).isEqualTo("QUEUED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = ?").param(invoice).query(Long.class).single())
            .isEqualTo(before + 1);
        // Et annet foretak kan ikke sende den på nytt
        assertThat(approvedOwner().api().post(INVOICES + "/" + invoice + "/resend").status()).isEqualTo(404);
    }
}
