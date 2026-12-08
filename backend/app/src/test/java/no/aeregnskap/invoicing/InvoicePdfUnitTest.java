package no.aeregnskap.invoicing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class InvoicePdfUnitTest {

    @Test
    void enhetenBøyesEtterAntallet() {
        assertThat(InvoicePdf.unit(new BigDecimal("1.00"), "time")).isEqualTo("time");
        assertThat(InvoicePdf.unit(new BigDecimal("10"), "time")).isEqualTo("timer");
        assertThat(InvoicePdf.unit(new BigDecimal("1.5"), "måned")).isEqualTo("måneder");
        assertThat(InvoicePdf.unit(new BigDecimal("2"), "dag")).isEqualTo("dager");
        assertThat(InvoicePdf.unit(new BigDecimal("2"), "stk")).isEqualTo("stk");
    }
}
