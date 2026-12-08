package no.aeregnskap.customers;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oppslag på kunder for andre moduler. Må kalles i en transaksjon der foretaket allerede er satt
 * (via {@code CompanyContext}), så RLS sørger for at bare egne kunder finnes.
 */
@Component
public class CustomerDirectory {

    static final String COLUMNS = """
        id, kind, name, org_number, email, address_line, postal_code, city, delivery,
        payment_terms_days, reference, archived_at IS NOT NULL AS archived, version
        """;

    private final JdbcClient jdbc;

    CustomerDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<CustomerInfo> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM customers WHERE id = ?").param(id)
            .query(CustomerDirectory::map).optional();
    }

    static CustomerInfo map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        String org = rs.getString("org_number");
        return new CustomerInfo(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("name"), org,
            rs.getString("email"), rs.getString("address_line"), rs.getString("postal_code"), rs.getString("city"),
            rs.getString("delivery"), rs.getInt("payment_terms_days"), rs.getString("reference"),
            org == null ? null : "0192:" + org, rs.getBoolean("archived"), rs.getInt("version"));
    }
}
