package no.aeregnskap.identity;

/**
 * Krever at brukeren nylig har bekreftet at det er hen, med passkey eller passord og kode.
 * Brukes før endringer og uttrekk som kan misbrukes hvis noen får tak i en åpen økt.
 */
public interface IdentityConfirmation {

    /** Avviser forespørselen med {@code STEP_UP_REQUIRED} når bekreftelsen mangler eller er for gammel. */
    void require();
}
