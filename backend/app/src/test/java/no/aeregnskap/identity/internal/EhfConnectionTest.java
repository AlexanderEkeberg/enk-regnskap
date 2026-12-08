package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.FakeRecommand;
import no.aeregnskap.platform.ScheduledJobs;
import no.aeregnskap.platform.outbox.OutboxHandler;
import no.aeregnskap.platform.outbox.OutboxMessage;

/**
 * Foretakets egen Recommand-konto: nøkkelen sjekkes, lagres kryptert og brukes til EHF-sending. Kvittering
 * (levert/feilet) kommer med signert webhook eller fra kontrolljobben, og sendinger telles mot månedsgrensen.
 */
class EhfConnectionTest extends BusinessTestSupport {

    static final String URL = "/api/v1/connections/ehf";

    @Autowired
    List<OutboxHandler> handlers;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    ScheduledJobs jobs;
    @Autowired
    no.aeregnskap.TestBeans.CapturingMailer mailer;

    private String customer(ApiClient api) {
        Map<String, Object> c = new HashMap<>();
        c.put("kind", "BUSINESS");
        c.put("name", "Frogn kommune");
        c.put("orgNumber", "964948798");
        c.put("email", "faktura@frogn.example");
        c.put("delivery", "EHF");
        c.put("addressLine", "Postboks 10");
        c.put("postalCode", "1441");
        c.put("city", "Drøbak");
        return api.post("/api/v1/customers", c).json().get("id").asString();
    }

    /** Utsteder og sender en EHF-faktura; returnerer fakturaens id og Recommands dokument-id */
    private String[] sendEhf(Owner owner, String customer) {
        ApiClient api = owner.api();
        var draft = api.post("/api/v1/invoices", Map.of("customerId", customer, "buyerReference", "Ressurs 4711",
            "lines", List.of(Map.of("description", "Trening", "quantity", "1", "unitPrice", "500", "vatCode", "3"))));
        String invoice = draft.json().get("id").asString();
        assertThat(api.post("/api/v1/invoices/" + invoice + "/issue").status()).isEqualTo(200);
        int before = FakeRecommand.SENT.size();
        OutboxHandler handler = handlers.stream().filter(h -> h.eventType().equals("invoice.issued")).findFirst().orElseThrow();
        transaction.executeWithoutResult(t -> {
            try {
                handler.handle(new OutboxMessage(1, "invoice.issued", invoice, owner.companyId(), "{}", 0));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(FakeRecommand.SENT.size()).isGreaterThan(before);
        String ref = api.get("/api/v1/invoices/" + invoice).json().get("sending").get("transportReference").asString();
        return new String[] {invoice, ref.substring("recommand:".length())};
    }

    private static String sign(String secret, byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    private int webhook(String token, byte[] body, String signature) throws Exception {
        var req = MockMvcRequestBuilders.post("/api/v1/webhooks/recommand/" + token).secure(true)
            .contentType(MediaType.APPLICATION_JSON).content(body).header("X-Forwarded-For", "10.9.9.9");
        if (signature != null) {
            req.header("X-Signature", signature);
        }
        return mvc.perform(req).andReturn().getResponse().getStatus();
    }

    @Test
    void egenRecommandNøkkelKvitteringOgMånedsgrense() throws Exception {
        Owner owner = approvedOwner();
        ApiClient api = owner.api();
        assertThat(api.get(URL).json().get("connected").asBoolean()).isFalse();

        assertThat(api.put(URL, Map.of("apiKey", "key_feil", "apiSecret", "secret_feil")).code()).isEqualTo("RECOMMAND_KEY_REJECTED");
        assertThat(api.put(URL, Map.of("apiKey", FakeRecommand.KEY, "apiSecret", FakeRecommand.SECRET)).code())
            .isEqualTo("RECOMMAND_COMPANY_MISSING");

        FakeRecommand.COMPANIES.add(owner.orgNumber());
        int webhooksBefore = FakeRecommand.WEBHOOKS.size();
        var saved = api.put(URL, Map.of("apiKey", FakeRecommand.KEY, "apiSecret", FakeRecommand.SECRET));
        assertThat(saved.status()).as(String.valueOf(saved.json())).isEqualTo(200);
        assertThat(saved.json().get("connected").asBoolean()).isTrue();
        assertThat(saved.json().get("playground").asBoolean()).isFalse();
        assertThat(saved.json().get("webhook").asBoolean()).isTrue();
        assertThat(saved.json().get("usedThisMonth").asInt()).isZero();
        assertThat(saved.json().get("monthlyLimit").asInt()).isEqualTo(25);
        assertThat(saved.json().toString()).doesNotContain(FakeRecommand.SECRET);
        assertThat(FakeRecommand.WEBHOOKS).hasSize(webhooksBefore + 1);
        assertThat(FakeRecommand.WEBHOOKS.get(webhooksBefore)).contains("https://regnskap.test/api/v1/webhooks/recommand/",
            "\"companyId\":\"c_" + owner.orgNumber() + "\"");

        String token;
        byte[] secretEnc;
        try (var c = ownerConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT credentials_enc, webhook_token FROM company_ehf_connections WHERE company_id = '"
                 + owner.companyId() + "'")) {
            assertThat(rs.next()).isTrue();
            assertThat(new String(rs.getBytes(1), StandardCharsets.ISO_8859_1)).doesNotContain(FakeRecommand.SECRET);
            token = rs.getString(2);
        }
        assertThat(approvedOwner().api().get(URL).json().get("connected").asBoolean()).isFalse();

        // EHF sendes med foretakets egen nøkkel og venter på kvittering
        String customer = customer(api);
        String[] first = sendEhf(owner, customer);
        String sent = FakeRecommand.SENT.get(FakeRecommand.SENT.size() - 1);
        assertThat(sent).startsWith("/api/v1/c_" + owner.orgNumber() + "/send")
            .contains("\"documentType\":\"xml\"", "\"recipient\":\"0192:964948798\"", "Invoice");
        assertThat(api.get("/api/v1/invoices/" + first[0]).json().get("deliveryStatus").asString()).isEqualTo("AWAITING_RECEIPT");
        assertThat(api.get(URL).json().get("usedThisMonth").asInt()).isEqualTo(1);

        // Webhook: ukjent token, feil signatur og riktig signatur
        String secret = webhookSecret(owner);
        byte[] body = ("{\"eventType\":\"document.delivery_status_changed\",\"documentId\":\"" + first[1]
            + "\",\"channel\":\"peppol\",\"status\":\"failed\",\"previousStatus\":\"pending\","
            + "\"failure\":{\"category\":\"recipient_rejected\",\"message\":\"Mottaker avviste dokumentet\"}}").getBytes(StandardCharsets.UTF_8);
        assertThat(webhook("x".repeat(43), body, sign(secret, body))).isEqualTo(404);
        assertThat(webhook(token, body, sign("feil-hemmelighet", body))).isEqualTo(401);
        assertThat(webhook(token, body, null)).isEqualTo(401);
        assertThat(webhook(token, body, sign(secret, body))).isEqualTo(200);
        var failed = api.get("/api/v1/invoices/" + first[0]).json();
        assertThat(failed.get("deliveryStatus").asString()).isEqualTo("NOT_DELIVERED");
        assertThat(failed.get("sending").get("confirmationError").asString()).isEqualTo("Mottaker avviste dokumentet");
        // Eieren får e-post én gang, selv om Recommand sender samme hendelse to ganger
        assertThat(webhook(token, body, sign(secret, body))).isEqualTo(200);
        var notice = mailer.to(owner.account().email()).stream().filter(m -> m.subject().startsWith("EHF")).toList();
        assertThat(notice).hasSize(1);
        assertThat(notice.get(0).subject()).startsWith("EHF ble ikke levert: ");
        assertThat(notice.get(0).text()).contains("Frogn kommune", "Mottaker avviste dokumentet",
            "https://regnskap.test/fakturaer/" + first[0]);

        // Kontrolljobben henter status for sendinger som venter
        String[] second = sendEhf(owner, customer);
        FakeRecommand.STATUS.put(second[1], "delivered");
        assertThat(jobs.run("ehf-confirmations")).isTrue();
        assertThat(api.get("/api/v1/invoices/" + second[0]).json().get("deliveryStatus").asString()).isEqualTo("DELIVERED");
        // «Venter» overskriver aldri en endelig status
        byte[] pending = ("{\"eventType\":\"document.sent\",\"documentId\":\"" + second[1] + "\",\"deliveryStatus\":\"pending\"}")
            .getBytes(StandardCharsets.UTF_8);
        assertThat(webhook(token, pending, sign(secret, pending))).isEqualTo(200);
        assertThat(api.get("/api/v1/invoices/" + second[0]).json().get("deliveryStatus").asString()).isEqualTo("DELIVERED");

        // Månedsgrensen
        assertThat(api.get(URL).json().get("usedThisMonth").asInt()).isEqualTo(2);
        assertThat(api.post(URL + "/limit", Map.of("monthlyLimit", 0)).code()).isEqualTo("INVALID_LIMIT");
        assertThat(api.post(URL + "/limit", Map.of("monthlyLimit", 100)).json().get("monthlyLimit").asInt()).isEqualTo(100);

        assertThat(api.post(URL + "/remove").json().get("connected").asBoolean()).isFalse();
        assertThat(webhook(token, body, sign(secret, body))).isEqualTo(404);
    }

    /** Webhook-hemmeligheten slik den ble sendt til Recommand ved registrering */
    private static String webhookSecret(Owner owner) {
        for (String w : FakeRecommand.WEBHOOKS) {
            if (w.contains("c_" + owner.orgNumber())) {
                var m = java.util.regex.Pattern.compile("\"secret\":\"([^\"]+)\"").matcher(w);
                if (m.find()) {
                    return m.group(1);
                }
            }
        }
        throw new AssertionError("Fant ikke webhook");
    }
}
