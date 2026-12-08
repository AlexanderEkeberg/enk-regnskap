package no.aeregnskap.ehf;

import java.util.UUID;

/**
 * Sender EHF-dokumenter til Peppol-nettverket via et aksesspunkt. Generatoren og regnskapet avhenger aldri
 * av leverandørens egne modeller.
 */
interface EInvoiceTransport {

    /** Navnet som vises i Innstillinger, f.eks. «Recommand (demo)» */
    String displayName();

    /** Om mottakeren kan ta imot EHF i Peppol-nettverket */
    boolean recipientExists(String participantId) throws Exception;

    /**
     * Sender dokumentet. Må tåle at samme {@code idempotencyKey} sendes flere ganger uten å levere to ganger.
     *
     * @throws no.aeregnskap.invoicing.InvoiceDeliveryException når sendingen ikke gikk
     */
    Receipt send(Document document) throws Exception;

    record Document(UUID idempotencyKey, String documentType, String senderId, String recipientId, String xml) {
    }

    /** @param reference transportens id for sendingen; {@code delivered} = mottakers aksesspunkt har kvittert */
    record Receipt(String reference, boolean delivered) {
    }
}
