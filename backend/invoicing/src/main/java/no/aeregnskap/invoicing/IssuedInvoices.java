package no.aeregnskap.invoicing;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Henter utstedte fakturaer for PDF og EHF, i en transaksjon der foretaket er satt (RLS). */
@Component
public class IssuedInvoices {

    private final JdbcClient jdbc;

    IssuedInvoices(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<IssuedInvoice> find(UUID id) {
        var lines = jdbc.sql("""
            SELECT line_number, description, quantity, unit, unit_price, vat_code, net_amount, vat_amount, discount_percent
            FROM invoice_lines WHERE invoice_id = ? ORDER BY line_number""").param(id)
            .query((rs, n) -> new IssuedInvoice.Line(rs.getInt("line_number"), rs.getString("description"),
                rs.getBigDecimal("quantity").stripTrailingZeros(), rs.getString("unit"), rs.getBigDecimal("unit_price"),
                rs.getString("vat_code"), rs.getBigDecimal("net_amount"), rs.getBigDecimal("vat_amount"),
                rs.getBigDecimal("discount_percent").stripTrailingZeros())).list();
        return jdbc.sql("""
            SELECT i.*, o.kind AS o_kind, o.fiscal_year AS o_year, o.invoice_number AS o_number, d.content AS seller_logo, letterhead.content AS seller_letterhead
            FROM invoices i LEFT JOIN invoices o ON o.id = i.credits_invoice_id
                 LEFT JOIN documents d ON d.id = i.seller_logo_document_id
                 LEFT JOIN documents letterhead ON letterhead.id = i.seller_letterhead_document_id
            WHERE i.id = ? AND i.status = 'ISSUED'""").param(id)
            .query((rs, n) -> new IssuedInvoice(id, rs.getString("kind"), Invoices.number(rs),
                rs.getObject("o_number") == null ? null
                    : Invoices.display(rs.getString("o_kind"), rs.getInt("o_year"), rs.getInt("o_number")),
                rs.getString("credit_reason"),
                new IssuedInvoice.Seller(rs.getString("seller_name"), rs.getString("seller_org_number"),
                    rs.getBoolean("seller_vat_registered"), rs.getString("seller_address"), rs.getString("seller_bank_account"),
                    rs.getString("seller_email"), rs.getString("seller_phone"),
                    new IssuedInvoice.Address(rs.getString("seller_address_line"), rs.getString("seller_postal_code"),
                        rs.getString("seller_city")), rs.getBoolean("seller_business_registered"),
                    rs.getString("seller_accent_color"), rs.getBytes("seller_logo"), InvoiceLayout.read(rs, "seller_"), rs.getBytes("seller_letterhead"),
                    rs.getString("seller_swift"), rs.getString("seller_our_reference")),
                rs.getObject("issue_date", LocalDate.class), rs.getObject("due_date", LocalDate.class),
                rs.getObject("delivery_date", LocalDate.class), rs.getString("delivery_place"),
                rs.getString("delivery"), rs.getString("buyer_reference"), rs.getString("note"),
                rs.getObject("customer_id", UUID.class), rs.getString("customer_name"), rs.getString("customer_org_number"),
                rs.getString("customer_email"), rs.getString("customer_address"),
                new IssuedInvoice.Address(rs.getString("customer_address_line"), rs.getString("customer_postal_code"),
                    rs.getString("customer_city")),
                rs.getBigDecimal("subtotal"),
                rs.getBigDecimal("vat_total"), rs.getBigDecimal("total"), lines)).optional();
    }
}
