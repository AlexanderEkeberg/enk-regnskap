package no.aeregnskap.invoicing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import no.aeregnskap.accounting.JournalDraft;
import no.aeregnskap.accounting.Ledger;
import no.aeregnskap.accounting.PostedEntry;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.web.ApiProblem;

/**
 * «Marker som betalt»: brukeren registrerer at kunden har betalt (ingen bankkobling, besluttet 6.12.2026).
 * Betalingen bokføres som egen post, debet 1920 Bankinnskudd og kredit 1500 Kundefordringer. Utstedte fakturaer
 * endres aldri; en angret betaling bokføres som motpost og lagres som en ny rad.
 */
@Component
class Payments {

    private final Invoices invoices;
    private final JdbcClient jdbc;
    private final Ledger ledger;

    Payments(Invoices invoices, JdbcClient jdbc, Ledger ledger) {
        this.invoices = invoices;
        this.jdbc = jdbc;
        this.ledger = ledger;
    }

    record PaidRequest(LocalDate paidOn) {
    }

    /** Hele det som står igjen (totalt minus kreditert og allerede betalt) registreres som betalt. */
    Invoices.InvoiceView markPaid(UUID invoiceId, PaidRequest request) {
        LocalDate today = LocalDate.now(Invoices.OSLO);
        LocalDate paidOn = request == null || request.paidOn() == null ? today : request.paidOn();
        if (paidOn.isAfter(today)) {
            throw ApiProblem.invalid("INVALID_PAID_ON", "Betalingsdatoen kan ikke være frem i tid.");
        }
        return invoices.inCompany(companyId -> {
            Head h = lock(invoiceId);
            if (paidOn.isBefore(h.issueDate().minusYears(1))) {
                throw ApiProblem.invalid("INVALID_PAID_ON", "Betalingsdatoen er mer enn ett år før fakturadatoen.");
            }
            BigDecimal outstanding = h.total().subtract(h.credited()).subtract(h.paid());
            if (outstanding.signum() <= 0) {
                throw ApiProblem.conflict("NOTHING_TO_PAY", "Fakturaen er allerede betalt eller kreditert.");
            }
            UUID paymentId = UUID.randomUUID();
            String text = "Innbetaling faktura " + h.number() + " " + h.customerName();
            PostedEntry entry = ledger.post(new JournalDraft(paidOn, cut(text), "PAYMENT", paymentId, List.of(
                JournalDraft.Line.debit("1920", outstanding, "Innbetaling faktura " + h.number()),
                JournalDraft.Line.credit("1500", outstanding, "Innbetaling faktura " + h.number()).customer(h.customerId()))));
            jdbc.sql("""
                INSERT INTO invoice_payments (id, company_id, invoice_id, kind, paid_on, amount, journal_entry_id, created_by)
                VALUES (?, ?, ?, 'PAYMENT', ?, ?, ?, ?)""")
                .params(paymentId, companyId, invoiceId, paidOn, outstanding, entry.id(), actor()).update();
            invoices.record("INVOICE_MARKED_PAID", companyId, invoiceId,
                Map.of("number", h.number(), "paidOn", paidOn.toString(), "journalEntry", entry.reference()));
            return invoices.view(invoiceId);
        });
    }

    /** Angrer siste betaling (feil faktura eller feil dato). Motposten får dagens dato. */
    Invoices.InvoiceView undo(UUID invoiceId) {
        return invoices.inCompany(companyId -> {
            Head h = lock(invoiceId);
            var payment = jdbc.sql("""
                SELECT p.id, p.amount FROM invoice_payments p
                WHERE p.invoice_id = ? AND p.kind = 'PAYMENT'
                  AND NOT EXISTS (SELECT 1 FROM invoice_payments r WHERE r.reverses_id = p.id)
                ORDER BY p.created_at DESC LIMIT 1""").param(invoiceId)
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getBigDecimal("amount"))).optional()
                .orElseThrow(() -> ApiProblem.conflict("NOT_PAID", "Fakturaen er ikke markert som betalt."));
            LocalDate today = LocalDate.now(Invoices.OSLO);
            UUID reversalId = UUID.randomUUID();
            BigDecimal amount = payment.getValue();
            PostedEntry entry = ledger.post(new JournalDraft(today, cut("Angret innbetaling faktura " + h.number() + " " + h.customerName()),
                "PAYMENT", reversalId, List.of(
                    JournalDraft.Line.debit("1500", amount, "Angret innbetaling faktura " + h.number()).customer(h.customerId()),
                    JournalDraft.Line.credit("1920", amount, "Angret innbetaling faktura " + h.number()))));
            jdbc.sql("""
                INSERT INTO invoice_payments (id, company_id, invoice_id, kind, paid_on, amount, reverses_id, journal_entry_id, created_by)
                VALUES (?, ?, ?, 'REVERSAL', ?, ?, ?, ?, ?)""")
                .params(reversalId, companyId, invoiceId, today, amount, payment.getKey(), entry.id(), actor()).update();
            invoices.record("INVOICE_PAYMENT_REVERSED", companyId, invoiceId,
                Map.of("number", h.number(), "journalEntry", entry.reference()));
            return invoices.view(invoiceId);
        });
    }

    private record Head(String number, UUID customerId, String customerName, LocalDate issueDate, BigDecimal total,
                        BigDecimal credited, BigDecimal paid) {
    }

    /** Låser fakturaen, så to klikk samtidig aldri gir dobbel betaling */
    private Head lock(UUID invoiceId) {
        var row = jdbc.sql("""
            SELECT kind, status, fiscal_year, invoice_number, customer_id, customer_name, issue_date, total
            FROM invoices WHERE id = ? FOR UPDATE""").param(invoiceId).query().listOfRows();
        if (row.isEmpty()) {
            throw ApiProblem.notFound("Fakturaen");
        }
        var r = row.getFirst();
        if (!"INVOICE".equals(r.get("kind")) || !"ISSUED".equals(r.get("status"))) {
            throw ApiProblem.conflict("NOT_PAYABLE", "Bare utstedte fakturaer kan markeres som betalt.");
        }
        BigDecimal credited = jdbc.sql("SELECT coalesce(sum(total), 0) FROM invoices WHERE credits_invoice_id = ? AND status = 'ISSUED'")
            .param(invoiceId).query(BigDecimal.class).single();
        BigDecimal paid = jdbc.sql("""
            SELECT coalesce(sum(p.amount), 0) FROM invoice_payments p WHERE p.invoice_id = ? AND p.kind = 'PAYMENT'
              AND NOT EXISTS (SELECT 1 FROM invoice_payments r WHERE r.reverses_id = p.id)""")
            .param(invoiceId).query(BigDecimal.class).single();
        return new Head(Invoices.display("INVOICE", ((Number) r.get("fiscal_year")).intValue(), ((Number) r.get("invoice_number")).intValue()),
            (UUID) r.get("customer_id"), (String) r.get("customer_name"), ((java.sql.Date) r.get("issue_date")).toLocalDate(),
            (BigDecimal) r.get("total"), credited, paid);
    }

    private static String cut(String text) {
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    private static UUID actor() {
        return CurrentUsers.current().map(u -> u.id()).orElse(null);
    }
}
