package no.aeregnskap.purchases;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class SupplierMatchTest {

    private static final UUID OFFICE = UUID.randomUUID();
    private static final UUID PERSON = UUID.randomUUID();
    private static final SupplierMatch KNOWN = new SupplierMatch(List.of(
        new SupplierMatch.Known(OFFICE, "Kontor AS", "999000029", "12345678903", "faktura@kontor.example"),
        new SupplierMatch.Known(PERSON, "Ola Nordmann", null, null, "Ola@gmail.com")));

    @Test
    void kjentAvsenderErSammeAdresseEllerSammeEgetDomene() {
        assertThat(KNOWN.knowsSender("faktura@kontor.example")).isTrue();
        assertThat(KNOWN.knowsSender("noreply@kontor.example")).isTrue();
        assertThat(KNOWN.knowsSender("ola@gmail.com")).isTrue();
        assertThat(KNOWN.knowsSender("kari@gmail.com")).isFalse();
        assertThat(KNOWN.knowsSender("x@annet.no")).isFalse();
        assertThat(KNOWN.knowsSender(null)).isFalse();
    }

    @Test
    void orgNrAvgjorForKontoAvsenderOgNavn() {
        assertThat(KNOWN.find(read(Map.of("supplierOrg", "999000029")), "post@fakturatjeneste.no")).isEqualTo(OFFICE);
        assertThat(KNOWN.find(read(Map.of("bankAccount", "12345678903")), null)).isEqualTo(OFFICE);
        assertThat(KNOWN.find(read(Map.of("supplierName", "ola nordmann")), null)).isEqualTo(PERSON);
        assertThat(KNOWN.find(read(Map.of()), "ola@gmail.com")).isEqualTo(PERSON);
        // Et annet org.nr. er en annen leverandør, selv om avsender og konto er kjent
        assertThat(KNOWN.find(read(Map.of("supplierOrg", "999000045", "bankAccount", "12345678903")), "faktura@kontor.example")).isNull();
        assertThat(KNOWN.find(read(Map.of()), "x@annet.no")).isNull();
    }

    private static VoucherSuggestion read(Map<String, String> values) {
        var fields = new HashMap<String, VoucherSuggestion.Field>();
        values.forEach((k, v) -> fields.put(k, new VoucherSuggestion.Field(v, "CHECK")));
        return new VoucherSuggestion("PDF", fields, List.of(), List.of());
    }
}
