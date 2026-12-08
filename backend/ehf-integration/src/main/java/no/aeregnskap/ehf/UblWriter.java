package no.aeregnskap.ehf;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

import no.aeregnskap.invoicing.IssuedInvoice;
import no.aeregnskap.shared.VatCode;

/**
 * Lager EHF (Peppol BIS Billing 3.0, UBL 2.1) for en utstedt faktura eller kreditnota.
 * Elementene skrives i rekkefølgen UBL-skjemaet krever. Beløpene på dokumentet er alltid positive.
 *
 * <p>MVA-kategorier (UNCL5305) fra SAF-T-kodene:
 * <ul>
 *   <li>3, 31, 33 → {@code S} med 25, 15 og 12 %</li>
 *   <li>5 (fritatt, 0 %) → {@code Z}</li>
 *   <li>6 (unntatt/utenfor) → {@code E} når selger er MVA-registrert, ellers {@code O} (ikke avgiftspliktig)</li>
 * </ul>
 */
final class UblWriter {

    static final String CUSTOMIZATION = "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0";
    static final String PROFILE = "urn:fdc:peppol.eu:2017:poacc:billing:01:1.0";
    /** Organisasjonsnummer i Enhetsregisteret (ISO 6523 ICD) */
    static final String NORWEGIAN_ORG = "0192";

    private static final String CAC = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
    private static final String CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
    private static final String INVOICE_NS = "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2";
    private static final String CREDIT_NOTE_NS = "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2";
    private static final String CURRENCY = "NOK";

    private final XMLStreamWriter out;
    private final IssuedInvoice doc;
    private final boolean creditNote;

    private UblWriter(XMLStreamWriter out, IssuedInvoice doc) {
        this.out = out;
        this.doc = doc;
        this.creditNote = "CREDIT_NOTE".equals(doc.kind());
    }

    /** Peppol-ID for mottakeren, f.eks. {@code 0192:964948798} */
    static String recipient(IssuedInvoice doc) {
        return NORWEGIAN_ORG + ":" + Objects.requireNonNull(doc.customerOrgNumber(), "Kunden mangler org.nr.");
    }

    static String write(IssuedInvoice doc) {
        Objects.requireNonNull(doc.seller(), "Selger mangler");
        StringWriter text = new StringWriter();
        try {
            XMLStreamWriter out = XMLOutputFactory.newFactory().createXMLStreamWriter(text);
            new UblWriter(out, doc).document();
            out.close();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Kunne ikke lage EHF", e);
        }
        return text.toString();
    }

    private void document() throws XMLStreamException {
        String root = creditNote ? "CreditNote" : "Invoice";
        out.writeStartDocument("UTF-8", "1.0");
        out.writeStartElement("", root, creditNote ? CREDIT_NOTE_NS : INVOICE_NS);
        out.writeDefaultNamespace(creditNote ? CREDIT_NOTE_NS : INVOICE_NS);
        out.writeNamespace("cac", CAC);
        out.writeNamespace("cbc", CBC);

        cbc("CustomizationID", CUSTOMIZATION);
        cbc("ProfileID", PROFILE);
        cbc("ID", doc.number());
        cbc("IssueDate", doc.issueDate().toString());
        if (!creditNote && doc.dueDate() != null) {
            cbc("DueDate", doc.dueDate().toString());
        }
        cbc(creditNote ? "CreditNoteTypeCode" : "InvoiceTypeCode", creditNote ? "381" : "380");
        if (creditNote && notBlank(doc.creditReason())) {
            cbc("Note", doc.creditReason());
        } else if (notBlank(doc.note())) {
            cbc("Note", doc.note());
        }
        cbc("DocumentCurrencyCode", CURRENCY);
        if (notBlank(doc.buyerReference())) {
            cbc("BuyerReference", doc.buyerReference());
        }
        if (creditNote && doc.creditsNumber() != null) {
            cac("BillingReference");
            cac("InvoiceDocumentReference");
            cbc("ID", doc.creditsNumber());
            end();
            end();
        }
        supplier();
        customer();
        if (doc.deliveryDate() != null) {
            cac("Delivery");
            cbc("ActualDeliveryDate", doc.deliveryDate().toString());
            end();
        }
        if (!creditNote) {
            payment();
        }
        taxTotal();
        monetaryTotal();
        for (IssuedInvoice.Line line : doc.lines()) {
            line(line);
        }
        out.writeEndElement();
        out.writeEndDocument();
    }

    private void supplier() throws XMLStreamException {
        IssuedInvoice.Seller s = doc.seller();
        cac("AccountingSupplierParty");
        cac("Party");
        endpoint(s.orgNumber());
        partyName(s.name());
        IssuedInvoice.Address a = s.postalAddress();
        address(a == null || a.isEmpty() ? new IssuedInvoice.Address(s.address(), null, null) : a);
        if (s.vatRegistered()) {
            cac("PartyTaxScheme");
            cbc("CompanyID", "NO" + s.orgNumber() + "MVA");
            taxScheme();
            end();
        }
        legalEntity(s.name(), s.orgNumber(), s.businessRegistered() ? "Foretaksregisteret" : null);
        if (notBlank(s.email()) || notBlank(s.phone())) {
            cac("Contact");
            if (notBlank(s.phone())) {
                cbc("Telephone", s.phone());
            }
            if (notBlank(s.email())) {
                cbc("ElectronicMail", s.email());
            }
            end();
        }
        end();
        end();
    }

    private void customer() throws XMLStreamException {
        cac("AccountingCustomerParty");
        cac("Party");
        endpoint(doc.customerOrgNumber());
        partyName(doc.customerName());
        address(doc.customerPostalAddress());
        legalEntity(doc.customerName(), doc.customerOrgNumber(), null);
        end();
        end();
    }

    private void endpoint(String orgNumber) throws XMLStreamException {
        out.writeStartElement("cbc", "EndpointID", CBC);
        out.writeAttribute("schemeID", NORWEGIAN_ORG);
        out.writeCharacters(orgNumber);
        out.writeEndElement();
    }

    private void partyName(String name) throws XMLStreamException {
        cac("PartyName");
        cbc("Name", name);
        end();
    }

    /** Land er påkrevd. Resten tas med når det finnes. */
    private void address(IssuedInvoice.Address a) throws XMLStreamException {
        cac("PostalAddress");
        if (a != null) {
            if (notBlank(a.line())) {
                cbc("StreetName", a.line());
            }
            if (notBlank(a.city())) {
                cbc("CityName", a.city());
            }
            if (notBlank(a.postalCode())) {
                cbc("PostalZone", a.postalCode());
            }
        }
        cac("Country");
        cbc("IdentificationCode", "NO");
        end();
        end();
    }

    /** @param legalForm «Foretaksregisteret» for selgere registrert der (EHF: BT-33, regel NO-R-002) */
    private void legalEntity(String name, String orgNumber, String legalForm) throws XMLStreamException {
        cac("PartyLegalEntity");
        cbc("RegistrationName", name);
        if (orgNumber != null) {
            out.writeStartElement("cbc", "CompanyID", CBC);
            out.writeAttribute("schemeID", NORWEGIAN_ORG);
            out.writeCharacters(orgNumber);
            out.writeEndElement();
        }
        if (legalForm != null) {
            cbc("CompanyLegalForm", legalForm);
        }
        end();
    }

    private void payment() throws XMLStreamException {
        cac("PaymentMeans");
        out.writeStartElement("cbc", "PaymentMeansCode", CBC);
        out.writeAttribute("name", "Credit transfer");
        out.writeCharacters("30");
        out.writeEndElement();
        cbc("PaymentID", doc.number());
        cac("PayeeFinancialAccount");
        cbc("ID", doc.seller().bankAccount());
        end();
        end();
        if (doc.dueDate() != null) {
            cac("PaymentTerms");
            cbc("Note", "Betales innen " + doc.dueDate());
            end();
        }
    }

    /** Én gruppe per MVA-kategori og sats, med summene fra linjene (MVA er avrundet per linje). */
    private void taxTotal() throws XMLStreamException {
        Map<String, BigDecimal[]> groups = new LinkedHashMap<>();
        Map<String, Category> categories = new LinkedHashMap<>();
        for (IssuedInvoice.Line line : doc.lines()) {
            Category c = category(line.vatCode());
            String key = c.id() + "|" + c.percent();
            categories.putIfAbsent(key, c);
            BigDecimal[] sums = groups.computeIfAbsent(key, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            sums[0] = sums[0].add(line.netAmount());
            sums[1] = sums[1].add(line.vatAmount());
        }
        cac("TaxTotal");
        amount("TaxAmount", doc.vatTotal());
        for (var e : groups.entrySet()) {
            cac("TaxSubtotal");
            amount("TaxableAmount", e.getValue()[0]);
            amount("TaxAmount", e.getValue()[1]);
            taxCategory("TaxCategory", categories.get(e.getKey()), true);
            end();
        }
        end();
    }

    private void monetaryTotal() throws XMLStreamException {
        cac("LegalMonetaryTotal");
        amount("LineExtensionAmount", doc.subtotal());
        amount("TaxExclusiveAmount", doc.subtotal());
        amount("TaxInclusiveAmount", doc.total());
        amount("PayableAmount", doc.total());
        end();
    }

    private void line(IssuedInvoice.Line line) throws XMLStreamException {
        cac(creditNote ? "CreditNoteLine" : "InvoiceLine");
        cbc("ID", String.valueOf(line.lineNumber()));
        out.writeStartElement("cbc", creditNote ? "CreditedQuantity" : "InvoicedQuantity", CBC);
        out.writeAttribute("unitCode", unitCode(line.unit()));
        out.writeCharacters(line.quantity().stripTrailingZeros().toPlainString());
        out.writeEndElement();
        amount("LineExtensionAmount", line.netAmount());
        if (line.hasDiscount()) {
            // Rabatt på linjen (BG-27). Bare beløpet, så BT-131 = antall × pris − rabatt går opp i øre.
            cac("AllowanceCharge");
            cbc("ChargeIndicator", "false");
            cbc("AllowanceChargeReasonCode", "95");
            cbc("AllowanceChargeReason", "Rabatt " + line.discountPercent().stripTrailingZeros().toPlainString().replace('.', ',') + " %");
            amount("Amount", line.discountAmount());
            end();
        }
        cac("Item");
        cbc("Name", line.description());
        taxCategory("ClassifiedTaxCategory", category(line.vatCode()), false);
        end();
        cac("Price");
        amount("PriceAmount", line.unitPrice());
        end();
        end();
    }

    private void taxCategory(String element, Category c, boolean withReason) throws XMLStreamException {
        cac(element);
        cbc("ID", c.id());
        if (c.percent() != null) {
            cbc("Percent", c.percent().stripTrailingZeros().toPlainString());
        }
        if (withReason && c.exemptionReason() != null) {
            cbc("TaxExemptionReason", c.exemptionReason());
        }
        taxScheme();
        end();
    }

    private void taxScheme() throws XMLStreamException {
        cac("TaxScheme");
        cbc("ID", "VAT");
        end();
    }

    record Category(String id, BigDecimal percent, String exemptionReason) {
    }

    Category category(String vatCode) {
        VatCode code = VatCode.fromCode(vatCode).orElseThrow(() -> new IllegalStateException("Ukjent MVA-kode"));
        return switch (code) {
            case HIGH, MEDIUM, LOW -> new Category("S", code.ratePercent(), null);
            case ZERO -> new Category("Z", BigDecimal.ZERO, null);
            case EXEMPT -> doc.seller().vatRegistered()
                ? new Category("E", BigDecimal.ZERO, "Unntatt merverdiavgift")
                : new Category("O", null, "Ikke merverdiavgiftsregistrert");
        };
    }

    /** UN/ECE Recommendation 20 */
    static String unitCode(String unit) {
        return switch (unit == null ? "" : unit) {
            case "time" -> "HUR";
            case "stk" -> "H87";
            case "km" -> "KMT";
            case "måned" -> "MON";
            case "dag" -> "DAY";
            default -> "C62";
        };
    }

    private void amount(String element, BigDecimal value) throws XMLStreamException {
        out.writeStartElement("cbc", element, CBC);
        out.writeAttribute("currencyID", CURRENCY);
        out.writeCharacters(value.setScale(2, RoundingMode.UNNECESSARY).toPlainString());
        out.writeEndElement();
    }

    private void cac(String element) throws XMLStreamException {
        out.writeStartElement("cac", element, CAC);
    }

    private void cbc(String element, String value) throws XMLStreamException {
        out.writeStartElement("cbc", element, CBC);
        out.writeCharacters(value);
        out.writeEndElement();
    }

    private void end() throws XMLStreamException {
        out.writeEndElement();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
