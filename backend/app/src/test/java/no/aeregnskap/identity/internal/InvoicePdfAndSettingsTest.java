package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.TestBeans.CapturingMailer;
import no.aeregnskap.platform.outbox.OutboxHandler;
import no.aeregnskap.platform.outbox.OutboxMessage;

/** Fase B6: fakturaoppsett, MVA-regelen for foretak utenfor MVA-registeret, PDF og e-post med PDF. */
class InvoicePdfAndSettingsTest extends BusinessTestSupport {

    static final String INVOICES = "/api/v1/invoices";
    static final int YEAR = LocalDate.now(ZoneId.of("Europe/Oslo")).getYear();

    @Autowired
    List<OutboxHandler> handlers;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CapturingMailer mailer;

    private static String id(ApiClient.Response r) {
        assertThat(r.status()).as(String.valueOf(r.json())).isBetween(200, 201);
        return r.json().get("id").asString();
    }

    private static String customer(ApiClient api, String delivery, String email) {
        Map<String, Object> c = new HashMap<>();
        c.put("kind", "BUSINESS");
        c.put("name", "Frogn kommune");
        c.put("orgNumber", "964948798");
        c.put("email", email);
        c.put("delivery", delivery);
        c.put("addressLine", "Postboks 10");
        c.put("postalCode", "1441");
        c.put("city", "Drøbak");
        return id(api.post("/api/v1/customers", c));
    }

    private static Map<String, Object> draft(String customer, String vat) {
        return Map.of("customerId", customer, "buyerReference", "Ressurs 4711", "lines", List.of(
            Map.of("description", "Personlig trening – november «senior»", "quantity", "1,5", "unitPrice", "620", "vatCode", vat)));
    }

    private static String pdfText(byte[] pdf) throws IOException {
        try (var doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    @Test
    void fakturaoppsettValideresOgKreves() throws SQLException {
        Owner a = approvedOwnerWithoutInvoiceSetup();
        ApiClient api = a.api();
        var empty = api.get(INVOICES + "/settings").json();
        assertThat(empty.get("complete").asBoolean()).isFalse();
        assertThat(empty.get("vatRegistered").asBoolean()).isFalse();

        // Uten oppsett kan fakturaen lages som utkast, men ikke utstedes
        String c = customer(api, "EHF", "faktura@frogn.example");
        String invoice = id(api.post(INVOICES, draft(c, "6")));
        assertThat(api.post(INVOICES + "/" + invoice + "/issue").code()).isEqualTo("INVOICE_SETTINGS_MISSING");

        Map<String, Object> settings = new HashMap<>(Map.of("addressLine", "Storgata 1", "postalCode", "1440", "city", "Drøbak",
            "bankAccount", "1234.56.78904", "version", -1));
        assertThat(api.put(INVOICES + "/settings", settings).code()).isEqualTo("INVALID_BANK_ACCOUNT");
        settings.put("bankAccount", "1234 56 78903");
        var saved = api.put(INVOICES + "/settings", settings);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.json().get("bankAccount").asString()).isEqualTo("12345678903");
        assertThat(saved.json().get("complete").asBoolean()).isTrue();
        assertThat(saved.json().get("iban").asString()).isEqualTo("NO7112345678903");
        assertThat(api.put(INVOICES + "/settings", settings).code()).isEqualTo("STALE_VERSION");

        // SWIFT og vår referanse er valgfrie; SWIFT må se riktig ut
        settings.put("version", saved.json().get("version").asInt());
        settings.put("swift", "DNB");
        assertThat(api.put(INVOICES + "/settings", settings).code()).isEqualTo("INVALID_SWIFT");
        settings.put("swift", "dnba nokk");
        settings.put("ourReference", "Kari Nordmann");
        var withSwift = api.put(INVOICES + "/settings", settings).json();
        assertThat(withSwift.get("swift").asString()).isEqualTo("DNBANOKK");
        assertThat(withSwift.get("ourReference").asString()).isEqualTo("Kari Nordmann");
        settings.put("version", withSwift.get("version").asInt());

        // Ikke MVA-registrert: MVA kan ikke legges på, «unntatt» går
        assertThat(api.post(INVOICES, draft(c, "3")).code()).isEqualTo("NOT_VAT_REGISTERED");
        assertThat(api.post(INVOICES, draft(c, "5")).code()).isEqualTo("NOT_VAT_REGISTERED");
        assertThat(api.post(INVOICES + "/" + invoice + "/issue").status()).isEqualTo(200);

        // Et annet foretak ser ikke oppsettet
        Owner b = approvedOwnerWithoutInvoiceSetup();
        assertThat(b.api().get(INVOICES + "/settings").json().get("complete").asBoolean()).isFalse();
    }

    @Test
    void pdfHarDeLovpålagteOpplysningene() throws Exception {
        Owner a = approvedOwner();
        ApiClient api = a.api();
        String invoice = id(api.post(INVOICES, draft(customer(api, "EHF", "faktura@frogn.example"), "3")));
        assertThat(api.get(INVOICES + "/" + invoice + "/pdf").status()).isEqualTo(404); // utkast har ingen PDF
        api.post(INVOICES + "/" + invoice + "/issue");

        byte[] pdf = api.bytes(INVOICES + "/" + invoice + "/pdf");
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        String text = pdfText(pdf);
        assertThat(text).contains("FAKTURA", YEAR + "-001", "Demoforetak ENK", "Storgata 1", "1440 DRØBAK", " MVA",
            "Frogn kommune", "Postboks 10, 1441 Drøbak", "Org.nr. 964 948 798", "Deres ref.: Ressurs 4711",
            "Personlig trening – november «senior»", "Leveringsdato", "Forfallsdato", "930,00", "MVA 25 %", "BETALINGSINFORMASJON", "IBAN:", "forliksrådet",
            "232,50", "1 162,50", "1234.56.78903", "Leveringssted: Postboks 10, 1441 Drøbak");
        // Demoforetaket er ikke i Foretaksregisteret
        assertThat(text).doesNotContain("Foretaksregisteret");

        // Kreditnotaen får egen PDF
        var credit = api.post(INVOICES + "/" + invoice + "/credit", Map.of("reason", "Feil antall"));
        String creditText = pdfText(api.bytes(INVOICES + "/" + credit.json().get("id").asString() + "/pdf"));
        assertThat(creditText).contains("KREDITNOTA", "K" + YEAR + "-001", "Gjelder faktura", YEAR + "-001", "Årsak: Feil antall",
            "-kr 1 162,50");

        // Et annet foretak får ikke PDF-en
        assertThat(approvedOwner().api().get(INVOICES + "/" + invoice + "/pdf").status()).isEqualTo(404);
    }

    @Test
    void fakturaPåEpostSendesMedPdf() throws Exception {
        Owner a = approvedOwner();
        ApiClient api = a.api();
        String email = "regnskap-" + System.nanoTime() + "@kunde.example";
        String invoice = id(api.post(INVOICES, draft(customer(api, "EMAIL", email), "3")));
        api.post(INVOICES + "/" + invoice + "/issue");
        OutboxHandler handler = handlers.stream().filter(h -> h.eventType().equals("invoice.issued")).findFirst().orElseThrow();
        var message = new OutboxMessage(1, "invoice.issued", invoice, a.companyId(), "{}", 0);
        for (int i = 0; i < 2; i++) {
            transaction.executeWithoutResult(t -> {
                try {
                    handler.handle(message);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        assertThat(mailer.to(email)).hasSize(1); // sendt én gang selv om hendelsen kom to ganger
        assertThat(mailer.to(email).get(0).subject()).isEqualTo("Faktura " + YEAR + "-001 fra Demoforetak ENK");
        var attachment = mailer.attachments().stream().filter(x -> x.filename().equals("faktura-" + YEAR + "-001.pdf")).toList();
        assertThat(attachment).isNotEmpty();
        assertThat(pdfText(attachment.get(attachment.size() - 1).content())).contains("FAKTURA");
        assertThat(api.get(INVOICES + "/" + invoice).json().get("deliveryStatus").asString()).isEqualTo("SENT");
    }
}
