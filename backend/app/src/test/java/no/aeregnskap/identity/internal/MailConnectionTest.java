package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import jakarta.activation.DataHandler;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;

import no.aeregnskap.platform.ScheduledJobs;
import no.aeregnskap.platform.outbox.OutboxHandler;
import no.aeregnskap.platform.outbox.OutboxMessage;

/** Foretakets egen e-post: innlogging før lagring, kryptert passord, henting av fakturaer og sending. */
class MailConnectionTest extends BusinessTestSupport {

    static final String URL = "/api/v1/connections/mail";

    @RegisterExtension
    static GreenMailExtension mail = new GreenMailExtension(ServerSetupTest.SMTP_IMAP);

    @Autowired
    List<OutboxHandler> handlers;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    ScheduledJobs jobs;

    private static Map<String, Object> request(String email, String password, String mode, boolean send) {
        Map<String, Object> r = new HashMap<>();
        r.put("provider", "OTHER");
        r.put("email", email);
        r.put("password", password);
        r.put("imapHost", "127.0.0.1");
        r.put("imapPort", mail.getImap().getPort());
        r.put("smtpHost", "127.0.0.1");
        r.put("smtpPort", mail.getSmtp().getPort());
        r.put("tls", false);
        r.put("fetchMode", mode);
        r.put("fetchEnabled", true);
        r.put("sendEnabled", send);
        return r;
    }

    private static void deliver(com.icegreen.greenmail.user.GreenMailUser user, String from, String to, String filename, byte[] content, String type) throws Exception {
        Session session = Session.getInstance(new Properties());
        MimeMessage m = new MimeMessage(session);
        m.setFrom(new InternetAddress(from));
        m.setRecipient(Message.RecipientType.TO, new InternetAddress(to));
        m.setSubject("Faktura", "UTF-8");
        MimeBodyPart body = new MimeBodyPart();
        body.setText("Vedlagt faktura.", "UTF-8");
        MimeBodyPart file = new MimeBodyPart();
        file.setDataHandler(new DataHandler(new ByteArrayDataSource(content, type)));
        file.setFileName(filename);
        file.setDisposition(MimeBodyPart.ATTACHMENT);
        m.setContent(new MimeMultipart(body, file));
        m.saveChanges();
        user.deliver(m);
    }

    static final byte[] PDF = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF".getBytes(StandardCharsets.US_ASCII);

    @Test
    void koblerTilHenterFraKjenteLeverandørerOgSenderFaktura() throws Exception {
        Owner owner = approvedOwner();
        ApiClient api = owner.api();
        String box = "post" + System.nanoTime() + "@foretak.test";
        var user = mail.setUser(box, box, "riktig-app-passord");

        // Feil passord lagres ikke
        var wrong = api.put(URL, request(box, "feil", "KNOWN_SUPPLIERS", false));
        assertThat(wrong.code()).as(String.valueOf(wrong.json())).isEqualTo("MAIL_LOGIN_FAILED");
        assertThat(api.get(URL).json().get("connected").asBoolean()).isFalse();

        var saved = api.put(URL, request(box, "riktig-app-passord", "KNOWN_SUPPLIERS", true));
        assertThat(saved.status()).as(String.valueOf(saved.json())).isEqualTo(200);
        assertThat(saved.json().get("connected").asBoolean()).isTrue();
        assertThat(saved.json().has("password")).isFalse();

        // Passordet står kryptert i databasen
        try (var c = ownerConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT password_enc FROM company_mail_connections WHERE company_id = '" + owner.companyId() + "'")) {
            assertThat(rs.next()).isTrue();
            assertThat(new String(rs.getBytes(1), StandardCharsets.ISO_8859_1)).doesNotContain("riktig-app-passord");
        }

        // Kjent leverandør og en ukjent avsender
        var supplier = api.post("/api/v1/suppliers", Map.of("name", "Kontorrekvisita AS", "email", "faktura@kontor.test"));
        assertThat(supplier.status()).as(String.valueOf(supplier.json())).isEqualTo(201);
        deliver(user, "noreply@kontor.test", box, "faktura-123.pdf", PDF, "application/pdf");
        deliver(user, "ukjent@spam.test", box, "tilbud.pdf", PDF, "application/pdf");

        var fetched = api.post(URL + "/fetch");
        assertThat(fetched.status()).as(String.valueOf(fetched.json())).isEqualTo(200);
        assertThat(fetched.json().get("vouchers").asInt()).isEqualTo(1);
        var vouchers = api.get("/api/v1/vouchers").json();
        assertThat(vouchers.size()).isEqualTo(1);
        assertThat(vouchers.get(0).get("source").asString()).isEqualTo("EMAIL");
        assertThat(vouchers.get(0).get("receivedFrom").asString()).isEqualTo("noreply@kontor.test");
        assertThat(vouchers.get(0).get("status").asString()).isEqualTo("DRAFT");

        // Samme e-post hentes ikke to ganger
        assertThat(api.post(URL + "/fetch").json().get("vouchers").asInt()).isZero();
        assertThat(api.get(URL).json().get("lastOk").asBoolean()).isTrue();

        // Et annet foretak ser ikke tilkoblingen
        assertThat(approvedOwner().api().get(URL).json().get("connected").asBoolean()).isFalse();

        // PDF-fakturaen sendes fra foretakets egen adresse
        String customerEmail = "kunde" + System.nanoTime() + "@kunde.test";
        var customer = api.post("/api/v1/customers", Map.of("kind", "PERSON", "name", "Kari Nordmann", "email", customerEmail,
            "delivery", "EMAIL", "addressLine", "Storgata 2", "postalCode", "0155", "city", "Oslo"));
        var draft = api.post("/api/v1/invoices", Map.of("customerId", customer.json().get("id").asString(),
            "lines", List.of(Map.of("description", "Trening", "quantity", "1", "unitPrice", "500", "vatCode", "3"))));
        String invoice = draft.json().get("id").asString();
        assertThat(api.post("/api/v1/invoices/" + invoice + "/issue").status()).isEqualTo(200);
        OutboxHandler handler = handlers.stream().filter(h -> h.eventType().equals("invoice.issued")).findFirst().orElseThrow();
        transaction.executeWithoutResult(t -> {
            try {
                handler.handle(new OutboxMessage(1, "invoice.issued", invoice, owner.companyId(), "{}", 0));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        var sent = java.util.Arrays.stream(mail.getReceivedMessages())
            .filter(m -> { try { return m.getAllRecipients()[0].toString().equals(customerEmail); } catch (Exception e) { return false; } })
            .toList();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).getFrom()[0].toString()).isEqualTo(box);

        // Koble fra
        assertThat(api.post(URL + "/remove").json().get("connected").asBoolean()).isFalse();
    }

    /** PDF med én tekstlinje per rad, oppdiktede navn og tall */
    private static byte[] pdf(String... lines) throws Exception {
        try (var doc = new org.apache.pdfbox.pdmodel.PDDocument(); var out = new java.io.ByteArrayOutputStream()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            doc.addPage(page);
            try (var cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 11);
                cs.setLeading(16);
                cs.newLineAtOffset(50, 700);
                for (String line : lines) {
                    cs.showText(line);
                    cs.newLine();
                }
                cs.endText();
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] invoice(String supplier, String org, String number) throws Exception {
        return pdf(supplier, "Faktura", "Org.nr: " + org, "Fakturanr: " + number, "Fakturadato: 01.12.2026", "Forfallsdato: 15.12.2026",
            "Kontonummer: 1234.56.78903", "KID: 18", "MVA 25 % 99,80", "Å betale 499,00");
    }

    private tools.jackson.databind.JsonNode byFile(ApiClient api, String filename) throws Exception {
        for (var v : api.get("/api/v1/vouchers").json()) {
            if (v.get("filename").asString().equals(filename)) return v;
        }
        return null;
    }

    @Test
    void leserOgSortererNårE_postenKommer() throws Exception {
        Owner owner = approvedOwner();
        ApiClient api = owner.api();
        String box = "sorter" + System.nanoTime() + "@foretak.test";
        var user = mail.setUser(box, box, "riktig-app-passord");
        assertThat(api.put(URL, request(box, "riktig-app-passord", "ALL", false)).status()).isEqualTo(200);
        var supplier = api.post("/api/v1/suppliers", Map.of("name", "Fjelltele AS", "orgNumber", "999000029")).json().get("id").asString();

        deliver(user, "post@fakturatjeneste.test", box, "dok1.pdf", invoice("Fjelltele AS", "999 000 029", "1001"), "application/pdf");
        deliver(user, "post@fakturatjeneste.test", box, "dok2.pdf", pdf("Generelle vilkår", "Faktura sendes hver måned."), "application/pdf");
        // Purringen gjelder fakturaen over
        deliver(user, "post@fakturatjeneste.test", box, "dok3.pdf", pdf("Purring", "Org.nr: 999000029", "Fakturanr: 1001", "Å betale 534,00"), "application/pdf");
        var fetched = api.post(URL + "/fetch").json();
        assertThat(fetched.get("vouchers").asInt()).as(String.valueOf(fetched)).isEqualTo(2);
        assertThat(fetched.get("result").asString()).contains("2 bilag til gjennomgang", "1 vedlegg lagt i «Andre vedlegg»");

        var invoice = byFile(api, "dok1.pdf");
        assertThat(invoice.get("status").asString()).isEqualTo("DRAFT");
        assertThat(invoice.get("kind").asString()).isEqualTo("INVOICE");
        assertThat(invoice.get("supplierId").asString()).isEqualTo(supplier);
        assertThat(invoice.get("read").get("grossTotal").asString()).isEqualTo("499.00");
        assertThat(invoice.get("read").get("dueDate").asString()).isEqualTo("2026-12-15");
        assertThat(invoice.get("grossTotal").isNull()).as("avlesingen er bare et forslag").isTrue();
        var review = api.get("/api/v1/vouchers/" + invoice.get("id").asString()).json().get("reading");
        assertThat(review.get("fields").get("grossTotal").get("confidence").asString()).isEqualTo("VERIFIED");
        assertThat(review.get("lines").get(0).get("vatRate").asInt()).isEqualTo(25);

        var reminder = byFile(api, "dok3.pdf");
        assertThat(reminder.get("kind").asString()).isEqualTo("REMINDER");
        assertThat(reminder.get("originalId").asString()).isEqualTo(invoice.get("id").asString());

        // Vilkårene ligger for seg, kan ikke bokføres, og kan flyttes til gjennomgang
        var terms = byFile(api, "dok2.pdf");
        String termsUrl = "/api/v1/vouchers/" + terms.get("id").asString();
        assertThat(terms.get("status").asString()).isEqualTo("OTHER");
        assertThat(terms.get("deletesAt").isNull()).isFalse();
        assertThat(api.put(termsUrl, VoucherTest.purchase(supplier, false, 0)).code()).isEqualTo("VOUCHER_SET_ASIDE");
        assertThat(approvedOwner().api().post("/api/v1/vouchers/restore", Map.of("ids", List.of(terms.get("id").asString()))).status()).isEqualTo(404);
        assertThat(api.post("/api/v1/vouchers/restore", Map.of("ids", List.of(terms.get("id").asString()))).json().get(0).get("status").asString()).isEqualTo("DRAFT");
        assertThat(byFile(api, "dok2.pdf").get("notInvoice").asBoolean()).isFalse();
    }

    @Test
    void bareMineLeverandørerKjennerIgjenInnholdetOgLagrerIkkeResten() throws Exception {
        Owner owner = approvedOwner();
        ApiClient api = owner.api();
        String box = "mine" + System.nanoTime() + "@foretak.test";
        var user = mail.setUser(box, box, "riktig-app-passord");
        assertThat(api.put(URL, request(box, "riktig-app-passord", "KNOWN_SUPPLIERS", false)).status()).isEqualTo(200);
        api.post("/api/v1/suppliers", Map.of("name", "Fjelltele AS", "orgNumber", "999000029"));
        // Leverandøren til et annet foretak gir ikke treff her
        approvedOwner().api().post("/api/v1/suppliers", Map.of("name", "Andres AS", "orgNumber", "999000045"));

        deliver(user, "post@fakturatjeneste.test", box, "kjent.pdf", invoice("Fjelltele AS", "999000029", "1"), "application/pdf");
        deliver(user, "post@fakturatjeneste.test", box, "ukjent.pdf", invoice("Andres AS", "999000045", "2"), "application/pdf");
        assertThat(api.post(URL + "/fetch").json().get("vouchers").asInt()).isEqualTo(1);
        assertThat(api.get("/api/v1/vouchers").json().size()).isEqualTo(1);
        assertThat(byFile(api, "kjent.pdf")).isNotNull();
        try (var c = ownerConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT count(*) FROM documents WHERE company_id = '" + owner.companyId() + "'")) {
            rs.next();
            assertThat(rs.getInt(1)).as("ukjente vedlegg lagres ikke").isEqualTo(1);
        }

        // Bytter brukeren til «alle», hentes de som ble hoppet over, men ingen to ganger
        var all = request(box, "riktig-app-passord", "ALL", false);
        all.put("version", api.get(URL).json().get("version").asInt());
        assertThat(api.put(URL, all).status()).isEqualTo(200);
        assertThat(api.post(URL + "/fetch").json().get("vouchers").asInt()).isEqualTo(1);
        assertThat(api.get("/api/v1/vouchers").json().size()).isEqualTo(2);
    }

    @Test
    void enØdelagtE_postStopperIkkeDeNeste() throws Exception {
        ApiClient api = approvedOwner().api();
        String box = "feil" + System.nanoTime() + "@foretak.test";
        var user = mail.setUser(box, box, "riktig-app-passord");
        assertThat(api.put(URL, request(box, "riktig-app-passord", "ALL", false)).status()).isEqualTo(200);
        // Multipart uten skille mellom delene
        String broken = "From: a@b.test\r\nTo: " + box + "\r\nSubject: x\r\nMIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed\r\n\r\nikke en gyldig e-post\r\n";
        user.deliver(new MimeMessage(Session.getInstance(new Properties()), new java.io.ByteArrayInputStream(broken.getBytes(StandardCharsets.US_ASCII))));
        deliver(user, "faktura@leverandor.test", box, "etter.pdf", invoice("Fjelltele AS", "999000029", "3"), "application/pdf");
        // E-postserveren i testen kutter forbindelsen på denne. Etter tre forsøk går vi videre og sier fra.
        assertThat(api.post(URL + "/fetch").json().get("vouchers").asInt()).isZero();
        assertThat(api.get(URL).json().get("lastOk").asBoolean()).isFalse();
        api.post(URL + "/fetch");
        assertThat(api.post(URL + "/fetch").json().get("result").asString()).contains("1 e-post kunne ikke leses");
        var fetched = api.post(URL + "/fetch").json();
        assertThat(fetched.get("vouchers").asInt()).as(String.valueOf(fetched)).isEqualTo(1);
        assertThat(api.post(URL + "/fetch").json().get("result").asString()).isEqualTo("Ingen nye fakturaer");
    }

    @Test
    void andreVedleggSlettesFørstEtter30DagerOgAldriAnnet() throws Exception {
        Owner owner = approvedOwner();
        ApiClient api = owner.api();
        String box = "slett" + System.nanoTime() + "@foretak.test";
        var user = mail.setUser(box, box, "riktig-app-passord");
        assertThat(api.put(URL, request(box, "riktig-app-passord", "ALL", false)).status()).isEqualTo(200);
        deliver(user, "a@b.test", box, "faktura.pdf", invoice("Fjelltele AS", "999000029", "4"), "application/pdf");
        deliver(user, "a@b.test", box, "gammel.pdf", pdf("Generelle vilkår"), "application/pdf");
        deliver(user, "a@b.test", box, "ny.pdf", pdf("Generelle vilkår", "for nye kunder"), "application/pdf");
        api.post(URL + "/fetch");
        assertThat(api.get("/api/v1/vouchers").json().size()).isEqualTo(3);

        try (var c = ownerConnection(); var st = c.createStatement()) {
            // Filen er sperret for endring også for eieren, så testen må skru av sperren for å gjøre den gammel
            st.execute("ALTER TABLE documents DISABLE TRIGGER documents_no_change");
            st.execute("UPDATE documents SET uploaded_at = now() - interval '31 days' WHERE company_id = '" + owner.companyId() + "' AND filename <> 'ny.pdf'");
            st.execute("ALTER TABLE documents ENABLE TRIGGER documents_no_change");
            st.execute("UPDATE vouchers v SET set_aside_at = now() - interval '31 days' FROM documents d WHERE d.id = v.document_id"
                + " AND v.company_id = '" + owner.companyId() + "' AND d.filename = 'gammel.pdf'");
            // Uten slettejobben er bilag sperret, også for tabellenes eier og også når fristen er ute
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> st.execute("DELETE FROM vouchers WHERE company_id = '" + owner.companyId() + "'"))
                .hasMessageContaining("kan ikke slettes");
        }
        jobs.run("other-attachments");
        assertThat(byFile(api, "gammel.pdf")).isNull();
        assertThat(byFile(api, "ny.pdf").get("status").asString()).isEqualTo("OTHER");
        assertThat(byFile(api, "faktura.pdf").get("status").asString()).isEqualTo("DRAFT");
        try (var c = ownerConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT (SELECT count(*) FROM documents WHERE company_id = '" + owner.companyId() + "'),"
                 + " (SELECT count(*) FROM audit_log WHERE company_id = '" + owner.companyId() + "' AND event_type = 'OTHER_ATTACHMENTS_DELETED')")) {
            rs.next();
            assertThat(rs.getInt(1)).isEqualTo(2);
            assertThat(rs.getInt(2)).isEqualTo(1);
        }
    }

    @Test
    void jobbenHenterAvSegSelvBareForForetakMedFunksjonenPå() throws Exception {
        Owner owner = approvedOwner();
        String box = "auto" + System.nanoTime() + "@foretak.test";
        var user = mail.setUser(box, box, "riktig-app-passord");
        assertThat(owner.api().put(URL, request(box, "riktig-app-passord", "ALL", false)).status()).isEqualTo(200);
        deliver(user, "faktura@leverandor.test", box, "faktura.pdf", PDF, "application/pdf");

        try {
            for (String state : List.of("OFF", "SELECTED")) {
                setFlag("epost", state);
                jobs.run("mail-fetch");
                assertThat(owner.api().get("/api/v1/vouchers").json().size()).as(state).isZero();
            }
        } finally {
            setFlag("epost", "ALL");
        }
        jobs.run("mail-fetch");
        assertThat(owner.api().get("/api/v1/vouchers").json().size()).isEqualTo(1);
    }
}
