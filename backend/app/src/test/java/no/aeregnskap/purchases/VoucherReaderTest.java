package no.aeregnskap.purchases;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

class VoucherReaderTest {
    private final VoucherReader reader = new VoucherReader(new VoucherOcr(false));

    private VoucherSuggestion read(byte[] pdf, String buyerOrg) {
        return reader.read("application/pdf", "dokument.pdf", pdf, new VoucherReader.Settings(buyer(buyerOrg), false, true), Duration.ofSeconds(5));
    }

    private static TextVoucherReader.Buyer buyer(String org) {
        return new TextVoucherReader.Buyer(org, "Testkjøper ENK", Set.of());
    }

    private static VoucherSuggestion text(String text, String buyerOrg) {
        return TextVoucherReader.read(PageText.fromPlain(text), "PDF", buyer(buyerOrg));
    }

    @Test
    void leserTiUlikePdfOppsettOgHolderTilbakeUsikreFelt() throws Exception {
        var layouts = List.of(
            List.of("Selger: Eksempel ENK", "Org.nr.: 999 000 029", "Fakturanr. A-12", "Fakturadato 4.12.2026",
                "Forfallsdato 18.12.2026", "Kontonummer 1234.56.78903", "KID 18", "Å betale 1 250,00"),
            List.of("Fakturanummer: A-12", "Invoice date 2026-12-04", "Due date 2026-12-18", "Totalbeløp NOK 1250.00"),
            List.of("Leverandør Eksempel ENK", "Bilagsnummer A-12", "Bilagsdato 04/12/2026", "Sum inkl MVA 1.250,00 kr"),
            List.of("Invoice number # A-12", "Invoice date 04-12-2026", "Amount due NOK 1,250.00"),
            List.of("Total inkl. mva 1 250,00 NOK", "Kontonr. 12345678903", "Fakturadato 4.12.2026", "Faktura nr: A-12"),
            List.of("Fakturanr A-12", "Utstedt 4.12.2026", "Betalingsfrist 18.12.2026", "Totalt inkl mva 1250,00"),
            List.of("Fakturanr A-12", "Fakturadato 04.12.2026", "Totalbeløp 1250,00", "Totalbeløp 1200,00"),
            List.of("Fakturanummer A-12", "Fakturadato 31.02.2026", "Totalbeløp 1250,00", "Kontonr 12345678909"),
            List.of("Fakturanummer A-12", "Fakturadato 04.12.2026", "Amount due 1250.00 EUR"),
            List.of("Fakturanummer A-12", "Fakturadato 04.12.2026", "Nettobeløp 1000,00", "MVA 250,00"));
        for (int i = 0; i < layouts.size(); i++) {
            var result = read(pdf(layouts.get(i), i), "999000053");
            assertThat(result.fields().get("invoiceNumber").value()).as("Fakturanummer, oppsett %d", i + 1).isEqualTo("A-12");
            var amount = result.fields().get("grossTotal");
            if (i < 6 || i == 7) {
                assertThat(amount.value()).as("Totalbeløp, oppsett %d", i + 1).isEqualTo("1250.00");
                assertThat(amount.confidence()).isEqualTo("CHECK");
            } else {
                assertThat(amount.value()).as("Usikkert totalbeløp, oppsett %d", i + 1).isNull();
            }
            assertThat(result.fields().get("invoiceDate").value()).isEqualTo(i == 7 ? null : "2026-12-04");
            assertThat(result.lines()).isEmpty();
        }
        var first = read(pdf(layouts.getFirst(), 0), null);
        assertThat(first.fields().get("supplierOrg").value()).isEqualTo("999000029");
        assertThat(first.fields().get("bankAccount").value()).isEqualTo("12345678903");
        assertThat(first.fields().get("kid").value()).isEqualTo("18");
    }

    @Test
    void leserEngelskeOgUtenlandskeFakturaerOgKvitteringer() {
        // Stripe-lignende faktura på engelsk i dollar
        var english = text(String.join("\n",
            "Invoice", "Invoice number ABCD1234-0015", "Date of issue November 14, 2026", "Date due November 14, 2026",
            "Eksempel Cloud Corporation @eksempel Bill to", "548 Market St kunde@example.no", "PMB 1 NO VAT 999000053MVA",
            "Subtotal $16.81", "Total $16.81", "Amount due $16.81 USD"), "999000053");
        assertThat(english.fields().get("supplierName").value()).isEqualTo("Eksempel Cloud Corporation");
        assertThat(english.fields().get("supplierOrg").value()).as("kjøperens eget org.nr. er ikke leverandøren").isNull();
        assertThat(english.fields().get("invoiceNumber").value()).isEqualTo("ABCD1234-0015");
        assertThat(english.fields().get("invoiceDate").value()).isEqualTo("2026-11-14");
        assertThat(english.fields().get("dueDate").value()).isEqualTo("2026-11-14");
        assertThat(english.fields().get("grossTotal").value()).isNull();
        assertThat(english.warnings()).anyMatch(w -> w.contains("16,81 USD")).anyMatch(w -> w.contains("snudd avregning"));

        // Norsk Stripe-kvittering: fakturanummeret vinner over kvitteringsnummeret, betalingsdato blir bilagsdato
        var receipt = text(String.join("\n",
            "Kvittering", "Fakturanummer XY12-345", "Kvitteringsnummer 2874-4819", "Betalingsdato 1. desember 2026",
            "EKSEMPEL SOFTWARE, S.L. @eksempel Send faktura til", "Totalt 18,00 USD", "Betalt beløp 18,00 USD"), null);
        assertThat(receipt.fields().get("invoiceNumber").value()).isEqualTo("XY12-345");
        assertThat(receipt.fields().get("invoiceDate").value()).isEqualTo("2026-12-01");
        assertThat(receipt.fields().get("supplierName").value()).isEqualTo("EKSEMPEL SOFTWARE, S.L.");
        assertThat(receipt.warnings()).anyMatch(w -> w.contains("18,00 USD"));

        // Norsk nettbutikk: «Faktura:», «Betalings forfall», org.nr. med MVA rett etter, «Å betale NOK.»
        var shop = text(String.join("\n",
            "Nettbutikken.no", "Faktura: 1181964", "Fakturadato: 2026-11-11", "Kunde 999000053",
            "Total produkter (inkl. mva.) 262,00 kr", "Total mva. 62,20 kr", "Å betale NOK. 311,00 kr",
            "Betalings forfall: 2026-11-25", "Kontonummer 1234.56.78903",
            "Nettbutikken Organisasjonsnr: 999000029MVA", "Organisasjonsnummer NO 999 000 029 MVA ."), "999000053");
        assertThat(shop.fields().get("invoiceNumber").value()).isEqualTo("1181964");
        assertThat(shop.fields().get("dueDate").value()).isEqualTo("2026-11-25");
        assertThat(shop.fields().get("supplierOrg").value()).isEqualTo("999000029");
        assertThat(shop.fields().get("grossTotal").value()).isEqualTo("311.00");
        // 62,20 er 25 % MVA av 311,00, så summen kontrollerer seg selv
        assertThat(shop.fields().get("grossTotal").confidence()).isEqualTo("VERIFIED");
        assertThat(shop.lines()).singleElement().satisfies(l -> {
            assertThat(l.vatRate()).isEqualTo(25);
            assertThat(l.vatAmount()).isEqualByComparingTo("62.20");
        });
    }

    @Test
    void ehfLeserStrukturerteFelterOgSkillerBruttoFraRestbelop() {
        var result = EhfVoucherReader.read(ehf("125.00", "125.00", "0.00"), "999000053");
        assertThat(result.fields().get("supplierOrg").value()).isEqualTo("999000029");
        assertThat(result.fields().get("grossTotal").value()).isEqualTo("125.00");
        assertThat(result.fields().get("grossTotal").confidence()).isEqualTo("STRUCTURED");
        assertThat(result.lines()).hasSize(1);
        assertThat(result.lines().getFirst().vatAmount()).isEqualByComparingTo("25.00");
        assertThat(result.warnings()).isEmpty();

        var advance = EhfVoucherReader.read(ehf("125.00", "25.00", "100.00"), "999000053");
        assertThat(advance.fields().get("grossTotal").value()).isEqualTo("125.00");
        assertThat(advance.warnings()).anyMatch(w -> w.contains("avviker"));
        assertThat(EhfVoucherReader.read(ehf("199.00", "199.00", "0.00"), "999000053").fields())
            .doesNotContainKey("grossTotal");
        assertThat(EhfVoucherReader.read(ehf("125.00", "125.00", "0.00"), "999000045").fields()).isEmpty();
    }

    @Test
    void avviserDokumenttypeOgBeholderManuellGjennomgangForTomPdf() throws Exception {
        var dtd = """
            <?xml version="1.0"?>
            <!DOCTYPE Invoice [<!ENTITY example "syntetisk tekst">]>
            <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2">&example;</Invoice>
            """;
        assertThat(EhfVoucherReader.read(dtd.getBytes(StandardCharsets.UTF_8), null).fields()).isEmpty();
        assertThat(read(pdf(List.of(), 0), null).warnings()).anyMatch(w -> w.contains("ingen lesbar"));
        assertThat(read(new byte[] {1, 2, 3}, null).fields()).isEmpty();
    }

    private static byte[] pdf(List<String> lines, int style) throws IOException {
        try (var file = new PDDocument(); var out = new ByteArrayOutputStream()) {
            var page = new PDPage(PDRectangle.A4);
            file.addPage(page);
            try (var stream = new PDPageContentStream(file, page)) {
                var name = List.of(Standard14Fonts.FontName.HELVETICA, Standard14Fonts.FontName.TIMES_ROMAN,
                    Standard14Fonts.FontName.COURIER).get(style % 3);
                stream.beginText();
                stream.setFont(new PDType1Font(name), 11 + style % 3);
                stream.newLineAtOffset(35 + style * 8, 785 - style * 12);
                stream.setLeading(14 + style * 3);
                for (var line : lines) {
                    stream.showText(line);
                    stream.newLine();
                }
                stream.endText();
            }
            file.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] ehf(String gross, String payable, String prepaid) {
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
              xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
              xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
              <cbc:ID>F-100</cbc:ID><cbc:IssueDate>2026-12-04</cbc:IssueDate><cbc:DueDate>2026-12-18</cbc:DueDate>
              <cbc:DocumentCurrencyCode>NOK</cbc:DocumentCurrencyCode>
              <cac:AccountingSupplierParty><cac:Party><cac:PartyLegalEntity>
                <cbc:RegistrationName>Eksempel ENK</cbc:RegistrationName><cbc:CompanyID schemeID="0192">999000029</cbc:CompanyID>
              </cac:PartyLegalEntity></cac:Party></cac:AccountingSupplierParty>
              <cac:AccountingCustomerParty><cac:Party><cbc:EndpointID schemeID="0192">999000053</cbc:EndpointID>
              </cac:Party></cac:AccountingCustomerParty>
              <cac:PaymentMeans><cbc:PaymentID>18</cbc:PaymentID><cac:PayeeFinancialAccount>
                <cbc:ID>12345678903</cbc:ID></cac:PayeeFinancialAccount></cac:PaymentMeans>
              <cac:TaxTotal><cbc:TaxAmount currencyID="NOK">25.00</cbc:TaxAmount></cac:TaxTotal>
              <cac:LegalMonetaryTotal>
                <cbc:TaxExclusiveAmount currencyID="NOK">100.00</cbc:TaxExclusiveAmount>
                <cbc:TaxInclusiveAmount currencyID="NOK">%s</cbc:TaxInclusiveAmount>
                <cbc:PrepaidAmount currencyID="NOK">%s</cbc:PrepaidAmount>
                <cbc:PayableAmount currencyID="NOK">%s</cbc:PayableAmount>
              </cac:LegalMonetaryTotal>
              <cac:InvoiceLine><cbc:LineExtensionAmount currencyID="NOK">100.00</cbc:LineExtensionAmount>
                <cac:Item><cbc:Name>Kontorrekvisita</cbc:Name><cac:ClassifiedTaxCategory><cbc:ID>S</cbc:ID>
                <cbc:Percent>25</cbc:Percent></cac:ClassifiedTaxCategory></cac:Item>
              </cac:InvoiceLine>
            </Invoice>
            """.formatted(gross, prepaid, payable).getBytes(StandardCharsets.UTF_8);
    }
}
