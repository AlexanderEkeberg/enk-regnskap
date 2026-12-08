package no.aeregnskap.company;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.platform.FeatureService;

@Service
class Companies {

    private static final String ACTIVITY = "aktivitetsoversikt";
    private static final int[] ORG_WEIGHTS = {3, 2, 7, 6, 5, 4, 3, 2};

    private final CompanyContext context;
    private final JdbcClient jdbc;
    private final EntityRegister register;
    private final AuditLog audit;
    private final FeatureService features;

    Companies(CompanyContext context, JdbcClient jdbc, EntityRegister register, AuditLog audit, FeatureService features) {
        this.context = context;
        this.jdbc = jdbc;
        this.register = register;
        this.audit = audit;
        this.features = features;
    }

    record Company(String orgNumber, String name, String legalForm, boolean vatRegistered, String status) {
    }

    record Onboarding(String status, Company company) {
    }

    Onboarding onboarding() {
        return context.withOwner((owner, companyId) -> companyId
            .map(this::read)
            .map(company -> new Onboarding(company.status(), company))
            .orElseGet(() -> new Onboarding("MISSING", null)));
    }

    Company approvedCompany() {
        return context.withApprovedCompany(this::read);
    }

    /** Funksjonsbrytere som frontend trenger, slått opp én gang i foretakets transaksjon */
    java.util.Map<String, Boolean> enabledFeatures() {
        return context.withApprovedCompany(id -> java.util.Map.ofEntries(
            java.util.Map.entry("activity", features.enabled(ACTIVITY)),
            java.util.Map.entry("setupGuide", features.enabled("oppsettsguide") && features.enabled("fakturering")),
            java.util.Map.entry("customers", features.enabled("kunder")),
            java.util.Map.entry("suppliers", features.enabled("leverandorer")),
            java.util.Map.entry("voucherExtraction", features.enabled("bilagsavlesing")),
            java.util.Map.entry("foreignServices", features.enabled("utlandskjop")),
            java.util.Map.entry("currencies", features.enabled("valuta")),
            java.util.Map.entry("vouchers", features.enabled("bilag") && features.enabled("leverandorer") && features.enabled("regnskap")),
            java.util.Map.entry("services", features.enabled("tjenester")),
            java.util.Map.entry("mail", features.enabled("epost")),
            java.util.Map.entry("accounting", features.enabled("regnskap")),
            java.util.Map.entry("invoices", features.enabled("fakturering")),
            java.util.Map.entry("vatReturns", features.enabled("regnskap") && features.enabled("mvamelding")),
            java.util.Map.entry("deadlines", features.enabled("frister")),
            java.util.Map.entry("saft", features.enabled("regnskap") && features.enabled("saft"))));
    }

    /** Sidene som bare har eksempeldata ennå. Hver har sin egen bryter i drift. */
    java.util.Map<String, Boolean> sketchPages() {
        return context.withApprovedCompany(id -> java.util.Map.of(
            "recurringInvoices", features.enabled("faste-fakturaer"),
            "timesheets", features.enabled("timer"),
            "driving", features.enabled("kjoring"),
            "yearEnd", features.enabled("arsoppgjor"),
            "notifications", features.enabled("varselinnstillinger")));
    }

    boolean activityEnabled() {
        return context.withApprovedCompany(id -> features.enabled(ACTIVITY));
    }

    long activity() {
        return context.withApprovedCompany(id -> {
            if (!features.enabled(ACTIVITY)) {
                throw new CompanyAccessException(HttpStatus.NOT_FOUND, "FEATURE_UNAVAILABLE",
                    "Funksjonen er ikke tilgjengelig.");
            }
            return jdbc.sql("SELECT count(*) FROM audit_log WHERE company_id = ?")
                .param(id).query(Long.class).single();
        });
    }

    EntityRegister.Entry lookup(String orgNumber) {
        CompanyContext.requireOwner();
        return lookupEnk(orgNumber);
    }

    Company register(String orgNumber) {
        CompanyContext.requireOwner();
        EntityRegister.Entry entry = lookupEnk(orgNumber);
        return context.withOwner((owner, existingCompanyId) -> {
            if (existingCompanyId.isPresent()) {
                throw new CompanyAccessException(HttpStatus.CONFLICT, "COMPANY_ALREADY_REGISTERED",
                    "Kontoen har allerede et registrert foretak.");
            }
            UUID id = UUID.randomUUID();
            context.setCompany(id);
            int inserted = jdbc.sql("""
                INSERT INTO companies (id, owner_user_id, org_number, name, legal_form, vat_registered, business_registered,
                    register_data, register_fetched_at)
                VALUES (:id, :ownerId, :orgNumber, :name, :legalForm, :vatRegistered, :businessRegistered,
                    jsonb_build_object('orgNumber', CAST(:orgNumber AS text), 'name', CAST(:name AS text),
                        'legalForm', CAST(:legalForm AS text), 'vatRegistered', CAST(:vatRegistered AS boolean),
                        'businessRegistered', CAST(:businessRegistered AS boolean),
                        'source', CAST(:source AS text)), now())
                ON CONFLICT DO NOTHING
                """)
                .param("id", id)
                .param("ownerId", owner.id())
                .param("orgNumber", entry.orgNumber())
                .param("name", entry.name())
                .param("legalForm", entry.legalForm())
                .param("vatRegistered", entry.vatRegistered())
                .param("businessRegistered", entry.businessRegistered())
                .param("source", entry.source())
                .update();
            if (inserted != 1) {
                throw new CompanyAccessException(HttpStatus.CONFLICT, "COMPANY_REGISTRATION_CONFLICT",
                    "Foretaket kunne ikke registreres. Kontakt driftsansvarlig hvis det allerede er registrert.");
            }
            audit.record(AuditEvent.of("COMPANY_REGISTERED").actor(owner.id()).company(id));
            return read(id);
        });
    }

    private Company read(UUID id) {
        return jdbc.sql("""
            SELECT org_number, name, legal_form, vat_registered, approval_status FROM companies WHERE id = ?
            """).param(id).query((rs, row) -> new Company(
                rs.getString("org_number"), rs.getString("name"), rs.getString("legal_form"),
                rs.getBoolean("vat_registered"), rs.getString("approval_status"))).single();
    }

    private EntityRegister.Entry lookupEnk(String input) {
        String orgNumber = input == null ? "" : input.strip().replace(" ", "");
        if (!validOrgNumber(orgNumber)) {
            throw new CompanyAccessException(HttpStatus.BAD_REQUEST, "INVALID_ORG_NUMBER",
                "Skriv inn et gyldig organisasjonsnummer med ni sifre.");
        }
        EntityRegister.Entry entry = register.lookup(orgNumber)
            .orElseThrow(() -> new CompanyAccessException(HttpStatus.NOT_FOUND, "COMPANY_NOT_FOUND",
                "Fant ikke foretaket i registeret."));
        if (!"ENK".equals(entry.legalForm())) {
            throw new CompanyAccessException(HttpStatus.BAD_REQUEST, "COMPANY_NOT_ENK",
                "Bare enkeltpersonforetak kan registreres. Dette foretaket har organisasjonsform " + entry.legalForm() + ".");
        }
        return entry;
    }

    private static boolean validOrgNumber(String orgNumber) {
        if (!orgNumber.matches("[0-9]{9}")) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < ORG_WEIGHTS.length; i++) {
            sum += (orgNumber.charAt(i) - '0') * ORG_WEIGHTS[i];
        }
        return (11 - sum % 11) % 11 == orgNumber.charAt(8) - '0';
    }
}
