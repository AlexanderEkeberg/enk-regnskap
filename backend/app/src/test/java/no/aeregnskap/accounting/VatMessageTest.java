package no.aeregnskap.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Element;

import no.aeregnskap.accounting.VatMessage.Remark;
import no.aeregnskap.accounting.VatReply.Outcome;
import no.aeregnskap.accounting.VatReply.UnreadableReply;
import no.aeregnskap.platform.web.ApiProblem;

/** Filene vi sender og svarene vi leser, kontrollert mot Skatteetatens egne skjemaer og eksempler. */
class VatMessageTest {

    private static final String PREFIX = "/mva/no.skatteetaten.fastsetting.avgift.mva.";
    private static final String ORG = "911158612";

    @Test
    void salgHarGrunnlagOgSatsMensKjøpErNegativtUten() throws Exception {
        String xml = message(1, Map.of(), line("3", 2001, 500), line("31", 100, 15), line("33", 0, 0), line("5", 70, 0),
            line("6", 900, 0), line("1", 400, 100));
        assertThat(xml).contains("<fastsattMerverdiavgift>415</fastsattMerverdiavgift>")
            .contains("<mvaKode>3</mvaKode><grunnlag>2001</grunnlag><sats>25</sats><merverdiavgift>500</merverdiavgift>")
            .contains("<mvaKode>5</mvaKode><grunnlag>70</grunnlag><sats>0</sats><merverdiavgift>0</merverdiavgift>")
            .contains("<mvaKode>6</mvaKode><grunnlag>900</grunnlag><sats>0</sats><merverdiavgift>0</merverdiavgift>")
            .contains("<mvaKode>1</mvaKode><merverdiavgift>-100</merverdiavgift>")
            .doesNotContain("<mvaKode>33</mvaKode>").doesNotContain("merknad");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6})
    void alleTerminerOgTommeMeldingerFølgerSkjemaet(int term) throws Exception {
        assertThat(message(term, Map.of(), line("3", 0, 0), line("1", 0, 0))).contains("<fastsattMerverdiavgift>0</fastsattMerverdiavgift>")
            .doesNotContain("mvaSpesifikasjonslinje").contains(term == 0 ? "aarlig" : "skattleggingsperiodeToMaaneder");
        String envelope = new String(VatMessage.envelope(ORG, 2026, term, "Kari & <Ola>"), StandardCharsets.UTF_8);
        validate("mvameldinginnsending.v1.0", envelope.replace("<mvaMeldingInnsending>",
            "<mvaMeldingInnsending xmlns=\"no:skatteetaten:fastsetting:avgift:mva:mvameldinginnsending:v1.0\">"));
    }

    @Test
    void motsattFortegnKreverMerknad() throws Exception {
        for (var line : List.of(line("3", -1000, -250), line("5", -70, 0), line("1", -400, -100))) {
            assertThat(VatMessage.needsRemark(line)).isTrue();
            assertThatThrownBy(() -> message(1, Map.of(), line)).isInstanceOf(ApiProblem.class);
            assertThat(message(1, Map.of(line.code(), Remark.CREDIT_NOTE), line)).contains("<utvalgtMerknad>kreditnota</utvalgtMerknad>");
        }
        assertThat(message(1, Map.of("1", Remark.CREDIT_NOTE), line("1", -400, -100))).contains("<merverdiavgift>100</merverdiavgift>");
        assertThat(message(1, Map.of("3", Remark.CREDIT_NOTE), line("3", 1000, 250))).doesNotContain("merknad");
    }

    @Test
    void tjenesterFraUtlandetErToLinjerSomGårINull() throws Exception {
        assertThat(message(1, Map.of(), line("3", 1000, 250), line("86", 10000, 2500)))
            .contains("<fastsattMerverdiavgift>250</fastsattMerverdiavgift>")
            .contains("<mvaKode>86</mvaKode><grunnlag>10000</grunnlag><sats>25</sats><merverdiavgift>2500</merverdiavgift>")
            .contains("<mvaKode>86</mvaKode><merverdiavgift>-2500</merverdiavgift>").doesNotContain("merknad");
        var negative = line("86", -100, -25);
        assertThatThrownBy(() -> message(1, Map.of(), negative)).isInstanceOf(ApiProblem.class);
        assertThat(message(1, Map.of("86", Remark.CREDIT_NOTE), negative).split("<utvalgtMerknad>kreditnota</utvalgtMerknad>", -1))
            .as("merknad på begge linjene").hasSize(3);
    }

    @Test
    void merknadeneErGyldigePåAlleKodeneVåre() throws Exception {
        Set<String> official = new HashSet<>();
        try (var in = getClass().getResourceAsStream("/mva/merknadTilsvarendeMvaKode.xml")) {
            var nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in).getElementsByTagName("kodetillegg");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element e = (Element) nodes.item(i);
                if (!"SANN".equals(value(e, "alminneligprimær")) || value(e, "mvaSpesifikasjon") != null) {
                    continue;
                }
                if (!value(e, "levertFortegn").equals(value(e, "forventetFortegn"))) {
                    official.add(value(e, "mvaKode") + "|" + value(e, "merknad"));
                }
            }
        }
        for (String code : List.of("3", "31", "33", "5", "6", "1", "11", "13", "86")) {
            for (Remark remark : Remark.values()) {
                assertThat(official).contains(code + "|" + remark.value);
            }
        }
    }

    @Test
    void øreOgUkjenteKoderStoppes() {
        assertThatThrownBy(() -> message(1, Map.of(), new VatReturns.DeliveredLine("3", new BigDecimal("100.50"), BigDecimal.TEN)))
            .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> message(1, Map.of(), line("81", 100, 25))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void leserValideringenOgBrukerDetAlvorligste() throws Exception {
        assertThat(VatReply.validation(resource("valideringsresultat.xml"))).isEqualTo(new VatReply.Validation(Outcome.OK, List.of()));
        String xml = """
            <valideringsresultat xmlns="no:skatteetaten:fastsetting:avgift:mva:valideringsresultat:v1">
              <avvikVedMeldingslevering>avvikende skattemelding</avvikVedMeldingslevering>
              <avvik><stiTilAvvik>//linje</stiTilAvvik><mvaKode>3</mvaKode>
                <avviksinformasjon><begrunnelse>Mangler merknad</begrunnelse><avvikstype>ugyldig skattemelding</avvikstype>
                  <avvikKode>R020</avvikKode><regelDefinisjon>regel</regelDefinisjon></avviksinformasjon></avvik>
            </valideringsresultat>""";
        validate("valideringsresultat.v1", xml);
        var result = VatReply.validation(bytes(xml));
        assertThat(result.outcome()).isEqualTo(Outcome.INVALID);
        assertThat(result.findings()).containsExactly(new VatReply.Finding("3", Outcome.INVALID, "R020", "Mangler merknad"));
    }

    @Test
    void ukjenteOgFarligeSvarBlirAldriGodkjent() throws Exception {
        String ok = new String(resource("valideringsresultat.xml"), StandardCharsets.UTF_8);
        for (String bad : List.of("", "<html/>", ok.replace("ingen avvik", "noe nytt"), ok.replace("valideringsresultat:v1", "valideringsresultat:v2"),
            ok.replace("<valideringsresultat", "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><valideringsresultat"),
            ok + " ".repeat(1024 * 1024))) {
            assertThatThrownBy(() -> VatReply.validation(bytes(bad))).isInstanceOf(UnreadableReply.class);
        }
    }

    @Test
    void leserBetalingenBareForRiktigForetakOgTermin() throws Exception {
        String xml = new String(resource("betalingsinformasjon.xml"), StandardCharsets.UTF_8);
        validate("skattemeldingformerverdiavgift.betalingsinformasjon.v1.0", xml);
        assertThat(VatReply.payment(bytes(xml), ORG, 2022, 1)).isEqualTo(new VatReply.PaymentInfo(
            "50267437/55604b08-1690-4a8d-bf6b-95c11dc40c58", "99999999999999", BigDecimal.ZERO, "Skatteetaten",
            LocalDate.of(2021, 5, 21), "12345678903"));
        assertThatThrownBy(() -> VatReply.payment(bytes(xml), "910122975", 2022, 1)).isInstanceOf(UnreadableReply.class);
        assertThatThrownBy(() -> VatReply.payment(bytes(xml), ORG, 2023, 1)).isInstanceOf(UnreadableReply.class);
        assertThatThrownBy(() -> VatReply.payment(bytes(xml), ORG, 2022, 2)).isInstanceOf(UnreadableReply.class);
        assertThatThrownBy(() -> VatReply.payment(bytes(xml), ORG, 2022, 0)).isInstanceOf(UnreadableReply.class);
        for (String bad : List.of(xml.replace("12345678903", "12345678904"), xml.replace("99999999999999", "abc"),
            xml.replace("<beloep>0<", "<beloep>mye<"), xml.replace("2021-05-21", "snart"))) {
            assertThatThrownBy(() -> VatReply.payment(bytes(bad), ORG, 2022, 1)).isInstanceOf(UnreadableReply.class);
        }
    }

    /** Alt som lages her, kontrolleres mot skjemaet */
    private static String message(int term, Map<String, Remark> remarks, VatReturns.DeliveredLine... lines) throws Exception {
        String xml = new String(VatMessage.message(new VatMessage.Content(ORG, 2026, term, "referanse", "test", List.of(lines), remarks)),
            StandardCharsets.UTF_8);
        validate("skattemeldingformerverdiavgift.v1.0", xml);
        return xml;
    }

    private static void validate(String schema, String xml) throws Exception {
        SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(VatMessageTest.class.getResource(PREFIX + schema + ".xsd"))
            .newValidator().validate(new StreamSource(new ByteArrayInputStream(bytes(xml))));
    }

    private static VatReturns.DeliveredLine line(String code, int base, int vat) {
        return new VatReturns.DeliveredLine(code, BigDecimal.valueOf(base), BigDecimal.valueOf(vat));
    }

    private static String value(Element parent, String name) {
        var nodes = parent.getElementsByTagName(name);
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent();
    }

    private static byte[] resource(String name) throws IOException {
        try (var in = VatMessageTest.class.getResourceAsStream("/mva/" + name)) {
            return in.readAllBytes();
        }
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
