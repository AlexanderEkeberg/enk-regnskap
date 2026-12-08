package no.aeregnskap.ehf;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import no.aeregnskap.invoicing.IssuedInvoice;

/** EHF-filen slik den ble (eller blir) sendt. Kalles i en transaksjon der foretaket er satt (RLS). */
@Component
class EhfDocuments {

    private final JdbcClient jdbc;

    EhfDocuments(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    Optional<String> stored(UUID invoiceId) {
        return jdbc.sql("SELECT xml FROM ehf_documents WHERE invoice_id = ?").param(invoiceId).query(String.class).optional();
    }

    /** Lagret fil, eller en ny som lagres. Nye forsøk sender derfor nøyaktig samme dokument. */
    @Transactional(propagation = Propagation.MANDATORY)
    String storedOrCreate(IssuedInvoice invoice) {
        Optional<String> existing = stored(invoice.id());
        if (existing.isPresent()) {
            return existing.get();
        }
        String xml = UblWriter.write(invoice);
        jdbc.sql("""
            INSERT INTO ehf_documents (invoice_id, company_id, document_type, recipient, xml, sha256)
            VALUES (?, current_company_id(), ?, ?, ?, ?)
            ON CONFLICT (invoice_id) DO NOTHING""")
            .params(invoice.id(), invoice.kind(), UblWriter.recipient(invoice), xml, DemoRecommandTransport.sha256(xml))
            .update();
        return stored(invoice.id()).orElseThrow();
    }
}
