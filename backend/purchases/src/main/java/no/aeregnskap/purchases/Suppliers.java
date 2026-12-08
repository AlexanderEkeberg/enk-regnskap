package no.aeregnskap.purchases;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.company.EntityRegister;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;
import no.aeregnskap.shared.OrgNumber;

@Service
class Suppliers {
    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final FeatureService features;
    private final EntityRegister register;

    Suppliers(CompanyContext context, JdbcClient jdbc, AuditLog audit, FeatureService features, EntityRegister register) {
        this.context = context;
        this.jdbc = jdbc;
        this.audit = audit;
        this.features = features;
        this.register = register;
    }

    record Request(String name, String orgNumber, String email, String addressLine, String postalCode, String city,
                   String bankAccount, String costAccount, Integer version) { }

    record Supplier(UUID id, String name, String orgNumber, String email, String addressLine, String postalCode,
                    String city, String bankAccount, String costAccount, boolean archived, int version) { }

    EntityRegister.Entry lookup(String rawOrg) {
        var org = OrgNumber.normalize(rawOrg).orElseThrow(() ->
            ApiProblem.invalid("INVALID_ORG_NUMBER", "Organisasjonsnummeret er ikke gyldig."));
        inCompany(company -> null);
        return register.lookup(org).orElseThrow(() -> ApiProblem.notFound("Foretaket"));
    }

    List<Supplier> list(boolean archived) {
        return inCompany(company -> jdbc.sql("""
            SELECT * FROM suppliers WHERE (? OR archived_at IS NULL) ORDER BY lower(name), id
            """).param(archived).query(Suppliers::map).list());
    }

    Supplier get(UUID id) {
        return inCompany(company -> find(id));
    }

    Supplier save(UUID id, Request request) {
        var name = limited(request.name(), 200, "Navn");
        if (name == null) {
            throw ApiProblem.invalid("INVALID_NAME", "Skriv inn leverandørens navn.");
        }
        var org = request.orgNumber() == null || request.orgNumber().isBlank() ? null
            : OrgNumber.normalize(request.orgNumber()).orElseThrow(() ->
                ApiProblem.invalid("INVALID_ORG_NUMBER", "Organisasjonsnummeret er ikke gyldig."));
        var email = limited(request.email(), 254, "E-post");
        if (email != null && !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw ApiProblem.invalid("INVALID_EMAIL", "E-postadressen ser ikke riktig ut.");
        }
        var postal = limited(request.postalCode(), 10, "Postnummer");
        if (postal != null && !postal.matches("[0-9A-Za-z -]{2,10}")) {
            throw ApiProblem.invalid("INVALID_POSTAL_CODE", "Postnummeret ser ikke riktig ut.");
        }
        var address = limited(request.addressLine(), 200, "Adresse");
        var city = limited(request.city(), 100, "Sted");
        var bank = request.bankAccount() == null || request.bankAccount().isBlank() ? null
            : request.bankAccount().replaceAll("[\\s.]", "");
        if (bank != null && !validAccount(bank)) {
            throw ApiProblem.invalid("INVALID_BANK_ACCOUNT", "Kontonummeret er ikke gyldig. Det har 11 sifre.");
        }
        var cost = limited(request.costAccount(), 4, "Vanlig kostnad");
        return inCompany(company -> {
            if (cost != null && jdbc.sql("SELECT count(*) FROM accounts WHERE number = ? AND type = 'EXPENSE'").param(cost)
                    .query(Integer.class).single() == 0) {
                throw ApiProblem.invalid("INVALID_EXPENSE_ACCOUNT", "Velg en kostnad fra listen.");
            }
            try {
                if (id == null) {
                    var created = jdbc.sql("""
                        INSERT INTO suppliers (company_id, name, org_number, email, address_line, postal_code, city,
                            bank_account, cost_account)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                        """).params(company, name, org, email, address, postal, city, bank, cost).query(UUID.class).single();
                    record("SUPPLIER_CREATED", company, created);
                    return find(created);
                }
                if (request.version() == null) {
                    throw ApiProblem.invalid("VERSION_REQUIRED", "Last siden på nytt før du lagrer.");
                }
                int updated = jdbc.sql("""
                    UPDATE suppliers SET name = ?, org_number = ?, email = ?, address_line = ?, postal_code = ?, city = ?,
                        bank_account = ?, cost_account = ?, version = version + 1, updated_at = now()
                    WHERE id = ? AND archived_at IS NULL AND version = ?
                    """).params(name, org, email, address, postal, city, bank, cost, id, request.version()).update();
                if (updated == 0) {
                    if (find(id).archived()) {
                        throw ApiProblem.conflict("SUPPLIER_ARCHIVED", "Leverandøren er arkivert.");
                    }
                    throw ApiProblem.conflict("STALE_VERSION", "Leverandøren er endret et annet sted. Last siden på nytt.");
                }
                record("SUPPLIER_UPDATED", company, id);
                return find(id);
            } catch (DuplicateKeyException e) {
                throw duplicate();
            }
        });
    }

    Supplier archive(UUID id) {
        return inCompany(company -> {
            find(id);
            int changed = jdbc.sql("""
                UPDATE suppliers SET archived_at = now(), updated_at = now(), version = version + 1
                WHERE id = ? AND archived_at IS NULL
                """).param(id).update();
            if (changed > 0) {
                record("SUPPLIER_ARCHIVED", company, id);
            }
            return find(id);
        });
    }

    Supplier restore(UUID id) {
        return inCompany(company -> {
            find(id);
            try {
                int changed = jdbc.sql("""
                    UPDATE suppliers SET archived_at = NULL, updated_at = now(), version = version + 1
                    WHERE id = ? AND archived_at IS NOT NULL
                    """).param(id).update();
                if (changed > 0) {
                    record("SUPPLIER_RESTORED", company, id);
                }
            } catch (DuplicateKeyException e) {
                throw duplicate();
            }
            return find(id);
        });
    }

    private static ApiProblem duplicate() {
        return ApiProblem.conflict("SUPPLIER_EXISTS", "En aktiv leverandør har allerede dette organisasjonsnummeret.");
    }

    /** 11 sifre med riktig kontrollsiffer (modulus 11) */
    private static boolean validAccount(String account) {
        if (!account.matches("[0-9]{11}")) {
            return false;
        }
        int[] weights = {5, 4, 3, 2, 7, 6, 5, 4, 3, 2};
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (account.charAt(i) - '0') * weights[i];
        }
        return (11 - sum % 11) % 11 == account.charAt(10) - '0';
    }

    Supplier find(UUID id) {
        return jdbc.sql("SELECT * FROM suppliers WHERE id = ?").param(id).query(Suppliers::map).optional()
            .orElseThrow(() -> ApiProblem.notFound("Leverandøren"));
    }

    private <T> T inCompany(Function<UUID, T> action) {
        return context.withApprovedCompany(company -> {
            if (!features.enabled("leverandorer")) {
                throw ApiProblem.featureOff();
            }
            return action.apply(company);
        });
    }

    private void record(String type, UUID company, UUID id) {
        audit.record(AuditEvent.of(type).company(company).actor(CurrentUsers.current().map(u -> u.id()).orElse(null))
            .detail("supplierId", id.toString()));
    }

    private static Supplier map(ResultSet rs, int row) throws SQLException {
        return new Supplier(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("org_number"),
            rs.getString("email"), rs.getString("address_line"), rs.getString("postal_code"), rs.getString("city"),
            rs.getString("bank_account"), rs.getString("cost_account"), rs.getObject("archived_at") != null, rs.getInt("version"));
    }

    private static String limited(String value, int max, String label) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var trimmed = value.strip();
        if (trimmed.length() > max) {
            throw ApiProblem.invalid("TOO_LONG", label + " kan ha maks " + max + " tegn.");
        }
        return trimmed;
    }
}
