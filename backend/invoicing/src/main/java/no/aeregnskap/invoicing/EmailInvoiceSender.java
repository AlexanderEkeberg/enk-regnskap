package no.aeregnskap.invoicing;

import org.springframework.stereotype.Component;

import no.aeregnskap.platform.mail.Mailer;

/** Sender faktura og kreditnota som PDF på e-post til kundens fakturaadresse. */
@Component
class EmailInvoiceSender implements InvoiceSender {

    private final Mailer mailer;
    private final no.aeregnskap.connections.CompanyMail companyMail;

    EmailInvoiceSender(Mailer mailer, no.aeregnskap.connections.CompanyMail companyMail) {
        this.mailer = mailer;
        this.companyMail = companyMail;
    }

    @Override
    public String channel() {
        return "EMAIL";
    }

    @Override
    public String send(IssuedInvoice invoice) throws Exception {
        if (invoice.customerEmail() == null) {
            throw new IllegalStateException("Kunden mangler e-postadresse");
        }
        boolean credit = "CREDIT_NOTE".equals(invoice.kind());
        String what = (credit ? "Kreditnota " : "Faktura ") + invoice.number();
        String text = credit
            ? "Hei!\n\nVedlagt er kreditnota " + invoice.number() + " til faktura " + invoice.creditsNumber() + ".\n\n"
                + "Med vennlig hilsen\n" + invoice.seller().name() + "\n"
            : "Hei!\n\nVedlagt er faktura " + invoice.number() + " med forfall "
                + invoice.dueDate().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")) + ".\n\n"
                + "Med vennlig hilsen\n" + invoice.seller().name() + "\n";
        String subject = what + " fra " + invoice.seller().name();
        byte[] pdf = InvoicePdf.render(invoice);
        // Fra foretakets egen e-post når den er koblet til for sending, ellers fra appens felles avsender
        if (companyMail.sendIfConnected(invoice.customerEmail(), subject, text, InvoicePdf.filename(invoice), "application/pdf", pdf)) {
            return "email-own:" + invoice.number();
        }
        mailer.sendWithAttachment(invoice.customerEmail(), subject, text,
            new Mailer.Attachment(InvoicePdf.filename(invoice), "application/pdf", pdf));
        return "email:" + invoice.number();
    }
}
