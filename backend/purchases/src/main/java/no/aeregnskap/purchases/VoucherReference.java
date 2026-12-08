package no.aeregnskap.purchases;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.format.DateTimeParseException;
import java.util.List;

final class VoucherReference {
    private static final int[] BANK_WEIGHTS = {5, 4, 3, 2, 7, 6, 5, 4, 3, 2};
    private static final List<DateTimeFormatter> DATES = List.of(DateTimeFormatter.ISO_LOCAL_DATE,
        format("d.M.uuuu"), format("d/M/uuuu"), format("d-M-uuuu"));

    private VoucherReference() { }

    static String date(String raw) {
        if (raw == null) return null;
        for (var format : DATES) {
            try {
                var date = LocalDate.parse(raw.strip(), format);
                if (date.getYear() >= 2000 && date.getYear() <= 2100) return date.toString();
            } catch (DateTimeParseException ignored) {
                // Prøv neste datoformat.
            }
        }
        return null;
    }

    private static DateTimeFormatter format(String pattern) {
        return new DateTimeFormatterBuilder().appendPattern(pattern).toFormatter().withResolverStyle(ResolverStyle.STRICT);
    }

    static String bank(String raw) {
        if (raw == null) return null;
        var digits = raw.replaceAll("[.\\s\u00a0]", "");
        if (!digits.matches("[0-9]{11}") || digits.matches("0+")) return null;
        int sum = 0;
        for (int i = 0; i < BANK_WEIGHTS.length; i++) sum += digit(digits, i) * BANK_WEIGHTS[i];
        return (11 - sum % 11) % 11 == digit(digits, 10) ? digits : null;
    }

    static String kid(String raw) {
        if (raw == null) return null;
        var digits = raw.replaceAll("[\\s\u00a0]", "");
        if (!digits.matches("[0-9]{2,25}") || digits.matches("0+")) return null;
        int mod10 = 0;
        int mod11 = 0;
        int weight = 2;
        for (int i = digits.length() - 2; i >= 0; i--) {
            int offset = digits.length() - i;
            int d = digit(digits, i);
            int doubled = d * (offset % 2 == 0 ? 2 : 1);
            mod10 += doubled / 10 + doubled % 10;
            mod11 += d * weight;
            weight = weight == 7 ? 2 : weight + 1;
        }
        int check = digit(digits, digits.length() - 1);
        return (10 - mod10 % 10) % 10 == check || (11 - mod11 % 11) % 11 == check ? digits : null;
    }

    private static int digit(String value, int index) {
        return value.charAt(index) - '0';
    }
}
