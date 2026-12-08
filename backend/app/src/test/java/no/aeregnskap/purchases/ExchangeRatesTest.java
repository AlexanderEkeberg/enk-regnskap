package no.aeregnskap.purchases;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class ExchangeRatesTest {

    private static final String HEADER = "FREQ;Frequency;BASE_CUR;Base Currency;QUOTE_CUR;Quote Currency;TENOR;Tenor;DECIMALS;CALCULATED;UNIT_MULT;Unit Multiplier;COLLECTION;Collection Indicator;TIME_PERIOD;OBS_VALUE\n";

    /** Svar fra data.norges-bank.no 8.12.2026 */
    @Test
    void leserSvaretOgTarHensynTilKursPer100() {
        String csv = HEADER
            + "B;Business;USD;US dollar;NOK;Norwegian krone;SP;Spot;4;false;0;Units;C;ECB concertation time 14:15 CET;2026-12-01;9.7977\n"
            + "B;Business;SEK;Swedish krona;NOK;Norwegian krone;SP;Spot;2;false;2;Hundreds;C;ECB concertation time 14:15 CET;2026-12-01;95.45\n";
        var usd = ExchangeRates.parse(csv, "USD");
        assertThat(usd).singleElement().satisfies(r -> {
            assertThat(r.date()).isEqualTo(LocalDate.of(2026, 12, 1));
            assertThat(r.kroner(new BigDecimal("18.00"))).isEqualByComparingTo("176.36");
        });
        assertThat(ExchangeRates.parse(csv, "SEK").getFirst().kroner(new BigDecimal("1000"))).isEqualByComparingTo("954.50");
    }

    @Test
    void etUkjentSvarGirIngenKurs() {
        assertThat(ExchangeRates.parse("", "USD")).isEmpty();
        assertThat(ExchangeRates.parse(HEADER, "USD")).isEmpty();
        assertThatThrownBy(() -> ExchangeRates.parse("<html>feil</html>", "USD")).isInstanceOf(IllegalArgumentException.class);
    }
}
