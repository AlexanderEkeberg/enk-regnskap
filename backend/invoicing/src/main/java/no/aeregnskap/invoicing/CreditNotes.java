package no.aeregnskap.invoicing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.accounting.Ledger;
import no.aeregnskap.accounting.PostedEntry;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.outbox.Outbox;
import no.aeregnskap.platform.web.ApiProblem;
import no.aeregnskap.shared.VatCode;

/**
 * Kreditnota (fase B5): opphever hele eller deler av en utstedt faktura med et eget dokument i egen nummerserie,
 * bokført som motpostering. Den opprinnelige fakturaen og bokføringen dens endres aldri.
 */
@Service
class CreditNotes {

    private final Invoices invoices;
    private final JdbcClient jdbc;
    private final Ledger ledger;
    private final Outbox outbox;
    private final Sellers sellers;

    CreditNotes(Invoices invoices, JdbcClient jdbc, Ledger ledger, Outbox outbox, Sellers sellers) {
        this.sellers = sellers;
        this.invoices = invoices;
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.outbox = outbox;
    }

    /** {@code lines == null} krediterer alt som ikke er kreditert fra før. */
    record CreditRequest(UUID requestId, String reason, List<CreditLine> lines) {
    }

    /** Antall som tekst (f.eks. «1,5»), aldri flyttall */
    record CreditLine(int lineNumber, String quantity) {
    }

    private record Original(UUID lineId, int lineNumber, String description, BigDecimal remaining, String unit,
                            BigDecimal unitPrice, VatCode vat, BigDecimal discount) {
    }

    Invoices.InvoiceView credit(UUID invoiceId, CreditRequest request) {
        String reason = request == null || request.reason() == null ? "" : request.reason().strip();
        if (reason.isEmpty() || reason.length() > 300) {
            throw ApiProblem.invalid("REASON_REQUIRED", "Skriv en årsak til kreditnotaen (maks 300 tegn). Den vises for kunden.");
        }
        return invoices.inCompany(companyId -> {
            // Låser fakturaen, så to kreditnotaer samtidig aldri krediterer mer enn fakturaen
            var head = jdbc.sql("""
                SELECT kind, status, customer_id, delivery, buyer_reference, customer_name, customer_org_number,
                       customer_email, customer_address, customer_address_line, customer_postal_code, customer_city,
                       fiscal_year, invoice_number, delivery_date, delivery_place
                FROM invoices WHERE id = ? FOR UPDATE""").param(invoiceId).query().listOfRows();
            if (head.isEmpty()) {
                throw ApiProblem.notFound("Fakturaen");
            }
            if (request.requestId() != null) {
                Optional<UUID> existing = jdbc.sql("SELECT id FROM invoices WHERE request_id = ?")
                    .param(request.requestId()).query(UUID.class).optional();
                if (existing.isPresent()) {
                    return invoices.view(existing.get());
                }
            }
            var h = head.get(0);
            if (!"INVOICE".equals(h.get("kind")) || !"ISSUED".equals(h.get("status"))) {
                throw ApiProblem.conflict("NOT_CREDITABLE", "Bare utstedte fakturaer kan krediteres.");
            }
            List<Original> originals = jdbc.sql("""
                SELECT l.id, l.line_number, l.description, l.unit, l.unit_price, l.vat_code, l.discount_percent,
                       l.quantity - coalesce((SELECT sum(c.quantity) FROM invoice_lines c JOIN invoices ci ON ci.id = c.invoice_id
                                              WHERE c.credits_line_id = l.id AND ci.status = 'ISSUED'), 0) AS remaining
                FROM invoice_lines l WHERE l.invoice_id = ? ORDER BY l.line_number""").param(invoiceId)
                .query((rs, n) -> new Original(rs.getObject("id", UUID.class), rs.getInt("line_number"),
                    rs.getString("description"), rs.getBigDecimal("remaining"), rs.getString("unit"),
                    rs.getBigDecimal("unit_price"), VatCode.fromCode(rs.getString("vat_code")).orElseThrow(),
                    rs.getBigDecimal("discount_percent"))).list();

            Map<Integer, BigDecimal> wanted = new HashMap<>();
            if (request.lines() == null) {
                originals.forEach(o -> wanted.put(o.lineNumber(), o.remaining()));
            } else {
                for (CreditLine l : request.lines()) {
                    BigDecimal q = Invoices.decimal(l.quantity(), 3, "INVALID_CREDIT_QUANTITY",
                        "Antall må være et tall med maks tre desimaler.");
                    if (q != null && q.signum() > 0 && wanted.put(l.lineNumber(), q) != null) {
                        throw ApiProblem.invalid("INVALID_CREDIT_QUANTITY", "Hver linje kan bare krediteres én gang per kreditnota.");
                    }
                }
            }
            List<Object[]> lines = new ArrayList<>();
            BigDecimal subtotal = BigDecimal.ZERO;
            BigDecimal vatTotal = BigDecimal.ZERO;
            for (Original o : originals) {
                BigDecimal q = wanted.remove(o.lineNumber());
                if (q == null || q.signum() == 0) {
                    continue;
                }
                if (q.compareTo(o.remaining()) > 0) {
                    throw ApiProblem.invalid("INVALID_CREDIT_QUANTITY",
                        "Linje " + o.lineNumber() + " kan krediteres med maks " + o.remaining().stripTrailingZeros().toPlainString() + ".");
                }
                BigDecimal net = InvoiceMath.net(q, o.unitPrice(), o.discount());
                BigDecimal vat = InvoiceMath.vat(net, o.vat());
                subtotal = subtotal.add(net);
                vatTotal = vatTotal.add(vat);
                lines.add(new Object[] {o, q, net, vat});
            }
            if (!wanted.isEmpty()) {
                throw ApiProblem.invalid("INVALID_CREDIT_QUANTITY", "Fakturaen har ikke linje " + wanted.keySet().iterator().next() + ".");
            }
            if (lines.isEmpty() || subtotal.add(vatTotal).signum() <= 0) {
                throw ApiProblem.conflict("NOTHING_TO_CREDIT", "Det er ingenting igjen å kreditere på denne fakturaen.");
            }

            Sellers.Seller seller = sellers.require();
            LocalDate today = LocalDate.now(Invoices.OSLO);
            UUID customerId = (UUID) h.get("customer_id");
            UUID id = jdbc.sql("""
                INSERT INTO invoices (company_id, request_id, kind, credits_invoice_id, credit_reason, customer_id,
                                      issue_date, due_date, delivery_date, delivery, buyer_reference, delivery_place)
                VALUES (?, ?, 'CREDIT_NOTE', ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(companyId, request.requestId(), invoiceId, reason, customerId, today, today, h.get("delivery_date"),
                    h.get("delivery"), h.get("buyer_reference"), h.get("delivery_place")).query(UUID.class).single();
            int no = 1;
            for (Object[] l : lines) {
                Original o = (Original) l[0];
                jdbc.sql("""
                    INSERT INTO invoice_lines (invoice_id, company_id, line_number, description, quantity, unit, unit_price,
                                               vat_code, net_amount, vat_amount, credits_line_id, discount_percent)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(id, companyId, no++, o.description(), l[1], o.unit(), o.unitPrice(), o.vat().code(), l[2], l[3],
                        o.lineId(), o.discount()).update();
            }
            BigDecimal total = subtotal.add(vatTotal);
            jdbc.sql("UPDATE invoices SET subtotal = ?, vat_total = ?, total = ? WHERE id = ?")
                .params(subtotal, vatTotal, total, id).update();

            int year = today.getYear();
            int number = invoices.nextNumber(companyId, "CREDIT_NOTE", year);
            String display = Invoices.display("CREDIT_NOTE", year, number);
            String original = Invoices.display("INVOICE", (Integer) h.get("fiscal_year"), (Integer) h.get("invoice_number"));
            Invoices.InvoiceView draft = invoices.view(id);
            PostedEntry entry = ledger.post(Invoices.journal(id, "Kreditnota " + display + " til faktura " + original + " "
                + h.get("customer_name"), "CREDIT_NOTE", customerId, today, draft.lines(), total, true));
            jdbc.sql("""
                UPDATE invoices SET status = 'ISSUED', fiscal_year = ?, invoice_number = ?, journal_entry_id = ?,
                       customer_name = ?, customer_org_number = ?, customer_email = ?, customer_address = ?,
                       customer_address_line = ?, customer_postal_code = ?, customer_city = ?,
                       """ + Invoices.SELLER_COLUMNS + """
                       , issued_at = now(), issued_by = ?, updated_at = now(), version = version + 1
                WHERE id = ? AND status = 'DRAFT'""")
                .params(Invoices.concat(java.util.Arrays.asList(year, number, entry.id(), h.get("customer_name"),
                        h.get("customer_org_number"), h.get("customer_email"), h.get("customer_address"),
                        h.get("customer_address_line"), h.get("customer_postal_code"), h.get("customer_city")),
                    seller.columnValues(),
                    java.util.Arrays.asList(CurrentUsers.current().map(u -> u.id()).orElse(null), id))).update();
            jdbc.sql("INSERT INTO invoice_deliveries (invoice_id, company_id, channel) VALUES (?, ?, ?)")
                .params(id, companyId, h.get("delivery")).update();
            outbox.publish(Invoices.ISSUED_EVENT, id.toString(), companyId, "{\"invoiceId\":\"" + id + "\"}");
            invoices.record("CREDIT_NOTE_ISSUED", companyId, id,
                Map.of("number", display, "creditsInvoice", invoiceId.toString(), "journalEntry", entry.reference()));
            return invoices.view(id);
        });
    }
}
