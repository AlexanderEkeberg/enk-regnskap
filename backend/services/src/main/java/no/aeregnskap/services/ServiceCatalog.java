package no.aeregnskap.services;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import no.aeregnskap.shared.VatCode;

/** Oppslag på tjenester for andre moduler, i en transaksjon der foretaket allerede er satt (RLS). */
@Component
public class ServiceCatalog {

    static final String COLUMNS = "id, name, unit, unit_price, vat_code, archived_at IS NOT NULL AS archived, version";

    private final JdbcClient jdbc;

    ServiceCatalog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ServiceInfo> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM services WHERE id = ?").param(id).query(ServiceCatalog::map).optional();
    }

    static ServiceInfo map(ResultSet rs, int row) throws SQLException {
        VatCode vat = VatCode.fromCode(rs.getString("vat_code")).orElseThrow();
        BigDecimal price = rs.getBigDecimal("unit_price");
        return new ServiceInfo(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("unit"), price,
            vat.code(), vat.label(), vat.revenueAccount(), rs.getBoolean("archived"), rs.getInt("version"));
    }
}
