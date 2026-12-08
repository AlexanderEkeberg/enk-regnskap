package no.aeregnskap.shared;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Optional;

/**
 * MVA-koder for salg etter SAF-T-standardkodene, med salgskonto og konto for utgående MVA (NS 4102).
 * «Unntatt» ({@link #EXEMPT}) og «0 %» ({@link #ZERO}) er to forskjellige ting og bokføres ulikt:
 * 0 % er avgiftspliktig omsetning med sats null (konto 3100), unntatt er utenfor MVA-loven (konto 3200).
 */
public enum VatCode {
    HIGH("3", new BigDecimal("25"), "3000", "2700", "25 %"),
    MEDIUM("31", new BigDecimal("15"), "3000", "2701", "15 %"),
    LOW("33", new BigDecimal("12"), "3000", "2702", "12 %"),
    ZERO("5", BigDecimal.ZERO, "3100", null, "0 % (fritatt)"),
    EXEMPT("6", BigDecimal.ZERO, "3200", null, "Unntatt");

    private final String code;
    private final BigDecimal ratePercent;
    private final String revenueAccount;
    private final String outputVatAccount;
    private final String label;

    VatCode(String code, BigDecimal ratePercent, String revenueAccount, String outputVatAccount, String label) {
        this.code = code;
        this.ratePercent = ratePercent;
        this.revenueAccount = revenueAccount;
        this.outputVatAccount = outputVatAccount;
        this.label = label;
    }

    /** SAF-T-koden, f.eks. «3». Lagres i databasen. */
    public String code() {
        return code;
    }

    public BigDecimal ratePercent() {
        return ratePercent;
    }

    public String revenueAccount() {
        return revenueAccount;
    }

    /** Konto for utgående MVA, eller tom for 0 % og unntatt. */
    public Optional<String> outputVatAccount() {
        return Optional.ofNullable(outputVatAccount);
    }

    public String label() {
        return label;
    }

    public static Optional<VatCode> fromCode(String code) {
        return Arrays.stream(values()).filter(v -> v.code.equals(code)).findFirst();
    }
}
