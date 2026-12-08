package no.aeregnskap.invoicing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * En utstedt faktura eller kreditnota med alt som trengs for PDF og EHF. Beløp i kroner med to desimaler,
 * alltid positive; {@code kind} sier om det er en kreditnota.
 *
 * @param kind          {@code INVOICE} eller {@code CREDIT_NOTE}
 * @param deliveryPlace hvor tjenesten ble levert, {@code null} betyr kundens adresse
 * @param creditsNumber nummeret på fakturaen en kreditnota gjelder, ellers {@code null}
 */
public record IssuedInvoice(UUID id, String kind, String number, String creditsNumber, String creditReason,
                            Seller seller, LocalDate issueDate, LocalDate dueDate, LocalDate deliveryDate, String deliveryPlace, String delivery,
                            String buyerReference, String note, UUID customerId, String customerName,
                            String customerOrgNumber, String customerEmail, String customerAddress,
                            Address customerPostalAddress, BigDecimal subtotal, BigDecimal vatTotal, BigDecimal total, List<Line> lines) {

    public IssuedInvoice {
        lines = List.copyOf(lines);
    }

    /**
     * Selgeren slik den var da dokumentet ble utstedt. {@code bankAccount} er 11 sifre.
     * {@code postalAddress} er strukturert (mangler på fakturaer utstedt før EHF kom).
     * {@code businessRegistered}: registrert i Foretaksregisteret, så «Foretaksregisteret» skal stå på dokumentet.
     * {@code accentColor} («#RRGGBB») og {@code logoPng} er utseendet på PDF-en; begge kan mangle.
     */
    public record Seller(String name, String orgNumber, boolean vatRegistered, String address, String bankAccount,
                         String email, String phone, Address postalAddress, boolean businessRegistered,
                         String accentColor, byte[] logoPng, InvoiceLayout layout, byte[] letterheadPdf,
                         String swift, String ourReference) {
    }

    /** Strukturert adresse. Alle feltene kan mangle. Land er alltid Norge. */
    public record Address(String line, String postalCode, String city) {

        public boolean isEmpty() {
            return line == null && postalCode == null && city == null;
        }
    }

    public record Line(int lineNumber, String description, BigDecimal quantity, String unit, BigDecimal unitPrice,
                       String vatCode, BigDecimal netAmount, BigDecimal vatAmount, BigDecimal discountPercent) {

        /** Rabatten i kroner: antall × pris minus nettobeløpet. Null uten rabatt. */
        public BigDecimal discountAmount() {
            return quantity.multiply(unitPrice).setScale(2, java.math.RoundingMode.HALF_UP).subtract(netAmount);
        }

        public boolean hasDiscount() {
            return discountPercent != null && discountPercent.signum() > 0;
        }
    }
}
