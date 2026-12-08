package no.aeregnskap.identity.internal;

/** Hvor langt innloggingen har kommet i denne økten. */
public enum AuthStage {
    /** Passordet er riktig; venter på TOTP eller gjenopprettingskode. Gyldig i 5 minutter. */
    SECOND_FACTOR,
    /** E-post bekreftet (eller passord riktig), men to-trinns innlogging er ikke satt opp ennå. */
    SETUP,
    /** Lenke og engangskode er riktige etter at alt er mistet. Gir bare tilgang til å lage ny innlogging. Gyldig i 30 minutter. */
    RECOVERY,
    /** Fullt innlogget. */
    FULL
}
