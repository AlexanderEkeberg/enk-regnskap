package no.aeregnskap.accounting;

import java.util.UUID;

/** En bokført post: id og bilagsnummer i årets serie (f.eks. 2026-7). */
public record PostedEntry(UUID id, int fiscalYear, int entryNumber) {

    public String reference() {
        return fiscalYear + "-" + entryNumber;
    }
}
