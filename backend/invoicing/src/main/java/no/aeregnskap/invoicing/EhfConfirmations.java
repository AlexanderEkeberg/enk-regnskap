package no.aeregnskap.invoicing;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.connections.CompanyEhf;
import no.aeregnskap.connections.EhfDeliveryUpdate;
import no.aeregnskap.platform.ScheduledJobs;

/**
 * Kvittering for EHF sendt via Recommand: levert eller feilet. Kommer som webhook fra Recommand, og en jobb spør
 * Recommand hvert 10. minutt om sendinger som fortsatt venter (de siste 14 dagene). Vi gjetter aldri: uten svar
 * står sendingen som «venter på kvittering».
 */
@Component
class EhfConfirmations {

    static final String JOB = "ehf-confirmations";
    private static final Logger log = LoggerFactory.getLogger(EhfConfirmations.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final CompanyContext context;
    private final CompanyEhf companyEhf;
    private final AuditLog audit;
    private final ScheduledJobs jobs;
    private final no.aeregnskap.platform.mail.Mailer mailer;
    private final String publicUrl;

    EhfConfirmations(JdbcClient jdbc, TransactionTemplate transaction, CompanyContext context, CompanyEhf companyEhf,
                     AuditLog audit, ScheduledJobs jobs, no.aeregnskap.platform.mail.Mailer mailer,
                     @org.springframework.beans.factory.annotation.Value("${regnskap.public-url:}") String publicUrl) {
        this.mailer = mailer;
        this.publicUrl = publicUrl == null ? "" : publicUrl.strip().replaceAll("/+$", "");
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.context = context;
        this.companyEhf = companyEhf;
        this.audit = audit;
        this.jobs = jobs;
        jobs.register(JOB, "Hent EHF-kvitteringer fra Recommand", "hvert 10. minutt", Duration.ofMinutes(10), this::checkAll);
    }

    /** Ny status fra Recommand (webhook eller jobben). Kjører i transaksjonen der foretaket er satt. */
    @EventListener
    void on(EhfDeliveryUpdate update) {
        // En endelig status (levert/feilet) overskrives aldri av «venter»
        var rows = jdbc.sql("""
            UPDATE invoice_deliveries SET confirmation = ?, confirmation_error = ?, confirmation_checked_at = now(),
                   confirmation_at = CASE WHEN ? = 'PENDING' THEN confirmation_at ELSE now() END, updated_at = now()
            WHERE transport_ref = ? AND channel = 'EHF' AND confirmation IS DISTINCT FROM ?
              AND NOT (? = 'PENDING' AND confirmation IN ('DELIVERED', 'FAILED'))
            RETURNING invoice_id, company_id""")
            .params(update.status(), "FAILED".equals(update.status()) ? update.error() : null, update.status(),
                update.reference(), update.status(), update.status())
            .query().listOfRows();
        for (var row : rows) {
            if (!"PENDING".equals(update.status())) {
                audit.record(AuditEvent.of("DELIVERED".equals(update.status()) ? "INVOICE_EHF_DELIVERED" : "INVOICE_EHF_NOT_DELIVERED")
                    .company((UUID) row.get("company_id")).detail("invoiceId", row.get("invoice_id").toString()));
            }
            if ("FAILED".equals(update.status())) {
                notifyOwner((UUID) row.get("invoice_id"), update.error());
            }
        }
    }

    /** E-post til eieren: fakturaen kom ikke fram, så kunden har den ikke. Sendes én gang per endring. */
    private void notifyOwner(UUID invoiceId, String error) {
        String email = jdbc.sql("SELECT company_owner_email()").query(String.class).optional().orElse(null);
        var invoice = jdbc.sql("SELECT kind, fiscal_year, invoice_number, customer_name FROM invoices WHERE id = ?").param(invoiceId)
            .query().singleRow();
        if (email == null) {
            return;
        }
        String number = Invoices.display((String) invoice.get("kind"), (Integer) invoice.get("fiscal_year"),
            (Integer) invoice.get("invoice_number"));
        String what = "CREDIT_NOTE".equals(invoice.get("kind")) ? "Kreditnotaen" : "Fakturaen";
        String link = publicUrl.isEmpty() ? "" : "\n\nÅpne fakturaen: " + publicUrl + "/fakturaer/" + invoiceId;
        mailer.send(email, "EHF ble ikke levert: " + number,
            "Hei!\n\n" + what + " " + number + " til " + invoice.get("customer_name") + " ble sendt som EHF, men kom ikke fram "
                + "til kundens system.\n\nÅrsak fra Recommand: " + (error == null ? "ikke oppgitt" : error) + "\n\n"
                + "Kunden har altså ikke fått den. Send den på e-post fra fakturaen i AE Regnskap, eller kontakt kunden."
                + link + "\n\nHilsen AE Regnskap\n");
    }

    @Scheduled(fixedDelayString = "${regnskap.ehf.confirmation-interval:10m}", initialDelayString = "3m")
    void scheduled() {
        jobs.run(JOB);
    }

    String checkAll() {
        List<UUID> companies = jdbc.sql("SELECT * FROM ehf_pending_confirmations()").query(UUID.class).list();
        int checked = 0;
        for (UUID company : companies) {
            try {
                checked += check(company);
            } catch (RuntimeException e) {
                log.info("EHF-kvittering for et foretak feilet: feiltype={}", e.getClass().getSimpleName());
            }
        }
        return companies.size() + " foretak, " + checked + " sendinger sjekket";
    }

    /** Spør Recommand om sendinger som venter. Høyst 20 per foretak og runde. */
    int check(UUID company) {
        Integer n = transaction.execute(tx -> {
            context.enterForJob(company);
            var account = companyEhf.account();
            if (account.isEmpty()) {
                return 0;
            }
            List<String> refs = jdbc.sql("""
                SELECT transport_ref FROM invoice_deliveries
                WHERE confirmation = 'PENDING' AND sent_at > now() - interval '14 days'
                  AND (confirmation_checked_at IS NULL OR confirmation_checked_at < now() - interval '5 minutes')
                ORDER BY sent_at LIMIT 20""").query(String.class).list();
            int count = 0;
            for (String ref : refs) {
                try {
                    companyEhf.refreshStatus(account.get(), company, ref);
                } catch (CompanyEhf.EhfProblem e) {
                    log.info("Kunne ikke hente EHF-status: type={}", e.kind());
                }
                jdbc.sql("UPDATE invoice_deliveries SET confirmation_checked_at = now() WHERE transport_ref = ?").param(ref).update();
                count++;
            }
            return count;
        });
        return n == null ? 0 : n;
    }
}
