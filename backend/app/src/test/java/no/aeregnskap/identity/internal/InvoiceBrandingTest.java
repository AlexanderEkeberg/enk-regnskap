package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/** C1 og C2: filer i databasen, og logo og farge på PDF-fakturaen. */
class InvoiceBrandingTest extends BusinessTestSupport {

    static final String SETTINGS = "/api/v1/invoices/settings";
    static final String LOGO = SETTINGS + "/logo";

    static byte[] image(String format, int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(10, 125, 90));
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    static int images(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            int n = 0;
            var res = doc.getPage(0).getResources();
            for (var name : res.getXObjectNames()) {
                if (res.getXObject(name) instanceof PDImageXObject) {
                    n++;
                }
            }
            return n;
        }
    }

    static String text(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    private static String issue(ApiClient api) {
        Map<String, Object> c = new HashMap<>();
        c.put("kind", "PERSON");
        c.put("name", "Kari Nordmann " + UUID.randomUUID().toString().substring(0, 6));
        c.put("email", "kari@example.no");
        c.put("delivery", "EMAIL");
        c.put("addressLine", "Storgata 2");
        c.put("postalCode", "0155");
        c.put("city", "Oslo");
        var customer = api.post("/api/v1/customers", c);
        assertThat(customer.status()).as(String.valueOf(customer.json())).isEqualTo(201);
        var draft = api.post("/api/v1/invoices", Map.of("customerId", customer.json().get("id").asString(),
            "lines", List.of(Map.of("description", "Trening", "quantity", "1", "unitPrice", "500", "vatCode", "3"))));
        assertThat(draft.status()).as(String.valueOf(draft.json())).isEqualTo(201);
        String id = draft.json().get("id").asString();
        var issued = api.post("/api/v1/invoices/" + id + "/issue");
        assertThat(issued.status()).as(String.valueOf(issued.json())).isEqualTo(200);
        return id;
    }

    private static Map<String, Object> settings(ApiClient api, String color) {
        var cur = api.get(SETTINGS).json();
        Map<String, Object> s = new HashMap<>();
        for (String f : List.of("addressLine", "postalCode", "city", "bankAccount", "email", "phone")) {
            s.put(f, cur.get(f).isNull() ? null : cur.get(f).asString());
        }
        s.put("version", cur.get("version").asInt());
        s.put("accentColor", color);
        return s;
    }

    private static byte[] letterhead(PDRectangle size, String name) throws IOException {
        try (var pdf = new PDDocument(); var out = new ByteArrayOutputStream()) {
            var page = new PDPage(size);
            pdf.addPage(page);
            try (var canvas = new PDPageContentStream(pdf, page)) {
                canvas.beginText();
                canvas.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                canvas.newLineAtOffset(50, 800);
                canvas.showText(name);
                canvas.endText();
            }
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private static Map<String, Object> layout(ApiClient api, String template, int top) {
        var settings = settings(api, "#0A7D5A");
        settings.put("layout", Map.of("template", template, "font", "SERIF", "logoRight", true,
            "top", top, "bottom", 24, "left", 17, "right", 17));
        return settings;
    }

    @Test
    void nyttKontonummerOgEksportKreverBekreftelse() throws SQLException {
        Owner owner = approvedOwner();
        ApiClient api = owner.api();
        clock.advance(java.time.Duration.ofMinutes(6));
        // Andre endringer krever ikke bekreftelse
        assertThat(api.put(SETTINGS, settings(api, "#0A7D5A")).status()).isEqualTo(200);
        var changed = settings(api, "#0A7D5A");
        changed.put("bankAccount", "86011117947");
        var refused = api.put(SETTINGS, changed);
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.code()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(api.get(SETTINGS).json().get("bankAccount").asString()).isEqualTo("12345678903");
        for (String export : List.of("journal.csv", "saft.xml")) {
            assertThat(api.get("/api/v1/accounting/" + export).code()).isEqualTo("STEP_UP_REQUIRED");
        }

        assertThat(api.post("/api/v1/security/step-up", Map.of("password", PASSWORD, "code", totp(owner.account().totpSecret()))).status())
            .isEqualTo(204);
        assertThat(api.put(SETTINGS, changed).status()).isEqualTo(200);
        assertThat(api.get(SETTINGS).json().get("bankAccount").asString()).isEqualTo("86011117947");
        assertThat(api.text("/api/v1/accounting/journal.csv")).isNotBlank();
    }

    @Test
    void malerBeholderFakturafelteneOgBrevarketFrysesVedUtstedelse() throws Exception {
        var api = approvedOwner().api();
        var other = approvedOwner().api();
        String endpoint = SETTINGS + "/letterhead";
        String preview = SETTINGS + "/preview";
        assertThat(api.put(SETTINGS, layout(api, "LETTERHEAD", 48)).code()).isEqualTo("LETTERHEAD_MISSING");
        assertThat(api.put(SETTINGS, layout(api, "CLASSIC", 0)).code()).isEqualTo("INVALID_INVOICE_LAYOUT");

        for (String template : List.of("CLASSIC", "MODERN", "COMPACT")) {
            assertThat(api.put(SETTINGS, layout(api, template, 48)).status()).isEqualTo(200);
            assertThat(text(api.bytes(preview))).contains("EKS-001", "Fakturadato", "Leveringsdato",
                "Forfallsdato", "Org.nr.", "Eksempelkunde AS", "1 250,00", "Å BETALE");
        }

        assertThat(api.upload(endpoint, "feil.pdf", "application/pdf", letterhead(PDRectangle.LETTER, "USA")).code())
            .isEqualTo("INVALID_LETTERHEAD");
        var uploaded = api.upload(endpoint, "gammelt.pdf", "application/pdf", letterhead(PDRectangle.A4, "STUDIO GAMMEL"));
        assertThat(uploaded.status()).isEqualTo(200);
        assertThat(uploaded.json().get("letterheadFilename").asString()).isEqualTo("gammelt.pdf");
        assertThat(other.get(SETTINGS).json().get("letterheadFilename").isNull()).isTrue();
        assertThat(api.put(SETTINGS, layout(api, "LETTERHEAD", 48)).status()).isEqualTo(200);
        assertThat(text(api.bytes(preview))).contains("STUDIO GAMMEL", "Eksempelkunde AS", "Å BETALE");

        var issued = "/api/v1/invoices/" + issue(api) + "/pdf";
        assertThat(api.upload(endpoint, "nytt.pdf", "application/pdf", letterhead(PDRectangle.A4, "STUDIO NY")).status())
            .isEqualTo(200);
        assertThat(text(api.bytes(preview))).contains("STUDIO NY").doesNotContain("STUDIO GAMMEL");
        assertThat(text(api.bytes(issued))).contains("STUDIO GAMMEL", "Å BETALE").doesNotContain("STUDIO NY");
        assertThat(api.post(endpoint + "/remove").status()).isEqualTo(200);
        assertThat(text(api.bytes(preview))).doesNotContain("STUDIO NY");
        assertThat(text(api.bytes(issued))).contains("STUDIO GAMMEL");
    }

    @Test
    void logoLagresSomPngOgFeilFilerAvvises() throws Exception {
        ApiClient api = approvedOwner().api();
        assertThat(api.get(LOGO).status()).isEqualTo(404);

        var up = api.upload(LOGO, "logo.jpg", "image/jpeg", image("jpg", 1600, 400));
        assertThat(up.status()).as(String.valueOf(up.json())).isEqualTo(200);
        assertThat(up.json().get("hasLogo").asBoolean()).isTrue();
        byte[] png = api.bytes(LOGO);
        BufferedImage stored = ImageIO.read(new java.io.ByteArrayInputStream(png));
        assertThat(png[1]).isEqualTo((byte) 'P');
        assertThat(stored.getWidth()).isEqualTo(800);
        assertThat(stored.getHeight()).isEqualTo(200);

        // Typen avgjøres av innholdet, ikke filnavnet eller nettleseren
        assertThat(api.upload(LOGO, "logo.png", "image/png", "%PDF-1.7 ikke et bilde".getBytes()).code()).isEqualTo("FILE_TYPE");
        assertThat(api.upload(LOGO, "logo.png", "image/png", "<svg></svg>".getBytes()).code()).isEqualTo("FILE_TYPE");
        byte[] broken = image("png", 100, 100);
        byte[] cut = java.util.Arrays.copyOf(broken, 40);
        assertThat(api.upload(LOGO, "logo.png", "image/png", cut).code()).isEqualTo("LOGO_UNREADABLE");
        assertThat(api.upload(LOGO, "logo.png", "image/png", image("png", 5000, 50)).code()).isEqualTo("LOGO_SIZE");
        assertThat(api.upload(LOGO, "logo.png", "image/png", new byte[3 * 1024 * 1024]).code()).isEqualTo("FILE_TOO_LARGE");
        assertThat(api.upload(LOGO, "logo.png", "image/png", new byte[0]).code()).isEqualTo("FILE_EMPTY");

        var removed = api.post(LOGO + "/remove");
        assertThat(removed.json().get("hasLogo").asBoolean()).isFalse();
        assertThat(api.get(LOGO).status()).isEqualTo(404);
    }

    @Test
    void logoKreverFakturaoppsettOgInnlogging() throws Exception {
        ApiClient api = approvedOwnerWithoutInvoiceSetup().api();
        assertThat(api.upload(LOGO, "logo.png", "image/png", image("png", 200, 100)).code()).isEqualTo("INVOICE_SETTINGS_MISSING");
        ApiClient anonymous = new ApiClient(mvc);
        assertThat(anonymous.upload(LOGO, "logo.png", "image/png", image("png", 200, 100)).status()).isIn(401, 403);
        assertThat(anonymous.get(LOGO).status()).isIn(401, 403);
        assertThat(anonymous.get(SETTINGS + "/preview").status()).isIn(401, 403);
    }

    @Test
    void fargeValideresOgLagresMedStoreBokstaver() throws Exception {
        ApiClient api = approvedOwner().api();
        assertThat(api.put(SETTINGS, settings(api, "red")).code()).isEqualTo("INVALID_COLOR");
        assertThat(api.put(SETTINGS, settings(api, "#12345")).code()).isEqualTo("INVALID_COLOR");
        var saved = api.put(SETTINGS, settings(api, "#0a7d5a"));
        assertThat(saved.status()).as(String.valueOf(saved.json())).isEqualTo(200);
        assertThat(saved.json().get("accentColor").asString()).isEqualTo("#0A7D5A");
        var cleared = api.put(SETTINGS, settings(api, ""));
        assertThat(cleared.json().get("accentColor").isNull()).isTrue();
    }

    @Test
    void utstedtFakturaBeholderLogoOgFarge() throws Exception {
        ApiClient api = approvedOwner().api();
        assertThat(api.put(SETTINGS, settings(api, "#0A7D5A")).status()).isEqualTo(200);
        assertThat(api.upload(LOGO, "logo.png", "image/png", image("png", 300, 100)).status()).isEqualTo(200);

        byte[] preview = api.bytes(SETTINGS + "/preview");
        assertThat(images(preview)).isEqualTo(1);
        assertThat(text(preview)).contains("EKS-001", "eksempelfaktura");

        String withLogo = issue(api);
        assertThat(images(api.bytes("/api/v1/invoices/" + withLogo + "/pdf"))).isEqualTo(1);

        // Ny farge og logoen fjernet: den utstedte fakturaen ser lik ut, den neste får det nye utseendet
        assertThat(api.put(SETTINGS, settings(api, "#B91C1C")).status()).isEqualTo(200);
        api.post(LOGO + "/remove");
        assertThat(images(api.bytes("/api/v1/invoices/" + withLogo + "/pdf"))).isEqualTo(1);
        String without = issue(api);
        byte[] plain = api.bytes("/api/v1/invoices/" + without + "/pdf");
        assertThat(images(plain)).isZero();
        assertThat(text(plain)).contains("FAKTURA");
        try (var c = ownerConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT id, seller_accent_color, seller_logo_document_id IS NOT NULL FROM invoices"
                 + " WHERE id IN ('" + withLogo + "', '" + without + "')")) {
            Map<String, String> colors = new HashMap<>();
            Map<String, Boolean> logos = new HashMap<>();
            while (rs.next()) {
                colors.put(rs.getString(1), rs.getString(2));
                logos.put(rs.getString(1), rs.getBoolean(3));
            }
            assertThat(colors).containsEntry(withLogo, "#0A7D5A").containsEntry(without, "#B91C1C");
            assertThat(logos).containsEntry(withLogo, true).containsEntry(without, false);
        }
    }

    @Test
    void filerErAdskiltMellomForetakOgKanIkkeEndres() throws Exception {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        assertThat(a.api().upload(LOGO, "logo.png", "image/png", image("png", 200, 100)).status()).isEqualTo(200);
        assertThat(b.api().get(LOGO).status()).isEqualTo(404);

        UUID docA;
        try (var c = ownerConnection(); var st = c.createStatement();
             var rs = st.executeQuery("SELECT id FROM documents WHERE company_id = '" + a.companyId() + "'")) {
            assertThat(rs.next()).isTrue();
            docA = rs.getObject(1, UUID.class);
        }
        try (var c = ownerConnection(); var st = c.createStatement()) {
            // B kan ikke peke på As logo, selv ikke direkte i databasen
            assertThatThrownBy(() -> st.execute("UPDATE company_invoice_settings SET logo_document_id = '" + docA
                + "' WHERE company_id = '" + b.companyId() + "'")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> st.execute("UPDATE documents SET filename = 'x' WHERE id = '" + docA + "'"))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> st.execute("DELETE FROM documents WHERE id = '" + docA + "'"))
                .isInstanceOf(SQLException.class);
        }
        // Som appens databasebruker ser B ingen av As filer (RLS)
        try (var c = appConnection(); var st = c.createStatement()) {
            st.execute("SELECT set_config('app.company_id', '" + b.companyId() + "', false)");
            try (var rs = st.executeQuery("SELECT count(*) FROM documents")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
            st.execute("SELECT set_config('app.company_id', '" + a.companyId() + "', false)");
            try (var rs = st.executeQuery("SELECT count(*) FROM documents")) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(1);
            }
        }
    }
}
