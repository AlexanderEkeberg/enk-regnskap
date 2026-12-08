package no.aeregnskap.purchases;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import no.aeregnskap.shared.OrgNumber;

final class EhfVoucherReader {
    private static final String INVOICE = "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2";
    private static final String CREDIT_NOTE = "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2";
    private static final String CAC = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
    private static final String CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
    private static final int MAX_BYTES = 1024 * 1024;

    private EhfVoucherReader() { }

    static VoucherSuggestion read(byte[] bytes, String buyerOrg) {
        if (bytes.length > MAX_BYTES) {
            return unavailable("EHF-filen er for stor for avlesing. Originalen er lagret.");
        }
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            var parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            var root = parser.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
            if (CREDIT_NOTE.equals(root.getNamespaceURI()) && "CreditNote".equals(root.getLocalName())) {
                var credit = invoice(root, buyerOrg);
                return new VoucherSuggestion("EHF", VoucherKind.CREDIT_NOTE, credit.fields(), List.of(), credit.warnings().stream()
                    .filter(w -> w.startsWith("Kjøpers")).toList());
            }
            if (!INVOICE.equals(root.getNamespaceURI()) || !"Invoice".equals(root.getLocalName())) {
                // En faktura i et annet format skal brukeren se. Annen XML er ikke et bilag.
                boolean invoice = root.getLocalName().toLowerCase(Locale.ROOT).contains("invoice");
                return unavailable("Avlesing støtter inngående EHF-fakturaer i UBL. Kontroller denne filen manuelt.")
                    .as(invoice ? VoucherKind.UNSURE : VoucherKind.OTHER);
            }
            return invoice(root, buyerOrg).as(VoucherKind.INVOICE);
        } catch (ParserConfigurationException | SAXException | IOException e) {
            return unavailable("XML-filen kunne ikke leses som EHF.");
        }
    }

    private static VoucherSuggestion invoice(Element root, String buyerOrg) {
        var fields = new LinkedHashMap<String, VoucherSuggestion.Field>();
        var warnings = new ArrayList<String>();

        var supplier = node(root, "AccountingSupplierParty", "Party");
        var supplierName = text(node(supplier, "PartyLegalEntity"), "RegistrationName");
        if (supplierName == null) {
            supplierName = text(node(supplier, "PartyName"), "Name");
        }
        field(fields, "supplierName", supplierName, 200);
        field(fields, "supplierOrg", org(supplier), 9);
        field(fields, "invoiceNumber", text(root, "ID"), 100);
        field(fields, "invoiceDate", VoucherReference.date(text(root, "IssueDate")), 10);
        field(fields, "dueDate", VoucherReference.date(text(root, "DueDate")), 10);
        field(fields, "kid", VoucherReference.kid(text(node(root, "PaymentMeans"), "PaymentID")), 25);
        field(fields, "bankAccount", VoucherReference.bank(text(node(root, "PaymentMeans", "PayeeFinancialAccount"), "ID")), 11);

        var buyer = org(node(root, "AccountingCustomerParty", "Party"));
        if (buyer != null && buyerOrg != null && !buyer.equals(buyerOrg)) {
            warnings.add("Kjøpers organisasjonsnummer i EHF-filen tilhører et annet foretak. Kontroller originalen.");
            return new VoucherSuggestion("EHF", Map.of(), List.of(), warnings);
        }
        String currency = text(root, "DocumentCurrencyCode");
        if (!"NOK".equals(currency)) {
            var foreign = amount(node(root, "LegalMonetaryTotal"), "TaxInclusiveAmount", currency);
            if (ExchangeRates.CURRENCIES.contains(String.valueOf(currency)) && foreign != null && foreign.signum() > 0) {
                field(fields, "currency", currency, 3);
                field(fields, "foreignTotal", foreign.setScale(2, RoundingMode.UNNECESSARY).toPlainString(), 15);
            }
            warnings.add("Fakturaen er i utenlandsk valuta. Beløpene føres i norske kroner.");
            return new VoucherSuggestion("EHF", fields, List.of(), warnings);
        }

        var totals = node(root, "LegalMonetaryTotal");
        BigDecimal total = amount(totals, "TaxInclusiveAmount");
        BigDecimal net = amount(totals, "TaxExclusiveAmount");
        var tax = children(root, CAC, "TaxTotal").stream().map(el -> amount(el, "TaxAmount"))
            .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        if (total == null || total.signum() <= 0 || net == null || tax == null || total.compareTo(net.add(tax)) != 0) {
            warnings.add("Fakturabeløpet og MVA stemmer ikke med de strukturerte totalsummene. Fyll inn beløp manuelt.");
            return new VoucherSuggestion("EHF", fields, List.of(), warnings);
        }
        field(fields, "grossTotal", total.toPlainString(), 15);
        var payable = amount(totals, "PayableAmount");
        if (payable != null && payable.compareTo(total) != 0) {
            warnings.add("Beløpet til betaling avviker fra fakturabeløpet. Kontroller forskudd, avrunding og restbeløp.");
        }

        var rows = rows(root);
        if (rows.isEmpty() || rows.stream().map(VoucherSuggestion.Row::net).reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(net) != 0
            || rows.stream().map(VoucherSuggestion.Row::vatAmount).reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(tax) != 0) {
            warnings.add("Fakturalinjene kan ikke fordeles sikkert. Kontroller rabatter, tillegg og MVA i originalen.");
            rows = List.of();
        }
        return new VoucherSuggestion("EHF", fields, rows, warnings);
    }

    private static List<VoucherSuggestion.Row> rows(Element root) {
        var elements = children(root, CAC, "InvoiceLine");
        if (elements.size() > 200) return List.of();
        var result = new ArrayList<VoucherSuggestion.Row>();
        for (var line : elements) {
            var net = amount(line, "LineExtensionAmount");
            var item = node(line, "Item");
            var category = node(item, "ClassifiedTaxCategory");
            var rawRate = text(category, "Percent");
            var group = text(category, "ID");
            var rate = rawRate == null ? BigDecimal.ZERO : number(rawRate);
            if (net == null || net.signum() <= 0 || rate == null || rate.stripTrailingZeros().scale() > 0
                || group == null || (rawRate == null && "S".equals(group))
                || rate.compareTo(BigDecimal.valueOf(25)) > 0 || !List.of(0, 12, 15, 25).contains(rate.intValue())) {
                return List.of();
            }
            String description = text(item, "Name");
            if (description == null) description = text(item, "Description");
            if (description != null && description.length() > 200) description = description.substring(0, 200);
            var vat = net.multiply(rate.movePointLeft(2)).setScale(2, RoundingMode.HALF_UP);
            result.add(new VoucherSuggestion.Row(description, net, net.add(vat), rate.intValue(), vat));
        }
        return result;
    }

    private static String org(Element party) {
        var legal = child(node(party, "PartyLegalEntity"), CBC, "CompanyID");
        if (legal != null && "0192".equals(legal.getAttribute("schemeID"))) {
            return OrgNumber.normalize(value(legal)).orElse(null);
        }
        var endpoint = child(party, CBC, "EndpointID");
        if (endpoint != null && "0192".equals(endpoint.getAttribute("schemeID"))) {
            return OrgNumber.normalize(value(endpoint)).orElse(null);
        }
        var tax = text(node(party, "PartyTaxScheme"), "CompanyID");
        if (tax != null && tax.matches("NO[0-9]{9}MVA")) {
            return OrgNumber.normalize(tax.substring(2, 11)).orElse(null);
        }
        return null;
    }

    private static VoucherSuggestion unavailable(String message) {
        return VoucherSuggestion.unavailable("EHF", message);
    }

    private static void field(Map<String, VoucherSuggestion.Field> fields, String key, String value, int max) {
        fields.put(key, value == null || value.length() > max
            ? new VoucherSuggestion.Field(null, "MISSING")
            : new VoucherSuggestion.Field(value, "STRUCTURED"));
    }

    private static BigDecimal amount(Element parent, String name) {
        return amount(parent, name, "NOK");
    }

    private static BigDecimal amount(Element parent, String name, String currency) {
        var el = child(parent, CBC, name);
        return el != null && currency != null && currency.equals(el.getAttribute("currencyID")) ? number(value(el)) : null;
    }

    private static BigDecimal number(String value) {
        return value != null && value.matches("[0-9]{1,12}(\\.[0-9]{1,2})?") ? new BigDecimal(value) : null;
    }

    private static Element node(Element parent, String... path) {
        for (String name : path) parent = child(parent, CAC, name);
        return parent;
    }

    private static String text(Element parent, String local) {
        return value(child(parent, CBC, local));
    }

    private static String value(Element el) {
        if (el == null) return null;
        var value = el.getTextContent().strip();
        return value.isEmpty() ? null : value;
    }

    private static Element child(Element parent, String ns, String name) {
        if (parent == null) return null;
        for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element el && ns.equals(el.getNamespaceURI()) && name.equals(el.getLocalName())) return el;
        }
        return null;
    }

    private static List<Element> children(Element parent, String ns, String name) {
        var result = new ArrayList<Element>();
        for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element el && ns.equals(el.getNamespaceURI()) && name.equals(el.getLocalName())) result.add(el);
        }
        return result;
    }
}
