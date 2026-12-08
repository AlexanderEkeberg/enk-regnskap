package no.aeregnskap.services;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * En tjeneste med fast pris eks. MVA.
 *
 * @param vatCode        SAF-T-kode («3», «31», «33», «5» eller «6»)
 * @param revenueAccount salgskonto som følger av MVA-koden (3000, 3100 eller 3200)
 */
public record ServiceInfo(UUID id, String name, String unit, BigDecimal unitPrice, String vatCode, String vatLabel,
                          String revenueAccount, boolean archived, int version) {
}
