package no.aeregnskap.purchases;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Forslag til kontroll. Disse verdiene bokføres aldri av avlesingen.
 *
 * <p>Sikkerheten for et felt: {@code STRUCTURED} fra EHF, {@code VERIFIED} når kontrollsiffer eller regnestykke stemmer,
 * {@code CHECK} når brukeren må sammenligne, {@code UNCERTAIN} ved flere svar og {@code MISSING} når det ikke ble funnet.
 */
record VoucherSuggestion(String source, VoucherKind kind, Map<String, Field> fields, List<Row> lines, List<String> warnings) {
    record Field(String value, String confidence) {
        static final Field MISSING = new Field(null, "MISSING");
        static final Field UNCERTAIN = new Field(null, "UNCERTAIN");
    }

    record Row(String description, BigDecimal net, BigDecimal gross, int vatRate, BigDecimal vatAmount) { }

    VoucherSuggestion(String source, Map<String, Field> fields, List<Row> lines, List<String> warnings) {
        this(source, VoucherKind.UNSURE, fields, lines, warnings);
    }

    static VoucherSuggestion unavailable(String source, String warning) {
        return new VoucherSuggestion(source, Map.of(), List.of(), List.of(warning));
    }

    VoucherSuggestion as(VoucherKind other) {
        return new VoucherSuggestion(source, other, fields, lines, warnings);
    }

    String value(String key) {
        var field = fields.get(key);
        return field == null ? null : field.value();
    }
}
