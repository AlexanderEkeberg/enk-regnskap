package no.aeregnskap.accounting;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Bilag som er kommet inn, men ikke bokført. Modulen som eier bilagene leverer dem, så hovedboken ikke trenger å kjenne til dem.
 * Kalles med foretaket satt.
 */
public interface UnpostedDocuments {

    /** @param date bilagsdatoen, eller null når den ikke er lest av ennå */
    record Item(UUID id, String name, LocalDate date) {
    }

    /** Bilag med dato i perioden, og bilag uten dato som kom inn etter at perioden startet. */
    List<Item> between(LocalDate from, LocalDate to);
}
