package no.aeregnskap.shared;

import java.util.Optional;

/** Norsk organisasjonsnummer: 9 sifre med kontrollsiffer (modulus 11). */
public final class OrgNumber {

    private static final int[] WEIGHTS = {3, 2, 7, 6, 5, 4, 3, 2};

    private OrgNumber() {
    }

    /** Fjerner mellomrom og sjekker kontrollsifferet. Tom hvis nummeret ikke er gyldig. */
    public static Optional<String> normalize(String input) {
        if (input == null) {
            return Optional.empty();
        }
        String digits = input.replace(" ", "").replace(" ", "");
        if (!digits.matches("[0-9]{9}")) {
            return Optional.empty();
        }
        int sum = 0;
        for (int i = 0; i < 8; i++) {
            sum += (digits.charAt(i) - '0') * WEIGHTS[i];
        }
        int check = (11 - sum % 11) % 11;
        return check == 10 || check != digits.charAt(8) - '0' ? Optional.empty() : Optional.of(digits);
    }
}
