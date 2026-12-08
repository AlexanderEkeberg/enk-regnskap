package no.aeregnskap.customers;

import java.util.UUID;

/**
 * En kunde slik andre moduler (faktura, EHF) ser den.
 *
 * @param peppolId elektronisk adresse {@code 0192:<orgnr>} for bedrifter med org.nr., ellers {@code null}
 * @param delivery {@code EHF} eller {@code EMAIL}
 */
public record CustomerInfo(UUID id, String kind, String name, String orgNumber, String email, String addressLine,
                           String postalCode, String city, String delivery, int paymentTermsDays, String reference,
                           String peppolId, boolean archived, int version) {
}
