package no.aeregnskap.services;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.company.CompanyContext;
import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;
import no.aeregnskap.shared.VatCode;

@Service
class Services {

    static final String FEATURE = "tjenester";
    static final Set<String> UNITS = Set.of("time", "stk", "km", "måned", "dag");
    private static final BigDecimal MAX_PRICE = new BigDecimal("10000000");

    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final FeatureService features;

    Services(CompanyContext context, JdbcClient jdbc, AuditLog audit, FeatureService features) {
        this.context = context;
        this.jdbc = jdbc;
        this.audit = audit;
        this.features = features;
    }

    /** Prisen kommer som tekst (f.eks. «620» eller «5,50») så den aldri går via flyttall. */
    record ServiceRequest(String name, String unit, String unitPrice, String vatCode, Integer version) {
    }

    private record Valid(String name, String unit, BigDecimal price, VatCode vat) {
    }

    List<ServiceInfo> list(boolean includeArchived) {
        return inCompany(companyId -> jdbc.sql("SELECT " + ServiceCatalog.COLUMNS + " FROM services"
                + (includeArchived ? "" : " WHERE archived_at IS NULL") + " ORDER BY lower(name), id")
            .query(ServiceCatalog::map).list());
    }

    ServiceInfo create(ServiceRequest request) {
        Valid v = validate(request);
        return inCompany(companyId -> {
            UUID id = jdbc.sql("""
                INSERT INTO services (company_id, name, unit, unit_price, vat_code) VALUES (?, ?, ?, ?, ?) RETURNING id
                """).params(companyId, v.name(), v.unit(), v.price(), v.vat().code()).query(UUID.class).single();
            record("SERVICE_CREATED", companyId, id);
            return find(id);
        });
    }

    ServiceInfo update(UUID id, ServiceRequest request) {
        Valid v = validate(request);
        if (request.version() == null) {
            throw ApiProblem.invalid("VERSION_REQUIRED", "Mangler versjon. Last siden på nytt.");
        }
        return inCompany(companyId -> {
            int changed = jdbc.sql("""
                UPDATE services SET name = ?, unit = ?, unit_price = ?, vat_code = ?, updated_at = now(), version = version + 1
                WHERE id = ? AND version = ? AND archived_at IS NULL
                """).params(v.name(), v.unit(), v.price(), v.vat().code(), id, request.version()).update();
            if (changed == 0) {
                ServiceInfo current = find(id);
                throw current.archived()
                    ? ApiProblem.conflict("SERVICE_ARCHIVED", "Tjenesten er arkivert og kan ikke endres.")
                    : ApiProblem.conflict("STALE_VERSION", "Tjenesten er endret et annet sted. Last siden på nytt.");
            }
            record("SERVICE_UPDATED", companyId, id);
            return find(id);
        });
    }

    ServiceInfo archive(UUID id) {
        return inCompany(companyId -> {
            find(id);
            if (jdbc.sql("UPDATE services SET archived_at = now(), updated_at = now(), version = version + 1 "
                + "WHERE id = ? AND archived_at IS NULL").param(id).update() > 0) {
                record("SERVICE_ARCHIVED", companyId, id);
            }
            return find(id);
        });
    }

    private <T> T inCompany(Function<UUID, T> work) {
        return context.withApprovedCompany(companyId -> {
            if (!features.enabled(FEATURE)) {
                throw ApiProblem.featureOff();
            }
            return work.apply(companyId);
        });
    }

    private ServiceInfo find(UUID id) {
        return jdbc.sql("SELECT " + ServiceCatalog.COLUMNS + " FROM services WHERE id = ?").param(id)
            .query(ServiceCatalog::map).optional().orElseThrow(() -> ApiProblem.notFound("Tjenesten"));
    }

    private void record(String type, UUID companyId, UUID serviceId) {
        audit.record(AuditEvent.of(type).company(companyId)
            .actor(CurrentUsers.current().map(u -> u.id()).orElse(null))
            .detail("serviceId", serviceId.toString()));
    }

    static Valid validate(ServiceRequest r) {
        String name = r.name() == null ? "" : r.name().strip();
        if (name.isEmpty() || name.length() > 200) {
            throw ApiProblem.invalid("INVALID_NAME", "Skriv inn et navn på maks 200 tegn.");
        }
        if (r.unit() == null || !UNITS.contains(r.unit())) {
            throw ApiProblem.invalid("INVALID_UNIT", "Velg enhet: time, stk, km, måned eller dag.");
        }
        VatCode vat = VatCode.fromCode(r.vatCode())
            .orElseThrow(() -> ApiProblem.invalid("INVALID_VAT_CODE", "Velg MVA-sats."));
        return new Valid(name, r.unit(), parsePrice(r.unitPrice()), vat);
    }

    /** Godtar «1 200», «1200,50» og «1200.50». Maks to desimaler, aldri negativ. */
    static BigDecimal parsePrice(String input) {
        if (input == null) {
            throw ApiProblem.invalid("INVALID_PRICE", "Skriv inn pris.");
        }
        String cleaned = input.replace(" ", "").replace(" ", "").replace("kr", "").replace(',', '.');
        if (!cleaned.matches("[0-9]{1,8}(\\.[0-9]{1,2})?")) {
            throw ApiProblem.invalid("INVALID_PRICE", "Prisen må være et tall med maks to desimaler, f.eks. 620 eller 5,50.");
        }
        BigDecimal price = new BigDecimal(cleaned).setScale(2, RoundingMode.UNNECESSARY);
        if (price.compareTo(MAX_PRICE) > 0) {
            throw ApiProblem.invalid("INVALID_PRICE", "Prisen er for høy.");
        }
        return price;
    }
}
