package no.aeregnskap.connections;

/**
 * Ny leveringsstatus fra Recommand for et sendt dokument. Publiseres i en transaksjon der foretaket er satt.
 *
 * @param reference sendingens referanse, «recommand:doc_…»
 * @param status    {@code PENDING}, {@code DELIVERED} eller {@code FAILED}
 * @param error     Recommands forklaring når levering feilet
 */
public record EhfDeliveryUpdate(String reference, String status, String error) {
}
