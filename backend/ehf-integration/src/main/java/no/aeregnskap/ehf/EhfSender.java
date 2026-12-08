package no.aeregnskap.ehf;

import org.springframework.stereotype.Component;

import no.aeregnskap.invoicing.InvoiceDeliveryException;
import no.aeregnskap.invoicing.InvoiceSender;
import no.aeregnskap.invoicing.IssuedInvoice;
import no.aeregnskap.platform.FeatureService;

/** Sender fakturaer og kreditnotaer til kunder med leveringsmåte EHF. Kalles fra outbox-jobben. */
@Component
class EhfSender implements InvoiceSender {

    private final EhfDocuments documents;
    private final EInvoiceTransport transport;
    private final FeatureService features;

    private final no.aeregnskap.connections.CompanyEhf companyEhf;

    EhfSender(EhfDocuments documents, EInvoiceTransport transport, FeatureService features,
              no.aeregnskap.connections.CompanyEhf companyEhf) {
        this.companyEhf = companyEhf;
        this.documents = documents;
        this.transport = transport;
        this.features = features;
    }

    private String sendOwn(no.aeregnskap.connections.CompanyEhf.Account account, String recipient, String xml)
            throws InvoiceDeliveryException {
        try {
            if (!companyEhf.recipientExists(account, recipient)) {
                throw InvoiceDeliveryException.permanent("Kunden kan ikke ta imot EHF (ikke registrert i Peppol-nettverket). "
                    + "Last ned PDF-en og send den til kunden selv.");
            }
            return companyEhf.send(account, recipient, xml).reference();
        } catch (no.aeregnskap.connections.CompanyEhf.EhfProblem e) {
            throw switch (e.kind()) {
                case RETRY -> InvoiceDeliveryException.retry(e.getMessage(), e);
                case PERMANENT -> InvoiceDeliveryException.permanent(e.getMessage());
                case RECONNECT -> InvoiceDeliveryException.manual(e.getMessage());
            };
        }
    }

    @Override
    public String channel() {
        return "EHF";
    }

    @Override
    public String send(IssuedInvoice invoice) throws Exception {
        if (!features.enabled(EhfController.FEATURE)) {
            throw InvoiceDeliveryException.manual("EHF-sending er ikke slått på ennå. Last ned PDF-en og send den til kunden selv.");
        }
        if (invoice.customerOrgNumber() == null) {
            throw InvoiceDeliveryException.permanent("Kunden mangler organisasjonsnummer og kan ikke få EHF.");
        }
        String recipient = UblWriter.recipient(invoice);
        String xml = documents.storedOrCreate(invoice);
        // Foretakets egen Recommand-konto når den er koblet til, ellers appens felles transport
        var own = companyEhf.account();
        if (own.isPresent()) {
            return sendOwn(own.get(), recipient, xml);
        }
        boolean exists;
        try {
            exists = transport.recipientExists(recipient);
        } catch (InvoiceDeliveryException e) {
            throw e;
        } catch (Exception e) {
            throw InvoiceDeliveryException.retry("Fikk ikke kontakt med Peppol-nettverket. Prøver igjen.", e);
        }
        if (!exists) {
            throw InvoiceDeliveryException.permanent("Kunden kan ikke ta imot EHF (ikke registrert i Peppol-nettverket). "
                + "Last ned PDF-en og send den til kunden selv.");
        }
        try {
            var receipt = transport.send(new EInvoiceTransport.Document(invoice.id(), invoice.kind(),
                UblWriter.NORWEGIAN_ORG + ":" + invoice.seller().orgNumber(), recipient, xml));
            return receipt.reference();
        } catch (InvoiceDeliveryException e) {
            throw e;
        } catch (Exception e) {
            throw InvoiceDeliveryException.retry("EHF-sendingen feilet hos aksesspunktet. Prøver igjen.", e);
        }
    }
}
