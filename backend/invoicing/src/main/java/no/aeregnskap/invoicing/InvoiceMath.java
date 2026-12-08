package no.aeregnskap.invoicing;

import java.math.BigDecimal;
import java.math.RoundingMode;

import no.aeregnskap.shared.VatCode;

/** Beløp per linje: avrundes «half up» til øre, og MVA beregnes per linje (aldri flyttall). */
final class InvoiceMath {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private InvoiceMath() {
    }

    static BigDecimal net(BigDecimal quantity, BigDecimal unitPrice) {
        return quantity.multiply(unitPrice).setScale(2, RoundingMode.HALF_UP);
    }

    /** Antall × pris × (1 − rabatt/100), avrundet én gang til øre */
    static BigDecimal net(BigDecimal quantity, BigDecimal unitPrice, BigDecimal discountPercent) {
        if (discountPercent == null || discountPercent.signum() == 0) {
            return net(quantity, unitPrice);
        }
        return quantity.multiply(unitPrice).multiply(HUNDRED.subtract(discountPercent)).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }

    static BigDecimal vat(BigDecimal net, VatCode code) {
        return net.multiply(code.ratePercent()).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }
}
