package no.aeregnskap.accounting;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** Leser svarene fra Skatteetaten. Et svar vi ikke forstår, gir feil og aldri «godkjent». */
final class VatReply {

    private static final String VALIDATION = "no:skatteetaten:fastsetting:avgift:mva:valideringsresultat:v1";
    private static final String PAYMENT = "no:skatteetaten:fastsetting:avgift:mva:skattemeldingformerverdiavgift:betalingsinformasjon:v1.0";
    private static final int MAX_BYTES = 1024 * 1024;

    /** Fra minst til mest alvorlig */
    enum Outcome {
        OK("ingen avvik"), DEVIATING("avvikende skattemelding"), INCOMPLETE("mangelfull skattemelding"), INVALID("ugyldig skattemelding");

        private final String value;

        Outcome(String value) {
            this.value = value;
        }

        private static Outcome of(String text) throws UnreadableReply {
            for (Outcome o : values()) {
                if (o.value.equals(text)) {
                    return o;
                }
            }
            throw new UnreadableReply("Ukjent resultat i svaret");
        }
    }

    /** @param vatCode koden avviket gjelder, eller null når det gjelder hele meldingen */
    record Finding(String vatCode, Outcome severity, String code, String text) {
    }

    record Validation(Outcome outcome, List<Finding> findings) {
    }

    /** @param amount positivt skal betales, negativt er til gode */
    record PaymentInfo(String reference, String kid, BigDecimal amount, String payTo, LocalDate dueDate, String account) {
    }

    /** Meldingen inneholder aldri innholdet i svaret, så den kan logges. */
    static final class UnreadableReply extends Exception {
        UnreadableReply(String message) {
            super(message);
        }
    }

    private VatReply() {
    }

    static Validation validation(byte[] xml) throws UnreadableReply {
        Element root = parse(xml, VALIDATION, "valideringsresultat");
        Outcome outcome = Outcome.of(required(root, "avvikVedMeldingslevering"));
        List<Finding> findings = new ArrayList<>();
        for (Element deviation : children(root, "avvik")) {
            for (Element info : children(deviation, "avviksinformasjon")) {
                Outcome severity = Outcome.of(required(info, "avvikstype"));
                findings.add(new Finding(optional(deviation, "mvaKode"), severity, required(info, "avvikKode"), required(info, "begrunnelse")));
                // Det alvorligste gjelder, også om toppen av svaret skulle si noe mildere
                outcome = severity.compareTo(outcome) > 0 ? severity : outcome;
            }
        }
        return new Validation(outcome, List.copyOf(findings));
    }

    /** Svaret må gjelde foretaket og terminen vi sendte inn for. Ellers kunne noen betalt med feil KID. */
    static PaymentInfo payment(byte[] xml, String orgNumber, int year, int term) throws UnreadableReply {
        Element root = parse(xml, PAYMENT, "betalingsinformasjon");
        Element period = child(root, "skattleggingsperiode");
        String element = term == VatReturns.WHOLE_YEAR ? "skattleggingsperiodeAar" : "skattleggingsperiodeToMaaneder";
        if (!orgNumber.equals(required(child(root, "skattepliktig"), "organisasjonsnummer"))
            || !Integer.toString(year).equals(required(period, "aar"))
            || !VatMessage.periodName(term).equals(optional(child(period, "periode"), element))) {
            throw new UnreadableReply("Betalingsinformasjonen gjelder et annet foretak eller en annen termin");
        }
        String kid = required(root, "kundeidentifikasjonsnummer");
        String account = required(child(root, "betalesTilKonto"), "norskKontonummer");
        if (!kid.matches("[0-9]{2,24}[0-9-]") || !validAccount(account)) {
            throw new UnreadableReply("Ugyldig KID eller kontonummer i betalingsinformasjonen");
        }
        try {
            return new PaymentInfo(required(root, "innsendingsreferanse"), kid, new BigDecimal(required(root, "beloep")),
                required(root, "betaleTil"), LocalDate.parse(required(root, "betalingsfrist")), account);
        } catch (NumberFormatException | DateTimeException e) {
            throw new UnreadableReply("Ugyldig beløp eller frist i betalingsinformasjonen");
        }
    }

    /** Kontrollsiffer etter modulus 11 */
    private static boolean validAccount(String account) {
        if (!account.matches("[0-9]{11}")) {
            return false;
        }
        int[] weights = {5, 4, 3, 2, 7, 6, 5, 4, 3, 2, 1};
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (account.charAt(i) - '0') * weights[i];
        }
        return sum % 11 == 0;
    }

    private static Element parse(byte[] xml, String namespace, String name) throws UnreadableReply {
        if (xml.length > MAX_BYTES) {
            throw new UnreadableReply("Svaret er for stort");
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
            Element root = parser.parse(new ByteArrayInputStream(xml)).getDocumentElement();
            if (!namespace.equals(root.getNamespaceURI()) || !name.equals(root.getLocalName())) {
                throw new UnreadableReply("Uventet type svar");
            }
            return root;
        } catch (SAXException | IOException e) {
            throw new UnreadableReply("Svaret er ikke gyldig XML");
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> result = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && name.equals(e.getLocalName()) && parent.getNamespaceURI().equals(e.getNamespaceURI())) {
                result.add(e);
            }
        }
        return result;
    }

    private static Element child(Element parent, String name) throws UnreadableReply {
        List<Element> found = children(parent, name);
        if (found.size() != 1) {
            throw new UnreadableReply("Mangler " + name + " i svaret");
        }
        return found.getFirst();
    }

    private static String required(Element parent, String name) throws UnreadableReply {
        String text = child(parent, name).getTextContent().strip();
        if (text.isEmpty()) {
            throw new UnreadableReply("Mangler " + name + " i svaret");
        }
        return text;
    }

    private static String optional(Element parent, String name) {
        List<Element> found = children(parent, name);
        return found.isEmpty() ? null : found.getFirst().getTextContent().strip();
    }
}
