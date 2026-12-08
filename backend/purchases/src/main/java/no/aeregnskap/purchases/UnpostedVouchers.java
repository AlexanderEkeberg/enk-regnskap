package no.aeregnskap.purchases;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import no.aeregnskap.accounting.UnpostedDocuments;

/** Bilag i innboksen som verken er bokført, avvist eller lagt i «Andre vedlegg». */
@Component
class UnpostedVouchers implements UnpostedDocuments {

    private final JdbcClient jdbc;

    UnpostedVouchers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Item> between(LocalDate from, LocalDate to) {
        return jdbc.sql("""
            SELECT v.id, coalesce(v.supplier_name, s.name, v.reading #>> '{fields,supplierName,value}', d.filename) AS name, v.invoice_date
            FROM vouchers v JOIN documents d ON d.id = v.document_id LEFT JOIN suppliers s ON s.id = v.supplier_id
            WHERE v.journal_id IS NULL AND v.rejected_at IS NULL AND v.set_aside_at IS NULL
              AND (v.invoice_date BETWEEN ? AND ?
                   OR (v.invoice_date IS NULL AND (v.created_at AT TIME ZONE 'Europe/Oslo')::date >= ?))
            ORDER BY v.invoice_date NULLS LAST, v.created_at LIMIT 100
            """).params(from, to, from)
            .query((rs, n) -> new Item(rs.getObject("id", UUID.class), rs.getString("name"), rs.getObject("invoice_date", LocalDate.class)))
            .list();
    }
}
