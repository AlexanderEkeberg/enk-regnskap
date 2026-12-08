package no.aeregnskap.invoicing;

/**
 * Sender en utstedt faktura (EHF i B7, e-post med PDF i B6). Kalles fra outbox-jobben med foretaket satt.
 * Må tåle å bli kalt flere ganger for samme faktura.
 */
public interface InvoiceSender {

    /** {@code EHF} eller {@code EMAIL} */
    String channel();

    /** @return transportens referanse til forsendelsen */
    String send(IssuedInvoice invoice) throws Exception;
}
