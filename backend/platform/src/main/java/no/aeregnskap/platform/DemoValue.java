package no.aeregnskap.platform;

/**
 * En innstilling som har en demo-verdi i starten (nøkler, adresser, eksterne tjenester).
 * Moduler registrerer en bønne av denne typen per innstilling. Appen nekter å starte med
 * {@code regnskap.environment=prod} så lenge en av dem er aktiv. Se {@code docs/demo-verdier.md}.
 *
 * @param name     innstillingen, f.eks. {@code TOTP_ENCRYPTION_KEY}
 * @param active   {@code true} når demo-verdien fortsatt er i bruk
 * @param whatToDo hva som må gjøres før produksjon
 */
public record DemoValue(String name, boolean active, String whatToDo) {
}
