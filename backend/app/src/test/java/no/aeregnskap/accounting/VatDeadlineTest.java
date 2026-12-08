package no.aeregnskap.accounting;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class VatDeadlineTest {

    @Test
    void fristenFlyttesForHelgOgHelligdag() {
        assertThat(VatDeadline.of(2026, 1)).isEqualTo(LocalDate.of(2026, 4, 10));
        assertThat(VatDeadline.of(2026, 3)).isEqualTo(LocalDate.of(2026, 8, 31));
        assertThat(VatDeadline.of(2026, 4)).as("lørdag → mandag").isEqualTo(LocalDate.of(2026, 10, 12));
        assertThat(VatDeadline.of(2026, 6)).isEqualTo(LocalDate.of(2027, 2, 10));
        assertThat(VatDeadline.of(2023, 1)).as("2. påskedag").isEqualTo(LocalDate.of(2023, 4, 11));
        assertThat(VatDeadline.of(2020, 1)).as("langfredag → tirsdag etter påske").isEqualTo(LocalDate.of(2020, 4, 14));
        assertThat(VatDeadline.of(2030, 2)).as("2. pinsedag").isEqualTo(LocalDate.of(2030, 6, 11));
    }

    @Test
    void årsterminHarFrist10Mars() {
        assertThat(VatDeadline.of(2026, 0)).isEqualTo(LocalDate.of(2027, 3, 10));
        assertThat(VatDeadline.of(2028, 0)).as("lørdag → mandag").isEqualTo(LocalDate.of(2029, 3, 12));
    }

    @Test
    void påskedagen() {
        assertThat(VatDeadline.easter(2024)).isEqualTo(LocalDate.of(2024, 3, 31));
        assertThat(VatDeadline.easter(2025)).isEqualTo(LocalDate.of(2025, 4, 20));
        assertThat(VatDeadline.easter(2026)).isEqualTo(LocalDate.of(2026, 4, 5));
        assertThat(VatDeadline.easter(2038)).isEqualTo(LocalDate.of(2038, 4, 25));
    }
}
