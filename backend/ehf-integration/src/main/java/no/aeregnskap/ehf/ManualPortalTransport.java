package no.aeregnskap.ehf;

import no.aeregnskap.invoicing.InvoiceDeliveryException;

/**
 * Reserve når ingen API-transport er tilgjengelig: fakturaen merkes «Send selv», og brukeren laster ned
 * EHF-filen og laster den opp i en gratis portal.
 */
class ManualPortalTransport implements EInvoiceTransport {

    @Override
    public String displayName() {
        return "Manuell opplasting i portal";
    }

    @Override
    public boolean recipientExists(String participantId) {
        return true;
    }

    @Override
    public Receipt send(Document document) throws InvoiceDeliveryException {
        throw InvoiceDeliveryException.manual(
            "Automatisk EHF-sending er slått av. Last ned EHF-filen og last den opp i en EHF-portal.");
    }
}
