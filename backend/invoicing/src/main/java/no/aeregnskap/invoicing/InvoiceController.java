package no.aeregnskap.invoicing;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Fakturaer for innlogget brukers foretak. Foretaket kommer aldri fra adressen eller innholdet. */
@RestController
@RequestMapping("/api/v1/invoices")
class InvoiceController {

    private final Invoices invoices;
    private final CreditNotes creditNotes;
    private final InvoiceSettings settings;
    private final IssuedInvoices issued;
    private final Payments payments;

    InvoiceController(Invoices invoices, CreditNotes creditNotes, InvoiceSettings settings, IssuedInvoices issued,
                      Payments payments) {
        this.payments = payments;
        this.invoices = invoices;
        this.creditNotes = creditNotes;
        this.settings = settings;
        this.issued = issued;
    }

    @GetMapping("/settings")
    InvoiceSettings.SettingsView settings() {
        return settings.get();
    }

    @PutMapping("/settings")
    InvoiceSettings.SettingsView saveSettings(@RequestBody InvoiceSettings.SettingsRequest request) {
        return settings.save(request);
    }

    /** Logo til PDF-fakturaen (PNG eller JPEG, maks 2 MB). Tegnes om til PNG og lagres som ny fil. */
    @PostMapping(path = "/settings/logo", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    InvoiceSettings.SettingsView uploadLogo(@org.springframework.web.bind.annotation.RequestParam("file")
                                            org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        return settings.uploadLogo(file.getOriginalFilename(), file.getBytes());
    }

    @PostMapping("/settings/logo/remove")
    InvoiceSettings.SettingsView removeLogo() {
        return settings.removeLogo();
    }

    @PostMapping(path = "/settings/letterhead", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    InvoiceSettings.SettingsView uploadLetterhead(@org.springframework.web.bind.annotation.RequestParam("file")
        org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        return settings.uploadLetterhead(file.getOriginalFilename(), file.getBytes());
    }

    @PostMapping("/settings/letterhead/remove")
    InvoiceSettings.SettingsView removeLetterhead() {
        return settings.removeLetterhead();
    }

    @GetMapping("/settings/logo")
    org.springframework.http.ResponseEntity<byte[]> logo() {
        return settings.logo()
            .map(png -> org.springframework.http.ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.IMAGE_PNG)
                .header("Cache-Control", "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(png))
            .orElseThrow(() -> no.aeregnskap.platform.web.ApiProblem.notFound("Logoen"));
    }

    /** Eksempelfaktura med dagens logo, farge og adresse */
    @GetMapping("/settings/preview")
    org.springframework.http.ResponseEntity<byte[]> preview() {
        return org.springframework.http.ResponseEntity.ok()
            .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
            .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"eksempelfaktura.pdf\"")
            .header("Cache-Control", "no-store")
            .body(settings.preview());
    }

    /** Utstedt faktura eller kreditnota som PDF */
    @GetMapping("/{id}/pdf")
    org.springframework.http.ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        IssuedInvoice invoice = invoices.inCompany(companyId -> issued.find(id)
            .orElseThrow(() -> no.aeregnskap.platform.web.ApiProblem.notFound("Fakturaen")));
        byte[] pdf;
        try {
            pdf = InvoicePdf.render(invoice);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Kunne ikke lage PDF", e);
        }
        return org.springframework.http.ResponseEntity.ok()
            .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
            .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + InvoicePdf.filename(invoice) + "\"")
            .header("Cache-Control", "no-store")
            .body(pdf);
    }

    @GetMapping
    List<Invoices.InvoiceSummary> list() {
        return invoices.list();
    }

    @GetMapping("/{id}")
    Invoices.InvoiceView get(@PathVariable UUID id) {
        return invoices.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Invoices.InvoiceView create(@RequestBody Invoices.DraftRequest request) {
        return invoices.createDraft(request);
    }

    @PutMapping("/{id}")
    Invoices.InvoiceView update(@PathVariable UUID id, @RequestBody Invoices.DraftRequest request) {
        return invoices.updateDraft(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        invoices.deleteDraft(id);
    }

    @PostMapping("/{id}/issue")
    Invoices.InvoiceView issue(@PathVariable UUID id, @RequestBody(required = false) Invoices.IssueRequest request) {
        return invoices.issue(id, request);
    }

    /** Lager og utsteder en kreditnota for hele eller deler av fakturaen */
    @PostMapping("/{id}/resend")
    Invoices.InvoiceView resend(@PathVariable UUID id) {
        return invoices.resend(id);
    }

    /** «Marker som betalt»: hele restbeløpet, bokført som innbetaling */
    @PostMapping("/{id}/paid")
    Invoices.InvoiceView markPaid(@PathVariable UUID id, @RequestBody(required = false) Payments.PaidRequest request) {
        return payments.markPaid(id, request);
    }

    /** Angrer siste betaling med en motpost */
    @PostMapping("/{id}/paid/undo")
    Invoices.InvoiceView undoPaid(@PathVariable UUID id) {
        return payments.undo(id);
    }

    @PostMapping("/{id}/credit")
    @ResponseStatus(HttpStatus.CREATED)
    Invoices.InvoiceView credit(@PathVariable UUID id, @RequestBody CreditNotes.CreditRequest request) {
        return creditNotes.credit(id, request);
    }
}
