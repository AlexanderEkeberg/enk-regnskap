package no.aeregnskap.customers;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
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

/** Kundene til innlogget brukers foretak. Foretaket kommer alltid fra økten via {@link CompanyContext}. */
@Service
class Customers {

    static final String FEATURE = "kunder";

    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final FeatureService features;
    private final EntityRegister register;

    Customers(CompanyContext context, JdbcClient jdbc, AuditLog audit, FeatureService features, EntityRegister register) {
        this.context = context;
        this.jdbc = jdbc;
        this.audit = audit;
        this.features = features;
        this.register = register;
    }

    record CustomerRequest(String kind, String name, String orgNumber, String email, String addressLine,
                           String postalCode, String city, String delivery, Integer paymentTermsDays,
                           String reference, Integer version) {
    }

    /** Ferdig kontrollerte verdier som kan lagres */
    private record Valid(String kind, String name, String orgNumber, String email, String addressLine,
                         String postalCode, String city, String delivery, int paymentTermsDays, String reference) {
    }

    /** Navn og adresse fra Enhetsregisteret. Oppslaget skjer utenfor transaksjonen. */
    EntityRegister.Entry lookup(String rawOrg) {
        String org = OrgNumber.normalize(rawOrg).orElseThrow(() ->
            ApiProblem.invalid("INVALID_ORG_NUMBER", "Organisasjonsnummeret er ikke gyldig. Det har 9 sifre."));
        inCompany(companyId -> null);
        return register.lookup(org).orElseThrow(() -> ApiProblem.notFound("Foretaket"));
    }

    List<CustomerInfo> list(boolean includeArchived) {
        return inCompany(companyId -> jdbc.sql("SELECT " + CustomerDirectory.COLUMNS + " FROM customers"
                + (includeArchived ? "" : " WHERE archived_at IS NULL") + " ORDER BY lower(name), id")
            .query(CustomerDirectory::map).list());
    }

    CustomerInfo get(UUID id) {
        return inCompany(companyId -> find(id));
    }

    CustomerInfo create(CustomerRequest request) {
        Valid v = validate(request);
        return inCompany(companyId -> {
            UUID id;
            try {
                id = jdbc.sql("""
                    INSERT INTO customers (company_id, kind, name, org_number, email, address_line, postal_code, city,
                        delivery, payment_terms_days, reference)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """).params(companyId, v.kind(), v.name(), v.orgNumber(), v.email(), v.addressLine(),
                        v.postalCode(), v.city(), v.delivery(), v.paymentTermsDays(), v.reference())
                    .query(UUID.class).single();
            } catch (DuplicateKeyException e) {
                throw duplicate();
            }
            record("CUSTOMER_CREATED", companyId, id);
            return find(id);
        });
    }

    CustomerInfo update(UUID id, CustomerRequest request) {
        Valid v = validate(request);
        if (request.version() == null) {
            throw ApiProblem.invalid("VERSION_REQUIRED", "Mangler versjon. Last siden på nytt.");
        }
        return inCompany(companyId -> {
            int changed;
            try {
                changed = jdbc.sql("""
                    UPDATE customers SET kind = ?, name = ?, org_number = ?, email = ?, address_line = ?, postal_code = ?,
                        city = ?, delivery = ?, payment_terms_days = ?, reference = ?, updated_at = now(), version = version + 1
                    WHERE id = ? AND version = ? AND archived_at IS NULL
                    """).params(v.kind(), v.name(), v.orgNumber(), v.email(), v.addressLine(), v.postalCode(), v.city(),
                        v.delivery(), v.paymentTermsDays(), v.reference(), id, request.version())
                    .update();
            } catch (DuplicateKeyException e) {
                throw duplicate();
            }
            if (changed == 0) {
                CustomerInfo current = find(id);
                throw current.archived()
                    ? ApiProblem.conflict("CUSTOMER_ARCHIVED", "Kunden er arkivert og kan ikke endres.")
                    : ApiProblem.conflict("STALE_VERSION", "Kunden er endret et annet sted. Last siden på nytt.");
            }
            record("CUSTOMER_UPDATED", companyId, id);
            return find(id);
        });
    }

    CustomerInfo archive(UUID id) {
        return inCompany(companyId -> {
            find(id);
            int changed = jdbc.sql("UPDATE customers SET archived_at = now(), updated_at = now(), version = version + 1 "
                + "WHERE id = ? AND archived_at IS NULL").param(id).update();
            if (changed > 0) {
                record("CUSTOMER_ARCHIVED", companyId, id);
            }
            return find(id);
        });
    }

    CustomerInfo restore(UUID id) {
        return inCompany(companyId -> {
            find(id);
            try {
                int changed = jdbc.sql("UPDATE customers SET archived_at = NULL, updated_at = now(), version = version + 1 "
                    + "WHERE id = ? AND archived_at IS NOT NULL").param(id).update();
                if (changed > 0) {
                    record("CUSTOMER_RESTORED", companyId, id);
                }
            } catch (DuplicateKeyException e) {
                throw duplicate();
            }
            return find(id);
        });
    }

    private <T> T inCompany(java.util.function.Function<UUID, T> work) {
        return context.withApprovedCompany(companyId -> {
            if (!features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            return work.apply(companyId);
        });
    }

    private CustomerInfo find(UUID id) {
        return jdbc.sql("SELECT " + CustomerDirectory.COLUMNS + " FROM customers WHERE id = ?").param(id)
            .query(CustomerDirectory::map).optional().orElseThrow(() -> ApiProblem.notFound("Kunden"));
    }

    private void record(String type, UUID companyId, UUID customerId) {
        audit.record(AuditEvent.of(type).company(companyId)
            .actor(CurrentUsers.current().map(u -> u.id()).orElse(null))
            .detail("customerId", customerId.toString()));
    }

    private static ApiProblem duplicate() {
        return ApiProblem.conflict("CUSTOMER_EXISTS", "Du har allerede en kunde med dette organisasjonsnummeret.");
    }

    static Valid validate(CustomerRequest r) {
        String kind = r.kind() == null ? "BUSINESS" : r.kind().toUpperCase(Locale.ROOT);
        if (!kind.equals("BUSINESS") && !kind.equals("PERSON")) {
            throw ApiProblem.invalid("INVALID_KIND", "Velg bedrift eller privatperson.");
        }
        String name = text(r.name(), 200, "INVALID_NAME", "Navn");
        if (name == null) {
            throw ApiProblem.invalid("INVALID_NAME", "Skriv inn navnet på kunden.");
        }
        String org = null;
        if (r.orgNumber() != null && !r.orgNumber().isBlank()) {
            if (kind.equals("PERSON")) {
                throw ApiProblem.invalid("INVALID_ORG_NUMBER", "Privatpersoner har ikke organisasjonsnummer.");
            }
            org = OrgNumber.normalize(r.orgNumber()).orElseThrow(() ->
                ApiProblem.invalid("INVALID_ORG_NUMBER", "Organisasjonsnummeret er ikke gyldig. Det har 9 sifre."));
        }
        String email = text(r.email(), 254, "INVALID_EMAIL", "E-post");
        if (email != null && !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw ApiProblem.invalid("INVALID_EMAIL", "E-postadressen ser ikke riktig ut.");
        }
        String delivery = r.delivery() == null ? (org != null ? "EHF" : "EMAIL") : r.delivery().toUpperCase(Locale.ROOT);
        if (!delivery.equals("EHF") && !delivery.equals("EMAIL")) {
            throw ApiProblem.invalid("INVALID_DELIVERY", "Velg EHF eller e-post.");
        }
        if (delivery.equals("EHF") && org == null) {
            throw ApiProblem.invalid("EHF_NEEDS_ORG_NUMBER", "EHF krever organisasjonsnummer.");
        }
        // E-post kan legges til senere. Uten e-post stopper Invoices.issue fakturaen.
        int terms = r.paymentTermsDays() == null ? 14 : r.paymentTermsDays();
        if (terms < 0 || terms > 120) {
            throw ApiProblem.invalid("INVALID_TERMS", "Betalingsfristen må være mellom 0 og 120 dager.");
        }
        String postal = text(r.postalCode(), 10, "INVALID_POSTAL_CODE", "Postnummer");
        if (postal != null && !postal.matches("[0-9A-Za-z -]{2,10}")) {
            throw ApiProblem.invalid("INVALID_POSTAL_CODE", "Postnummeret ser ikke riktig ut.");
        }
        return new Valid(kind, name, org, email, text(r.addressLine(), 200, "INVALID_ADDRESS", "Adresse"), postal,
            text(r.city(), 100, "INVALID_CITY", "Sted"), delivery, terms,
            text(r.reference(), 100, "INVALID_REFERENCE", "Referanse"));
    }

    private static String text(String value, int max, String code, String label) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.length() > max) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, code, label + " kan ha maks " + max + " tegn.");
        }
        return trimmed;
    }
}
