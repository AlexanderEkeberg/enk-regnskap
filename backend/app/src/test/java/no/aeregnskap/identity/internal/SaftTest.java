package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import no.aeregnskap.accounting.JournalDraft;
import no.aeregnskap.accounting.JournalDraft.Line;
import no.aeregnskap.accounting.Ledger;

/** SAF-T Regnskap: gyldig mot Skatteetatens skjemaer, og tallene er de samme som i hovedboken. */
class SaftTest extends BusinessTestSupport {

    @Autowired
    Ledger ledger;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient jdbc;

    private static BigDecimal kr(String value) {
        return new BigDecimal(value);
    }

    private void post(Owner owner, JournalDraft draft) {
        transaction.executeWithoutResult(status -> {
            jdbc.sql("SELECT set_config('app.company_id', ?, true)").param(owner.companyId().toString()).query().singleRow();
            ledger.post(draft);
        });
    }

    private UUID customer(Owner owner, String name) {
        return transaction.execute(status -> {
            jdbc.sql("SELECT set_config('app.company_id', ?, true)").param(owner.companyId().toString()).query().singleRow();
            return jdbc.sql("""
                INSERT INTO customers (company_id, kind, name, delivery, address_line, postal_code, city)
                VALUES (current_company_id(), 'PERSON', ?, 'EMAIL', 'Lia 2', '1440', 'Drøbak') RETURNING id""").param(name).query(UUID.class).single();
        });
    }

    private static Document read(Owner owner, int year) throws Exception {
        byte[] file = owner.api().bytes("/api/v1/accounting/saft.xml?year=" + year);
        String version = year >= 2027 ? "1.40" : "1.30";
        var schema = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
            .newSchema(SaftTest.class.getResource("/saft/Norwegian_SAF-T_Financial_Schema_v_" + version + ".xsd"));
        // Kaster feil med beskrivelse hvis filen bryter skjemaet
        schema.newValidator().validate(new StreamSource(new ByteArrayInputStream(file)));
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(file));
        assertThat(one(doc, "//AuditFileVersion")).isEqualTo(version);
        return doc;
    }

    private static List<String> all(Document doc, String path) throws Exception {
        var nodes = (NodeList) XPathFactory.newInstance().newXPath().evaluate(path, doc, XPathConstants.NODESET);
        var values = new ArrayList<String>();
        for (int i = 0; i < nodes.getLength(); i++) {
            values.add(nodes.item(i).getTextContent());
        }
        return values;
    }

    private static String one(Document doc, String path) throws Exception {
        var values = all(doc, path);
        assertThat(values).as(path).hasSize(1);
        return values.getFirst();
    }

    private static BigDecimal sum(Document doc, String path) throws Exception {
        return all(doc, path).stream().map(BigDecimal::new).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void filenErGyldigOgStemmerMedHovedboken() throws Exception {
        Owner a = approvedOwner();
        Owner b = approvedOwner();
        UUID kari = customer(a, "Kari & <Sønner> \u0007");
        post(b, new JournalDraft(LocalDate.of(2026, 3, 1), "Annet foretak", "MANUAL", null,
            List.of(Line.debit("1920", kr("99.00"), null), Line.credit("3200", kr("99.00"), null).vat("6"))));
        // Alle MVA-kodene, med unntatt og fritatt hver for seg
        post(a, new JournalDraft(LocalDate.of(2026, 3, 1), "Faktura 1 " + "æ".repeat(285), "INVOICE", UUID.randomUUID(), List.of(
            Line.debit("1500", kr("4770.00"), "Kundefordring").customer(kari),
            Line.credit("3000", kr("1000.00"), "Salg 25 %").vat("3").customer(kari), Line.credit("2700", kr("250.00"), "MVA").vat("3"),
            Line.credit("3000", kr("1000.00"), "Salg 15 %").vat("31").customer(kari), Line.credit("2701", kr("150.00"), "MVA").vat("31"),
            Line.credit("3000", kr("1000.00"), "Salg 12 %").vat("33").customer(kari), Line.credit("2702", kr("120.00"), "MVA").vat("33"),
            Line.credit("3100", kr("750.00"), "Fritatt").vat("5").customer(kari), Line.credit("3200", kr("500.00"), "Unntatt").vat("6").customer(kari))));
        post(a, new JournalDraft(LocalDate.of(2026, 12, 31), "Betaling", "PAYMENT", UUID.randomUUID(), List.of(
            Line.debit("1920", kr("4000.00"), null), Line.credit("1500", kr("4000.00"), null).customer(kari))));

        Document doc = read(a, 2026);
        assertThat(one(doc, "//Header/Company/RegistrationNumber")).isEqualTo(a.orgNumber());
        assertThat(one(doc, "//NumberOfEntries")).isEqualTo("2");
        assertThat(one(doc, "//TotalDebit")).isEqualTo("8770.00");
        assertThat(one(doc, "//TotalCredit")).isEqualTo("8770.00");
        assertThat(all(doc, "//TransactionID")).containsExactly("2026-1", "2026-2");
        assertThat(sum(doc, "//Line/DebitAmount/Amount")).isEqualByComparingTo("8770.00");
        assertThat(sum(doc, "//Line/CreditAmount/Amount")).isEqualByComparingTo("8770.00");
        assertThat(sum(doc, "//Account/ClosingDebitBalance")).isEqualByComparingTo(sum(doc, "//Account/ClosingCreditBalance"));
        assertThat(one(doc, "//Customer/Name")).isEqualTo("Kari & <Sønner>");
        assertThat(one(doc, "//Customer/BalanceAccount/ClosingDebitBalance")).isEqualTo("770.00");
        assertThat(all(doc, "//Line/CustomerID")).hasSize(2).containsOnly(one(doc, "//Customer/CustomerID"));
        assertThat(all(doc, "//Line/TaxInformation/TaxCode")).containsExactly("3", "31", "33", "5", "6");
        assertThat(all(doc, "//Line/TaxInformation/CreditTaxAmount/Amount")).containsExactly("250.00", "150.00", "120.00", "0.00", "0.00");
        // «Unntatt» er ikke 0 %
        assertThat(one(doc, "//Line/TaxInformation[TaxCode='5']/TaxPercentage")).isEqualTo("0");
        assertThat(all(doc, "//TaxInformation[TaxCode='6']/TaxPercentage")).isEmpty();
        assertThat(all(doc, "//TaxCodeDetails[TaxCode='6']/TaxPercentage")).isEmpty();
        assertThat(all(doc, "//*[text()='Annet foretak']")).isEmpty();
    }

    @Test
    void nyttÅrStarterMedSaldoenFraÅretFør() throws Exception {
        Owner a = approvedOwner();
        UUID kari = customer(a, "Kari");
        post(a, new JournalDraft(LocalDate.of(2026, 5, 1), "Faktura", "INVOICE", UUID.randomUUID(), List.of(
            Line.debit("1500", kr("1250.00"), null).customer(kari),
            Line.credit("3000", kr("1000.00"), null).vat("3"), Line.credit("2700", kr("250.00"), null).vat("3"))));
        post(a, new JournalDraft(LocalDate.of(2027, 1, 4), "Betaling", "PAYMENT", UUID.randomUUID(), List.of(
            Line.debit("1920", kr("1250.00"), null), Line.credit("1500", kr("1250.00"), null).customer(kari))));

        Document doc = read(a, 2027);
        assertThat(one(doc, "//Account[AccountID='1500']/OpeningDebitBalance")).isEqualTo("1250.00");
        assertThat(one(doc, "//Account[AccountID='1500']/ClosingDebitBalance")).isEqualTo("0.00");
        // Fjorårets overskudd er egenkapital, og inntektskontoen er ikke med videre
        assertThat(one(doc, "//Account[AccountID='2050']/OpeningCreditBalance")).isEqualTo("1000.00");
        assertThat(all(doc, "//Account[AccountID='3000']")).isEmpty();
        assertThat(sum(doc, "//Account/OpeningDebitBalance")).isEqualByComparingTo(sum(doc, "//Account/OpeningCreditBalance"));
        assertThat(one(doc, "//Customer/BalanceAccount/OpeningDebitBalance")).isEqualTo("1250.00");
        assertThat(one(doc, "//Customer/BalanceAccount/ClosingDebitBalance")).isEqualTo("0.00");
    }

    @Test
    void leverandørenFølgerMedFraBilaget() throws Exception {
        Owner a = approvedOwner();
        var api = a.api();
        String supplier = VoucherTest.addSupplier(api);
        String url = VoucherTest.upload(api);
        assertThat(api.post(url + "/post", VoucherTest.purchase(supplier, false, 0)).status()).isEqualTo(200);
        Document doc = read(a, Integer.parseInt(VoucherTest.DATE.substring(0, 4)));
        assertThat(one(doc, "//Supplier/BalanceAccount/ClosingCreditBalance")).isEqualTo("240.00");
        assertThat(one(doc, "//Line[AccountID='2400']/SupplierID")).isEqualTo(one(doc, "//Supplier/SupplierID")).isEqualTo(supplier.replace("-", ""));
        assertThat(all(doc, "//Line/TaxInformation/DebitTaxAmount/Amount")).containsExactly("25.00", "15.00");
        assertThat(all(doc, "//Line/TaxInformation/TaxBase")).containsExactly("100.00", "100.00");
    }

    @Test
    void tjenesteFraUtlandetHarEgenKode() throws Exception {
        Owner a = approvedOwner();
        String supplier = VoucherTest.addSupplier(a.api());
        assertThat(a.api().post(VoucherTest.upload(a.api()) + "/post", VoucherTest.foreignPurchase(supplier, "1000.00", VoucherTest.DATE)).status())
            .isEqualTo(200);
        Document doc = read(a, Integer.parseInt(VoucherTest.DATE.substring(0, 4)));
        assertThat(all(doc, "//Line/TaxInformation/TaxCode")).containsExactly("86");
        assertThat(one(doc, "//Line/TaxInformation/TaxBase")).isEqualTo("1000.00");
        assertThat(one(doc, "//Line/TaxInformation/DebitTaxAmount/Amount")).isEqualTo("250.00");
        assertThat(one(doc, "//TaxCodeDetails/StandardTaxCode")).isEqualTo("86");
    }

    @Test
    void tomtÅrOgAvslåttBryterGirTydeligSvar() throws Exception {
        Owner a = approvedOwnerWithoutInvoiceSetup();
        assertThat(a.api().get("/api/v1/accounting/saft.xml?year=2026").code()).isEqualTo("NO_ENTRIES");
        post(a, new JournalDraft(LocalDate.of(2026, 1, 2), "Innskudd", "MANUAL", null,
            List.of(Line.debit("1920", kr("10.00"), null), Line.credit("2050", kr("10.00"), null))));
        // Også uten fakturaoppsett, kunder og MVA er filen gyldig
        assertThat(one(read(a, 2026), "//TotalDebit")).isEqualTo("10.00");
        setFlag("saft", "OFF");
        try {
            assertThat(a.api().get("/api/v1/accounting/saft.xml?year=2026").status()).isBetween(400, 499);
            assertThat(a.api().get("/api/v1/company/features").json().get("saft").asBoolean()).isFalse();
        } finally {
            setFlag("saft", "ALL");
        }
    }
}
