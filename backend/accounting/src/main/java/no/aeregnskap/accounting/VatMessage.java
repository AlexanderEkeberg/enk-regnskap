package no.aeregnskap.accounting;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

import no.aeregnskap.platform.web.ApiProblem;

/**
 * MVA-meldingen og konvolutten i Skatteetatens XML-format (github.com/Skatteetaten/mva-meldingen).
 *
 * <p>Utgående MVA er positiv og har grunnlag og sats. Inngående MVA er negativ og har ingen av delene (R065, R066).
 * Linjer med motsatt fortegn må ha en merknad (R020, R021).
 * Tjenester fra utlandet er to linjer: beregnet MVA og fradraget (R025, R030, R035).
 */
final class VatMessage {

    static final String NAMESPACE = "no:skatteetaten:fastsetting:avgift:mva:skattemeldingformerverdiavgift:v1.0";
    private static final String SYSTEM_NAME = "AE Regnskap";
    private static final List<String> TWO_MONTHS = List.of("januar-februar", "mars-april", "mai-juni", "juli-august",
        "september-oktober", "november-desember");
    private static final Map<String, String> SALE_RATES = Map.of("3", "25", "31", "15", "33", "12", "5", "0", "6", "0");
    private static final String FOREIGN = "86";
    private static final String FOREIGN_RATE = "25";
    private static final Set<String> PURCHASES = Set.of("1", "11", "13");

    /** Merknadene som er gyldige på alle kodene våre når fortegnet er motsatt */
    enum Remark {
        CREDIT_NOTE("kreditnota"), ACCRUAL("periodisering"), WRONG_CODE("feil mva-kode brukt tidligere"),
        SOFTWARE_ERROR("feil i regnskapsprogram"), IRREGULAR_INVOICING("avvikende fakturering");

        final String value;

        Remark(String value) {
            this.value = value;
        }
    }

    /**
     * @param term      1–6, eller {@link VatReturns#WHOLE_YEAR}
     * @param reference vår egen referanse til meldingen
     * @param lines     hele kroner, der inngående MVA er positiv slik som i {@link VatReturns}
     * @param remarks   merknad per MVA-kode
     */
    record Content(String orgNumber, int year, int term, String reference, String systemVersion,
                   List<VatReturns.DeliveredLine> lines, Map<String, Remark> remarks) {
    }

    private interface Body {
        void write(XMLStreamWriter xml) throws XMLStreamException;
    }

    private VatMessage() {
    }

    /** Om Skatteetaten krever en merknad på linjen */
    static boolean needsRemark(VatReturns.DeliveredLine line) {
        return included(line) && (line.vat().signum() < 0 || hasBase(line.code()) && line.base().signum() < 0);
    }

    static byte[] message(Content content) {
        List<VatReturns.DeliveredLine> lines = content.lines().stream().filter(VatMessage::included).toList();
        BigDecimal total = lines.stream().map(VatMessage::signedVat).reduce(BigDecimal.ZERO, BigDecimal::add);
        return document(xml -> {
            xml.writeStartElement("mvaMeldingDto");
            xml.writeDefaultNamespace(NAMESPACE);
            xml.writeStartElement("innsending");
            text(xml, "regnskapssystemsreferanse", content.reference());
            xml.writeStartElement("regnskapssystem");
            text(xml, "systemnavn", SYSTEM_NAME);
            text(xml, "systemversjon", content.systemVersion());
            xml.writeEndElement();
            xml.writeEndElement();
            xml.writeStartElement("skattegrunnlagOgBeregnetSkatt");
            period(xml, content.year(), content.term());
            text(xml, "fastsattMerverdiavgift", whole(total));
            for (VatReturns.DeliveredLine line : lines) {
                line(xml, line, content.remarks().get(line.code()));
            }
            xml.writeEndElement();
            xml.writeEmptyElement("betalingsinformasjon");
            xml.writeStartElement("skattepliktig");
            text(xml, "organisasjonsnummer", content.orgNumber());
            xml.writeEndElement();
            text(xml, "meldingskategori", "alminnelig");
            xml.writeEndElement();
        });
    }

    /**
     * Konvolutten som følger meldingen. Eksemplene fra Skatteetaten har ikke navnerom her, selv om skjemaet har det.
     *
     * @param createdBy navnet på den som sender inn. Vises i Altinn.
     */
    static byte[] envelope(String orgNumber, int year, int term, String createdBy) {
        return document(xml -> {
            xml.writeStartElement("mvaMeldingInnsending");
            xml.writeStartElement("norskIdentifikator");
            text(xml, "organisasjonsnummer", orgNumber);
            xml.writeEndElement();
            period(xml, year, term);
            text(xml, "meldingskategori", "alminnelig");
            text(xml, "innsendingstype", "komplett");
            // Skal fases ut, men Altinn-appen avviser konvolutten uten feltet
            text(xml, "instansstatus", "Deprecated");
            text(xml, "opprettetAv", createdBy);
            xml.writeStartElement("vedlegg");
            text(xml, "vedleggstype", "mva-melding");
            text(xml, "kildegruppe", "sluttbrukersystem");
            text(xml, "opprettetAv", createdBy);
            xml.writeStartElement("vedleggsfil");
            text(xml, "filnavn", "mva-melding");
            text(xml, "filekstensjon", "xml");
            text(xml, "filinnhold", "mva-melding");
            xml.writeEndElement();
            xml.writeEndElement();
            xml.writeEndElement();
        });
    }

    /** Navnet på terminen i Skatteetatens filer */
    static String periodName(int term) {
        return term == VatReturns.WHOLE_YEAR ? "aarlig" : TWO_MONTHS.get(term - 1);
    }

    private static void line(XMLStreamWriter xml, VatReturns.DeliveredLine line, Remark remark) throws XMLStreamException {
        if (remark == null && needsRemark(line)) {
            throw ApiProblem.invalid("REMARK_REQUIRED", "Velg hvorfor beløpet på MVA-kode " + line.code() + " er negativt.");
        }
        if (hasBase(line.code())) {
            specification(xml, line, line.vat(), true, remark);
        }
        if (!sale(line.code()) && line.vat().signum() != 0) {
            specification(xml, line, line.vat().negate(), false, remark);
        }
    }

    private static void specification(XMLStreamWriter xml, VatReturns.DeliveredLine line, BigDecimal vat, boolean withBase, Remark remark)
        throws XMLStreamException {
        xml.writeStartElement("mvaSpesifikasjonslinje");
        text(xml, "mvaKode", line.code());
        if (withBase) {
            text(xml, "grunnlag", whole(line.base()));
            text(xml, "sats", SALE_RATES.getOrDefault(line.code(), FOREIGN_RATE));
        }
        text(xml, "merverdiavgift", whole(vat));
        // Merknadene våre gjelder bare motsatt fortegn. Ellers kan Skatteetaten avvise dem (R074).
        if (needsRemark(line)) {
            xml.writeStartElement("merknad");
            text(xml, "utvalgtMerknad", remark.value);
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private static void period(XMLStreamWriter xml, int year, int term) throws XMLStreamException {
        xml.writeStartElement("skattleggingsperiode");
        xml.writeStartElement("periode");
        text(xml, term == VatReturns.WHOLE_YEAR ? "skattleggingsperiodeAar" : "skattleggingsperiodeToMaaneder", periodName(term));
        xml.writeEndElement();
        text(xml, "aar", Integer.toString(year));
        xml.writeEndElement();
    }

    /** Tomme linjer sendes ikke. Inngående linjer sendes uten grunnlag, så der teller bare MVA-en. */
    private static boolean included(VatReturns.DeliveredLine line) {
        return line.vat().signum() != 0 || hasBase(line.code()) && line.base().signum() != 0;
    }

    private static boolean sale(String code) {
        if (!SALE_RATES.containsKey(code) && !PURCHASES.contains(code) && !FOREIGN.equals(code)) {
            throw new IllegalStateException("MVA-koden kan ikke sendes: " + code);
        }
        return SALE_RATES.containsKey(code);
    }

    private static boolean hasBase(String code) {
        return sale(code) || FOREIGN.equals(code);
    }

    /** Det linjen legger til summen. Tjenester fra utlandet går i null. */
    private static BigDecimal signedVat(VatReturns.DeliveredLine line) {
        if (FOREIGN.equals(line.code())) {
            return BigDecimal.ZERO;
        }
        return sale(line.code()) ? line.vat() : line.vat().negate();
    }

    /** Feiler heller enn å runde av, siden øre skal være kuttet før vi kommer hit (R082) */
    private static String whole(BigDecimal amount) {
        return amount.toBigIntegerExact().toString();
    }

    private static void text(XMLStreamWriter xml, String name, String value) throws XMLStreamException {
        xml.writeStartElement(name);
        xml.writeCharacters(value);
        xml.writeEndElement();
    }

    private static byte[] document(Body body) {
        try {
            var out = new ByteArrayOutputStream();
            XMLStreamWriter xml = XMLOutputFactory.newFactory().createXMLStreamWriter(out, StandardCharsets.UTF_8.name());
            xml.writeStartDocument("UTF-8", "1.0");
            body.write(xml);
            xml.writeEndDocument();
            xml.close();
            return out.toByteArray();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Kunne ikke skrive MVA-meldingen", e);
        }
    }
}
