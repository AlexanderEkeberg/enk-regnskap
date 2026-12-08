package no.aeregnskap.company;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Foretakets navn, org.nr. og MVA-registrering for andre moduler (f.eks. faktura), med foretaket satt (RLS). */
@Component
public class CompanyProfiles {

    /** @param businessRegistered registrert i Foretaksregisteret */
    public record CompanyProfile(String name, String orgNumber, boolean vatRegistered, boolean businessRegistered) {
    }

    private final JdbcClient jdbc;

    CompanyProfiles(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public CompanyProfile current() {
        return jdbc.sql("SELECT name, org_number, vat_registered, business_registered FROM companies WHERE id = current_company_id()")
            .query((rs, n) -> new CompanyProfile(rs.getString("name"), rs.getString("org_number").strip(),
                rs.getBoolean("vat_registered"), rs.getBoolean("business_registered"))).single();
    }
}
