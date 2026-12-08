package no.aeregnskap.company;

import java.util.Optional;

/** Leser enheter fra Enhetsregisteret. Kalleren validerer nummeret og tar tilgangskontrollen. */
public interface EntityRegister {

    Optional<Entry> lookup(String orgNumber);

    /**
     * @param businessRegistered registrert i Foretaksregisteret («Foretaksregisteret» skal da stå på fakturaen)
     * @param addressLine postadressen, ellers forretningsadressen. Adressen kan mangle.
     */
    record Entry(String orgNumber, String name, String legalForm, boolean vatRegistered, boolean businessRegistered,
                 String source, String addressLine, String postalCode, String city) {
    }
}
