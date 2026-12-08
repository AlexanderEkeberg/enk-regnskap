package no.aeregnskap.purchases;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

/** Oppsett slik fakturaer faktisk ser ut: kolonner, tabeller og betalingsslipp. Alle navn og tall er oppdiktet. */
class VoucherLayoutTest {

    private final VoucherReader reader = new VoucherReader(new VoucherOcr(false));

    /** Ledetekst og verdi i to kolonner, med kjøperen til venstre */
    @Test
    void leserToKolonner() throws Exception {
        var r = read("a.pdf", """
            40  60 Fjelltele AS
            400 60 FAKTURA
            40 100 Testkjøper ENK
            320 100 Fakturanr.
            450 100 1004213
            40 115 Storgata 1
            320 115 Fakturadato
            450 115 05.12.2026
            40 130 0155 Oslo
            320 130 Forfallsdato
            450 130 19.12.2026
            320 145 Kundenr.
            450 145 77012
            320 160 KID
            450 160 0010042135
            320 175 Kontonummer
            450 175 1234.56.78903
            40 250 Beskrivelse
            300 250 Antall
            360 250 MVA
            450 250 Beløp
            40 270 Mobilabonnement
            300 270 1
            360 270 25 %
            450 270 399,20
            320 330 Sum eks. mva
            450 330 399,20
            320 345 MVA 25 %
            450 345 99,80
            320 365 Å betale NOK
            450 365 499,00
            40 780 Fjelltele AS  Org.nr. NO 999 000 029 MVA
            """);
        assertThat(r.kind()).isEqualTo(VoucherKind.INVOICE);
        values(r, "999000029", "1004213", "2026-12-05", "2026-12-19", "12345678903", "0010042135", "499.00");
        assertThat(r.value("supplierName")).isEqualTo("Fjelltele AS");
        assertThat(r.fields().get("grossTotal").confidence()).isEqualTo("VERIFIED");
        assertThat(r.fields().get("kid").confidence()).isEqualTo("VERIFIED");
        assertThat(r.fields().get("bankAccount").confidence()).as("et kontonummer må brukeren se på").isEqualTo("CHECK");
        rows(r, "25:399.20:99.80");
    }

    /** Overskriftene på én rad og verdiene på raden under, og MVA i tabell */
    @Test
    void leserVerdierUnderOverskriftene() throws Exception {
        var r = read("b.pdf", """
            40  60 Papirhuset Norge AS
            40  90 Faktura
            40 130 Fakturanummer
            160 130 Fakturadato
            280 130 Forfall
            400 130 Vår referanse
            40 144 F-2026-118
            160 144 1. desember 2026
            280 144 15. desember 2026
            400 144 Kari
            40 300 MVA-sats
            160 300 Grunnlag
            280 300 MVA
            400 300 Sum
            40 314 25 %
            160 314 1 000,00
            280 314 250,00
            400 314 1 250,00
            40 328 15 %
            160 328 200,00
            280 328 30,00
            400 328 230,00
            280 360 Totalt inkl. mva
            400 360 1 480,00
            40 760 Organisasjonsnr.
            160 760 Kontonr.
            280 760 KID-nummer
            40 774 999 000 029 MVA
            160 774 1234 56 78903
            280 774 18
            """);
        assertThat(r.kind()).isEqualTo(VoucherKind.INVOICE);
        values(r, "999000029", "F-2026-118", "2026-12-01", "2026-12-15", "12345678903", "18", "1480.00");
        rows(r, "25:1000.00:250.00", "15:200.00:30.00");
    }

    /** Ett beløp fritatt for MVA sammen med ett med 25 % */
    @Test
    void leserFakturaMedOgUtenMva() throws Exception {
        var r = read("c.pdf", """
            40  60 Kontorutleie AS
            40  90 Faktura 5512
            40 120 Fakturadato: 01.12.26
            40 134 Forfallsdato: 15.12.26
            40 148 Org.nr: 999000029
            40 200 Husleie
            300 200 0 %
            400 200 5 000,00
            40 214 Strøm
            300 214 25 %
            400 214 800,00
            480 214 200,00
            300 260 Å betale
            400 260 6 000,00
            """);
        values(r, "999000029", "5512", "2026-12-01", "2026-12-15", null, null, "6000.00");
        rows(r, "25:800.00:200.00", "0:5000.00:0.00");
    }

    @Test
    void foreslaarIkkeMvaNarRegnestykketIkkeGaarOpp() throws Exception {
        String invoice = """
            40  60 Eksempel AS
            40  90 Faktura
            40 120 Fakturanr: 77
            40 134 Org.nr: 999000029
            300 200 MVA 25 %%
            400 200 %s
            300 214 Å betale
            400 214 1 250,00
            """;
        rows(read("d.pdf", invoice.formatted("250,00")), "25:1000.00:250.00");
        var wrong = read("d.pdf", invoice.formatted("200,00"));
        assertThat(wrong.lines()).isEmpty();
        assertThat(wrong.fields().get("grossTotal").confidence()).isEqualTo("CHECK");
        // Svensk faktura: samme ord, samme sats og «kr», men uten norsk org.nr.
        var swedish = read("d.pdf", invoice.formatted("250,00").replace("40 134 Org.nr: 999000029", "40 134 Org.nr: 556677-8899"));
        assertThat(swedish.lines()).isEmpty();
        assertThat(swedish.fields().get("grossTotal").confidence()).isNotEqualTo("VERIFIED");
    }

    @Test
    void leserFakturaIUtenlandskValuta() throws Exception {
        String invoice = """
            40  60 Cloudpad Inc.
            400 60 Invoice
            40 120 Invoice number
            200 120 INV-2044
            40 134 Invoice date
            200 134 %s
            40 148 Due date
            200 148 %s
            300 300 Subtotal
            420 300 1,200.00
            300 314 VAT 0%%
            420 314 0.00
            300 330 %s
            420 330 %s
            """;
        var us = read("a.pdf", invoice.formatted("12/01/2026", "12/15/2026", "Amount due (USD)", "1,200.00"));
        assertThat(us.kind()).isEqualTo(VoucherKind.INVOICE);
        foreign(us, "USD", "1200.00");
        // 15 kan ikke være en måned, så datoene er amerikanske
        assertThat(us.value("invoiceDate")).isEqualTo("2026-12-01");
        assertThat(us.value("dueDate")).isEqualTo("2026-12-15");

        var unclear = read("a.pdf", invoice.formatted("12/01/2026", "12/02/2026", "Total", "€1,200.00"));
        foreign(unclear, "EUR", "1200.00");
        assertThat(unclear.value("invoiceDate")).as("kan være 1. desember eller 12. januar").isNull();
        foreign(read("a.pdf", invoice.formatted("2026-12-01", "2026-12-15", "Total", "$1,200.00 USD")), "USD", "1200.00");

        // To ulike totaler: ingen av dem foreslås
        var two = read("a.pdf", invoice.formatted("2026-12-01", "2026-12-15", "Total", "$1,200.00") + "300 350 Amount due\n420 350 $900.00\n");
        assertThat(two.value("foreignTotal")).isNull();
        assertThat(two.value("grossTotal")).isNull();
    }

    @Test
    void svenskeKronerBlirIkkeNorske() throws Exception {
        String invoice = """
            40  60 Kontorsbolaget AB
            400 60 Faktura
            40 120 Fakturanr: 77
            300 300 Moms 25 %%
            420 300 250,00
            300 314 Totalt
            420 314 1 250,00 %s
            """;
        var kr = read("a.pdf", invoice.formatted("kr"));
        assertThat(kr.value("grossTotal")).isNull();
        assertThat(kr.warnings()).anyMatch(w -> w.contains("svenske eller danske"));
        foreign(read("a.pdf", invoice.formatted("SEK")), "SEK", "1250.00");
    }

    @Test
    void sierFraNaarSelgerenBrukerVoec() throws Exception {
        var voec = read("a.pdf", """
            40  60 Musikktjenesten AB
            400 60 Kvittering
            40 120 VOEC 2021234
            300 300 MVA 25 %
            420 300 25,80
            300 314 Totalt
            420 314 129,00 NOK
            """);
        assertThat(voec.warnings()).anyMatch(w -> w.contains("VOEC"));
        assertThat(voec.lines()).as("MVA-en foreslås ikke som fradrag").isEmpty();
    }

    private static void foreign(VoucherSuggestion r, String currency, String amount) {
        assertThat(r.value("currency")).isEqualTo(currency);
        assertThat(r.value("foreignTotal")).isEqualTo(amount);
        assertThat(r.fields().get("foreignTotal").confidence()).isEqualTo("CHECK");
        assertThat(r.value("grossTotal")).as("kronebeløpet leses aldri fra et valutabeløp").isNull();
        assertThat(r.lines()).isEmpty();
    }

    @Test
    void toUlikeSvarGirTomtFelt() throws Exception {
        var r = read("e.pdf", """
            40  60 Eksempel AS
            40  90 Faktura
            40 120 Forfallsdato
            200 120 15.12.2026
            40 400 Betalingsfrist
            200 400 20.12.2026
            40 420 Kontonummer
            200 420 1234.56.78903
            40 434 Kontonummer
            200 434 8601.11.17947
            """);
        assertThat(r.value("bankAccount")).isNull();
        assertThat(r.fields().get("bankAccount").confidence()).isEqualTo("UNCERTAIN");
        assertThat(r.value("dueDate")).isNull();
    }

    @Test
    void velgerKjentLeverandorNarDetStaarFlereOrgNr() throws Exception {
        String doc = """
            40 60 Faktura
            40 80 Org.nr: 999000029
            40 94 Faktureringstjeneste Org.nr: 999000045
            """;
        assertThat(read("f.pdf", doc).value("supplierOrg")).isNull();
        var known = reader.read("application/pdf", "f.pdf", pdf(doc),
            new VoucherReader.Settings(new TextVoucherReader.Buyer("999000053", "Testkjøper ENK", Set.of("999000029")), false, true), Duration.ofSeconds(5));
        assertThat(known.value("supplierOrg")).isEqualTo("999000029");
    }

    @Test
    void sortererVedlegg() throws Exception {
        assertThat(kind("Vilkar.pdf", """
            40 60 Generelle vilkår
            40 90 Faktura sendes månedlig med 14 dagers forfall. Ved forsinket betaling påløper renter og purregebyr.
            40 110 Kunden kan kreve kreditnota ved feil på fakturaen.
            """)).isEqualTo(VoucherKind.OTHER);
        assertThat(kind("dokument.pdf", "40 60 Hei, takk for hyggelig møte i går.")).isEqualTo(VoucherKind.OTHER);
        assertThat(kind("tilbud.pdf", """
            40 60 Tilbud
            40 80 Org.nr: 999000029
            40 100 Totalt 12 500,00
            """)).isEqualTo(VoucherKind.OTHER);
        // Et beløp uten andre tegn: brukeren skal se det
        assertThat(kind("brev.pdf", """
            40 60 Forsikring for 2027
            40 80 Årspremien er 3 400,00 kroner
            """)).isEqualTo(VoucherKind.UNSURE);
        // Ordrebekreftelse med betalingsopplysninger kan være det eneste bilaget
        assertThat(kind("ordre.pdf", """
            40 60 Ordrebekreftelse
            40 80 Fakturanr: 991
            40 94 KID: 18
            40 108 Totalt 500,00
            """)).isEqualTo(VoucherKind.UNSURE);
        assertThat(kind("k.pdf", """
            40 60 Kvittering
            40 80 Kvitteringsnummer: 2231
            40 94 Org.nr: 999000029
            40 108 Totalt 89,00
            """)).isEqualTo(VoucherKind.RECEIPT);
    }

    @Test
    void kjennerIgjenPurringOgKreditnota() throws Exception {
        String rest = """

            40 80 Fakturanr: 991
            40 94 Org.nr: 999000029
            40 108 Å betale 500,00
            40 400 Ved for sen betaling sendes purring med purregebyr.
            """;
        assertThat(kind("x.pdf", "40 60 Faktura" + rest)).isEqualTo(VoucherKind.INVOICE);
        assertThat(kind("x.pdf", "40 60 Eksempel AS\n400 60 PURRING" + rest)).isEqualTo(VoucherKind.REMINDER);
        assertThat(kind("x.pdf", "40 60 Inkassovarsel" + rest)).isEqualTo(VoucherKind.REMINDER);
        assertThat(kind("x.pdf", "40 60 Eksempel AS\n400 60 Kreditnota" + rest)).isEqualTo(VoucherKind.CREDIT_NOTE);
    }

    @Test
    void ehfKreditnotaOgAnnenXml() {
        var credit = reader.read("application/xml", "k.xml", """
            <?xml version="1.0"?><CreditNote xmlns="urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2"
              xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2"><cbc:ID>K-1</cbc:ID></CreditNote>
            """.strip().getBytes(StandardCharsets.UTF_8), settings(), Duration.ofSeconds(5));
        assertThat(credit.kind()).isEqualTo(VoucherKind.CREDIT_NOTE);
        assertThat(credit.value("invoiceNumber")).isEqualTo("K-1");
        assertThat(reader.read("application/xml", "x.xml", "<?xml version=\"1.0\"?><settings/>".getBytes(StandardCharsets.UTF_8),
            settings(), Duration.ofSeconds(5)).kind()).isEqualTo(VoucherKind.OTHER);
    }

    /** En fil laget for å lure eller bremse avlesingen skal bare gi et dårlig forslag, raskt */
    @Test
    void fiendtligTekstErBareData() throws Exception {
        var r = read("x.pdf", """
            40 60 Faktura
            40 80 Fakturanr: 1';DROP-TABLE
            40 94 <script>alert(1)</script> AS
            40 108 Å betale 99999999999999999999,00
            """);
        assertThat(r.value("invoiceNumber")).isNull();
        assertThat(r.value("grossTotal")).isNull();

        var many = new StringBuilder();
        for (int i = 0; i < 3_000; i++) many.append("25 % mva ").append(i + 1).append(",00 ").append(i * 4).append(",00 totalt 1 000,00\n");
        long start = System.nanoTime();
        TextVoucherReader.read(PageText.fromPlain("Org.nr 999000029\nÅ betale 1 000,00\n" + many.substring(0, 95_000)), "PDF", settings().buyer());
        TextVoucherReader.read(PageText.fromPlain("A".repeat(90_000)), "PDF", settings().buyer());
        TextVoucherReader.read(PageText.fromPlain("A a ".repeat(22_000)), "PDF", settings().buyer());
        TextVoucherReader.read(PageText.fromPlain("1 111 ".repeat(15_000)), "PDF", settings().buyer());
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    private static void values(VoucherSuggestion r, String org, String number, String date, String due, String account, String kid, String total) {
        assertThat(new String[] {r.value("supplierOrg"), r.value("invoiceNumber"), r.value("invoiceDate"), r.value("dueDate"),
            r.value("bankAccount"), r.value("kid"), r.value("grossTotal")}).containsExactly(org, number, date, due, account, kid, total);
    }

    /** «sats:grunnlag:MVA» for hver linje */
    private static void rows(VoucherSuggestion r, String... expected) {
        assertThat(r.lines()).extracting(l -> l.vatRate() + ":" + l.net().toPlainString() + ":" + l.vatAmount().toPlainString()).containsExactly(expected);
        var total = r.lines().stream().map(VoucherSuggestion.Row::gross).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).isEqualByComparingTo(r.value("grossTotal"));
    }

    private static VoucherReader.Settings settings() {
        return new VoucherReader.Settings(new TextVoucherReader.Buyer("999000053", "Testkjøper ENK", Set.of()), false, true);
    }

    private VoucherKind kind(String name, String cells) throws IOException {
        return read(name, cells).kind();
    }

    private VoucherSuggestion read(String name, String cells) throws IOException {
        return reader.read("application/pdf", name, pdf(cells), settings(), Duration.ofSeconds(5));
    }

    /** Hver linje er «x y tekst», med y regnet fra toppen av en A4-side */
    static byte[] pdf(String cells) throws IOException {
        try (var file = new PDDocument(); var out = new ByteArrayOutputStream()) {
            var page = new PDPage(PDRectangle.A4);
            file.addPage(page);
            try (var stream = new PDPageContentStream(file, page)) {
                for (String cell : cells.strip().lines().toList()) {
                    String[] p = cell.strip().split(" +", 3);
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                    stream.newLineAtOffset(Integer.parseInt(p[0]), 842 - Integer.parseInt(p[1]));
                    stream.showText(p[2]);
                    stream.endText();
                }
            }
            file.save(out);
            return out.toByteArray();
        }
    }
}
