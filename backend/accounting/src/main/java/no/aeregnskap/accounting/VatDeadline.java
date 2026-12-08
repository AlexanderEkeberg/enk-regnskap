package no.aeregnskap.accounting;

import java.time.DayOfWeek;
import java.time.LocalDate;

/** Fristen for MVA-meldingen. Termin 0 er hele året. */
final class VatDeadline {

    private VatDeadline() {
    }

    /** En måned og ti dager etter terminen; 3. termin har frist 31. august og årstermin 10. mars. Helg og helligdag flyttes til neste virkedag. */
    static LocalDate of(int year, int term) {
        LocalDate date = switch (term) {
            case 0 -> LocalDate.of(year + 1, 3, 10);
            case 3 -> LocalDate.of(year, 8, 31);
            default -> LocalDate.of(year, 1, 10).plusMonths(term * 2L + 1);
        };
        while (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY || movableHoliday(date)) {
            date = date.plusDays(1);
        }
        return date;
    }

    /** Skjærtorsdag, langfredag, 2. påskedag, Kristi himmelfartsdag og 2. pinsedag. De faste helligdagene treffer aldri en frist. */
    private static boolean movableHoliday(LocalDate date) {
        long days = date.toEpochDay() - easter(date.getYear()).toEpochDay();
        return days == -3 || days == -2 || days == 1 || days == 39 || days == 50;
    }

    /** Første påskedag i den gregorianske kalenderen (Meeus/Jones/Butcher). */
    static LocalDate easter(int year) {
        int a = year % 19;
        int b = year / 100;
        int c = year % 100;
        int h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
        int l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int n = h + l - 7 * m + 114;
        return LocalDate.of(year, n / 31, n % 31 + 1);
    }
}
