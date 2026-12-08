package no.aeregnskap.ehf;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.invoicing.IssuedInvoice;
import no.aeregnskap.invoicing.IssuedInvoices;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

/** EHF-filen for en utstedt faktura (også reserve for manuell opplasting i portal). */
@RestController
@RequestMapping("/api/v1/invoices")
class EhfController {

    static final String FEATURE = "ehf";

    private final CompanyContext context;
    private final FeatureService features;
    private final IssuedInvoices issued;
    private final EhfDocuments documents;

    EhfController(CompanyContext context, FeatureService features, IssuedInvoices issued, EhfDocuments documents) {
        this.context = context;
        this.features = features;
        this.issued = issued;
        this.documents = documents;
    }

    @GetMapping("/{id}/ehf")
    ResponseEntity<String> ehf(@PathVariable UUID id) {
        record File(String name, String xml) {
        }
        File file = context.withApprovedCompany(companyId -> {
            if (!features.enabled("fakturering") || !features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            IssuedInvoice invoice = issued.find(id).orElseThrow(() -> ApiProblem.notFound("Fakturaen"));
            if (invoice.customerOrgNumber() == null) {
                throw ApiProblem.conflict("EHF_NEEDS_ORG_NUMBER", "Kunden har ikke organisasjonsnummer og kan ikke få EHF.");
            }
            String xml = documents.stored(id).orElseGet(() -> UblWriter.write(invoice));
            String prefix = "CREDIT_NOTE".equals(invoice.kind()) ? "EHF-kreditnota-" : "EHF-faktura-";
            return new File(prefix + invoice.number() + ".xml", xml);
        });
        return ResponseEntity.ok()
            .contentType(new MediaType("application", "xml", java.nio.charset.StandardCharsets.UTF_8))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.name() + "\"")
            .header("Cache-Control", "no-store")
            .body(file.xml());
    }
}
