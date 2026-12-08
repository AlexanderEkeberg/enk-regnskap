package no.aeregnskap.invoicing;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.platform.outbox.Outbox;
import no.aeregnskap.platform.outbox.OutboxHandler;
import no.aeregnskap.platform.outbox.OutboxMessage;

/**
 * Sender utstedte fakturaer fra outboxen. Finnes det ingen sender for kanalen ennå,
 * merkes forsendelsen «MANUAL» så brukeren ser at fakturaen må sendes selv.
 *
 * <p>Feiler sendingen, lagres status «FAILED» med en melding til brukeren, og et nytt forsøk legges i outboxen
 * med økende ventetid (maks {@value #MAX_ATTEMPTS} forsøk). Hendelsen selv regnes som behandlet, så feilen
 * blir stående synlig i stedet for å rulles tilbake.
 */
@Component
class InvoiceDeliveryJob implements OutboxHandler {

    static final int MAX_ATTEMPTS = 6;
    private static final Logger log = LoggerFactory.getLogger(InvoiceDeliveryJob.class);
    private static final String TECHNICAL = "Sendingen feilet av en teknisk årsak.";

    private final JdbcClient jdbc;
    private final CompanyContext context;
    private final IssuedInvoices issued;
    private final AuditLog audit;
    private final Outbox outbox;
    private final Map<String, InvoiceSender> senders;

    InvoiceDeliveryJob(JdbcClient jdbc, CompanyContext context, IssuedInvoices issued, AuditLog audit, Outbox outbox,
                       List<InvoiceSender> senders) {
        this.jdbc = jdbc;
        this.context = context;
        this.issued = issued;
        this.audit = audit;
        this.outbox = outbox;
        this.senders = senders.stream().collect(Collectors.toMap(InvoiceSender::channel, Function.identity()));
    }

    @Override
    public String eventType() {
        return Invoices.ISSUED_EVENT;
    }

    @Override
    public void handle(OutboxMessage message) {
        UUID companyId = message.companyId();
        UUID invoiceId = UUID.fromString(message.aggregateId());
        context.enterForJob(companyId);
        var rows = jdbc.sql("SELECT channel, status, attempts FROM invoice_deliveries WHERE invoice_id = ? FOR UPDATE")
            .param(invoiceId).query().listOfRows();
        if (rows.isEmpty() || "SENT".equals(rows.get(0).get("status"))) {
            return;
        }
        String channel = (String) rows.get(0).get("channel");
        int attempt = (Integer) rows.get(0).get("attempts") + 1;
        InvoiceSender sender = senders.get(channel);
        if (sender == null) {
            jdbc.sql("UPDATE invoice_deliveries SET status = 'MANUAL', updated_at = now() WHERE invoice_id = ?")
                .param(invoiceId).update();
            return;
        }
        String reference;
        try {
            reference = sender.send(issued.find(invoiceId).orElseThrow());
        } catch (InvoiceDeliveryException e) {
            failed(companyId, invoiceId, channel, attempt, e.kind(), e.getMessage(), e.getCause() == null ? e : e.getCause());
            return;
        } catch (Exception e) {
            failed(companyId, invoiceId, channel, attempt, InvoiceDeliveryException.Kind.RETRY, TECHNICAL, e);
            return;
        }
        jdbc.sql("""
            UPDATE invoice_deliveries SET status = 'SENT', attempts = ?, transport_ref = ?, last_error = NULL,
                   next_attempt_at = NULL, sent_at = now(), updated_at = now(),
                   -- Recommand gir kvittering senere (levert/feilet); til da venter vi
                   confirmation = CASE WHEN ? LIKE 'recommand:%' THEN 'PENDING' END
            WHERE invoice_id = ?""").params(attempt, reference, reference, invoiceId).update();
        attempt(invoiceId, companyId, channel, "SENT", reference, null);
        audit.record(AuditEvent.of("INVOICE_SENT").company(companyId).detail("invoiceId", invoiceId.toString())
            .detail("channel", channel));
    }

    private void failed(UUID companyId, UUID invoiceId, String channel, int attempt, InvoiceDeliveryException.Kind kind,
                        String userMessage, Throwable cause) {
        String message = userMessage.length() > 500 ? userMessage.substring(0, 500) : userMessage;
        if (kind == InvoiceDeliveryException.Kind.MANUAL) {
            jdbc.sql("""
                UPDATE invoice_deliveries SET status = 'MANUAL', attempts = ?, last_error = ?, next_attempt_at = NULL,
                       updated_at = now() WHERE invoice_id = ?""").params(attempt, message, invoiceId).update();
            attempt(invoiceId, companyId, channel, "MANUAL", null, message);
            return;
        }
        boolean again = kind == InvoiceDeliveryException.Kind.RETRY && attempt < MAX_ATTEMPTS;
        Duration wait = backoff(attempt);
        jdbc.sql("""
            UPDATE invoice_deliveries SET status = 'FAILED', attempts = ?, last_error = ?,
                   next_attempt_at = CASE WHEN ? THEN now() + ?::interval END, updated_at = now()
            WHERE invoice_id = ?""").params(attempt, message, again, wait.toSeconds() + " seconds", invoiceId).update();
        attempt(invoiceId, companyId, channel, "FAILED", null, message);
        audit.record(AuditEvent.of("INVOICE_SEND_FAILED").company(companyId).detail("invoiceId", invoiceId.toString())
            .detail("channel", channel).detail("attempt", String.valueOf(attempt)));
        // Bare type og id-er i loggen, aldri innhold eller beløp
        log.warn("Sending feilet: kanal={} faktura={} forsøk={} nytt_forsøk={} feiltype={}", channel, invoiceId, attempt,
            again, cause.getClass().getSimpleName());
        if (again) {
            outbox.publishAfter(Invoices.ISSUED_EVENT, invoiceId.toString(), companyId,
                "{\"invoiceId\":\"" + invoiceId + "\"}", wait);
        }
    }

    private void attempt(UUID invoiceId, UUID companyId, String channel, String outcome, String reference, String error) {
        jdbc.sql("""
            INSERT INTO invoice_delivery_attempts (invoice_id, company_id, channel, outcome, transport_ref, error)
            VALUES (?, ?, ?, ?, ?, ?)""").params(invoiceId, companyId, channel, outcome, reference, error).update();
    }

    /** 1, 5, 15, 30 og 60 minutter */
    static Duration backoff(int attempt) {
        return Duration.ofMinutes(switch (attempt) {
            case 1 -> 1;
            case 2 -> 5;
            case 3 -> 15;
            case 4 -> 30;
            default -> 60;
        });
    }
}
